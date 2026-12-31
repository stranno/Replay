package replay.app

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.*
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import org.json.JSONArray
import org.json.JSONObject

/** Keep advanced setup off the basic transport controls. */
@UnstableApi
internal class AdvancedMenus(
    private val activity:MainActivity,
    private val controller:()->Player?,
    private val canonical:(String)->String,
    private val importFile:(String)->Unit
){
    private val p get()=Library.prefs()
    private fun service()=PlaybackService.advanced()
    private fun update(){service()?.settingsChanged()}
    private fun note(text:String){Toast.makeText(activity,text,Toast.LENGTH_SHORT).show()}
    private fun text(s:String)=TextView(activity).apply{text=s;textSize=14f;setPadding(0,6,0,6)}
    private fun choice(title:String,options:List<String>,action:(Int)->Unit){
        AlertDialog.Builder(activity).setTitle(title).setItems(options.toTypedArray()){_,n->action(n)}.setNegativeButton("Close",null).show()
    }
    private fun single(title:String,options:List<String>,active:Int,action:(Int)->Unit){
        AlertDialog.Builder(activity).setTitle(title).setSingleChoiceItems(options.toTypedArray(),active){d,n->d.dismiss();action(n)}.setNegativeButton("Cancel",null).show()
    }
    private fun input(title:String,initial:String,action:(String)->Unit){
        val edit=EditText(activity).apply{setText(initial);inputType=InputType.TYPE_CLASS_TEXT}
        val dialog=AlertDialog.Builder(activity).setTitle(title).setView(edit).setPositiveButton("Save",null).setNegativeButton("Cancel",null).create()
        dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            runCatching{action(edit.text.toString().trim())}.onSuccess{dialog.dismiss()}.onFailure{edit.error=it.message?:"Invalid value"}
        }}
        dialog.show()
    }
    fun audio(){
        choice("Audio processing",listOf(
            "ReplayGain: "+listOf("Off","Track","Album","Automatic")[AudioOptions.mode()],
            "Equalizer: "+(if(AudioOptions.enabled())"On" else "Off"),
            "Output profile: "+AudioOptions.profileKey(),
            "Edit parametric EQ / paste AutoEq",
            "Import AutoEq text file",
            "Audio effects",
            "Create output profile"
        )){i->when(i){
            0->single("ReplayGain",listOf("Off","Track","Album","Automatic"),AudioOptions.mode()){m->p.edit().putInt("gainMode",m).apply();update()}
            1->{p.edit().putBoolean("eqEnabled",!AudioOptions.enabled()).apply();update();audio()}
            2->profiles()
            3->editor(AudioOptions.profileKey())
            4->importFile(AudioOptions.profileKey())
            5->effects()
            6->input("New profile name",""){name->AudioOptions.save(name,"");AudioOptions.select(name);update();editor(name)}
        }}
    }
    private fun profiles(){
        val names=listOf("Automatic (current route)") + AudioOptions.names()
        single("Equalizer profile",names,if(AudioOptions.selected().isEmpty())0 else names.indexOf(AudioOptions.selected())){i->
            AudioOptions.select(if(i==0)"" else names[i]);update();audio()
        }
    }
    fun imported(key:String,value:String){
        runCatching{AudioOptions.save(key,value);p.edit().putBoolean("eqEnabled",true).apply();update()}
            .onSuccess{note("Imported profile: $key");editor(key)}
            .onFailure{note("Invalid AutoEq file: ${it.message}")}
    }
    private fun editor(key:String){
        val edit=EditText(activity).apply{
            setText(AudioOptions.text(key));inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines=8;maxLines=16;gravity=android.view.Gravity.TOP
            hint="Preamp: -6 dB\nFilter 1: ON PK Fc 100 Hz Gain 3 dB Q 1.0"
        }
        val box=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(24,8,24,8);addView(text("Up to 15 filters. PK, LS, HS, LP, HP. Paste the parametric Equalizer APO export from AutoEq or edit frequency, gain and Q."));addView(edit)}
        val dialog=AlertDialog.Builder(activity).setTitle("EQ · $key").setView(box).setNegativeButton("Cancel",null).setNeutralButton("10-band template",null).setPositiveButton("Apply",null).create()
        dialog.setOnShowListener{
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener{
                val bands=listOf(31,62,125,250,500,1000,2000,4000,8000,16000)
                edit.setText("Preamp: 0 dB\n"+bands.mapIndexed{i,hz->"Filter ${i+1}: ON PK Fc $hz Hz Gain 0 dB Q 1.41"}.joinToString("\n"))
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                runCatching{AudioOptions.save(key,edit.text.toString());p.edit().putBoolean("eqEnabled",true).apply();update()}
                    .onSuccess{dialog.dismiss()}.onFailure{edit.error=it.message?:"Invalid filter"}
            }
        }
        dialog.show()
    }
    private fun effects(){
        val box=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(32,12,32,12)}
        val protect=CheckBox(activity).apply{text="Prevent clipping (conservative headroom)";isChecked=AudioOptions.protect()}
        val compress=CheckBox(activity).apply{text="Reduce dynamic range (voice/night listening)";isChecked=AudioOptions.compress()}
        val label=text("Stereo balance: ${AudioOptions.balance()}")
        val balance=SeekBar(activity).apply{max=200;progress=AudioOptions.balance()+100}
        balance.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(sb:SeekBar?,n:Int,user:Boolean){label.text="Stereo balance: ${n-100}"}
            override fun onStartTrackingTouch(sb:SeekBar?){};override fun onStopTrackingTouch(sb:SeekBar?){}
        })
        box.addView(protect);box.addView(compress);box.addView(label);box.addView(balance)
        AlertDialog.Builder(activity).setTitle("Audio effects").setView(box).setNegativeButton("Cancel",null).setPositiveButton("Apply"){_,_->
            p.edit().putBoolean("protectClipping",protect.isChecked).putBoolean("audioCompression",compress.isChecked).putInt("audioBalance",balance.progress-100).apply();update()
        }.show()
    }
    fun playback(){
        choice("Advanced playback",listOf(
            "Playback preferences",
            "Sleep timer: "+(service()?.sleepStatus()?:"Off"),
            "A–B repeat: "+(service()?.loopStatus()?:"Off"),
            "Bookmarks",
            "Restore saved queue (paused)",
            "Audio processing",
            "Android Auto controls"
        )){i->when(i){
            0->preferences()
            1->sleep()
            2->loop()
            3->bookmarks()
            4->{service()?.restoreQueue{ok->note(if(ok)"Queue restored" else "No available saved queue")}?:note("Player unavailable")}
            5->audio()
            6->carControls()
        }}
    }
    private fun carControls(){
        choice("Android Auto controls",listOf("Music actions","Podcast actions","Playlist destination","Static lyric preview (DHU)")){which->
            if(which==3){
                single("Desktop Head Unit testing only",listOf("Off","Show one line on Home"),
                    if(p.getBoolean("labLyrics",false))1 else 0){i->
                    p.edit().putBoolean("labLyrics",i==1).apply()
                    note("Reopen Home in the Desktop Head Unit")
                }
                return@choice
            }
            if(which==2){
                val lists=PersonalStore.current(Telegram.accountId).playlists
                val selected=p.getString("carPlaylist","").orEmpty()
                single("Add to playlist destination",listOf("None")+lists.map{it.name},
                    lists.indexOfFirst{it.id==selected}+1){i->
                    p.edit().putString("carPlaylist",lists.getOrNull(i-1)?.id.orEmpty()).apply()
                }
                return@choice
            }
            val podcast=which==1
            val order=if(podcast)CarControls.podcasts else CarControls.music
            val enabled=CarControls.configured(podcast).toMutableList()
            // Order is determined by the selected priority; tap to remove, then
            // re-enable to move a control to the end of the priority list.
            val box=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(24,8,24,8)}
            val priority=text("");box.addView(text("Android Auto chooses which actions fit. Enable in priority order; reselect an action to move it to the end."))
            box.addView(priority)
            fun refresh(){priority.text=if(enabled.isEmpty())"Standard controls only" else enabled.joinToString(" → "){CarControls.labels[it].orEmpty()}}
            order.forEach{action->box.addView(CheckBox(activity).apply{
                text=CarControls.labels[action];isChecked=action in enabled
                setOnCheckedChangeListener{_,checked->enabled.remove(action);if(checked)enabled.add(action);refresh()}
            })}
            refresh()
            AlertDialog.Builder(activity).setTitle(if(podcast)"Podcast actions" else "Music actions")
                .setView(ScrollView(activity).apply{addView(box)})
                .setNegativeButton("Cancel",null).setPositiveButton("Save"){_,_->
                    p.edit().putString(if(podcast)"carPodcastActions" else "carMusicActions",enabled.joinToString(",")).apply()
                }.show()
        }
    }
    private fun preferences(){
        val box=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(32,12,32,12)}
        fun speed(title:String,podcast:Boolean):SeekBar{
            val label=text("$title: ${AudioOptions.speed(podcast)}%");box.addView(label)
            val bar=SeekBar(activity).apply{max=50;progress=((AudioOptions.speed(podcast)-50)/5).coerceIn(0,50)}
            bar.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onProgressChanged(sb:SeekBar?,n:Int,user:Boolean){label.text="$title: ${50+n*5}%"}
                override fun onStartTrackingTouch(sb:SeekBar?){};override fun onStopTrackingTouch(sb:SeekBar?){}
            });box.addView(bar);return bar
        }
        fun check(title:String,value:Boolean)=CheckBox(activity).apply{text=title;isChecked=value;box.addView(this)}
        fun number(title:String,n:Int):EditText{
            box.addView(text(title));return EditText(activity).apply{inputType=InputType.TYPE_CLASS_NUMBER;setText("$n");box.addView(this)}
        }
        val music=speed("Music speed",false);val podcast=speed("Podcast speed",true)
        val ms=check("Skip silence in music",AudioOptions.skipSilence(false))
        val ps=check("Skip silence in podcasts",AudioOptions.skipSilence(true))
        val smart=check("Smart shuffle (avoid recent tracks and artists)",AudioOptions.smart())
        val fade=check("Short fade on phone play/pause",AudioOptions.fade())
        val keepPlaying=check("Continue playback when removed from recent apps",AudioOptions.continueOnTaskRemoval())
        box.addView(text("When off, swiping Replay away stops playback and closes its media session. Home and screen lock still allow background playback. This setting is local to this device."))
        val back=number("Backward seek (seconds)",AudioOptions.seekBack())
        val forward=number("Forward seek (seconds)",AudioOptions.seekForward())
        val scroll=ScrollView(activity).apply{addView(box)}
        AlertDialog.Builder(activity).setTitle("Playback preferences").setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Save"){_,_->
            p.edit().putInt("musicSpeed",50+music.progress*5).putInt("podcastSpeed",50+podcast.progress*5)
                .putBoolean("musicSilence",ms.isChecked).putBoolean("podcastSilence",ps.isChecked)
                .putBoolean("smartShuffle",smart.isChecked).putBoolean("fadePause",fade.isChecked)
                .putBoolean("continueOnTaskRemoval",keepPlaying.isChecked)
                .putInt("seekBack",(back.text.toString().toIntOrNull()?:15).coerceIn(5,120))
                .putInt("seekForward",(forward.text.toString().toIntOrNull()?:30).coerceIn(5,120)).apply();update()
        }.show()
    }
    private fun sleep(){
        val values=listOf(0,5,10,15,30,45,60,90,120,-1)
        choice("Stop playback", values.map{when(it){0->"Off";-1->"End of current track";else->"$it minutes"}}){i->
            service()?.sleep(values[i]);note("Sleep timer: "+(service()?.sleepStatus()?:"Unavailable"))
        }
    }
    private fun loop(){
        choice("A–B repeat",listOf("Set A at current position","Set B and repeat","Clear loop")){i->when(i){
            0->{service()?.markA();note(service()?.loopStatus()?:"Unavailable")}
            1->note(if(service()?.markB()==true)service()?.loopStatus().orEmpty() else "Set A first, then move at least 0.5 s forward")
            2->{service()?.clearLoop();note("Loop cleared")}
        }}
    }
    private fun bookmarks(){
        val player=controller()?:return
        val id=player.currentMediaItem?.mediaId?:run{note("Select a track first");return}
        val account=Telegram.accountId
        val key=canonical(id)
        if(!PersonalStore.validTrack(account,key))return
        fun entries():List<Long>{
            val values=PersonalStore.record(account,"bookmark:$key")?.value?.optJSONArray("positions")?:JSONArray()
            return (0 until values.length()).mapNotNull{values.optLong(it,-1).takeIf{ms->ms>=0}}.sorted()
        }
        val positions=entries()
        val at=player.currentPosition.coerceIn(0,604800000)
        fun stamp(ms:Long)=java.lang.String.format(java.util.Locale.US,"%d:%02d:%02d",ms/3600000,ms/60000%60,ms/1000%60)
        fun save(items:List<Long>){PersonalStore.change(account){PersonalStore.put(account,"bookmark:$key",JSONObject().put("positions",JSONArray(items.distinct().sorted().take(100))))}}
        val actions=listOf("Add bookmark at "+stamp(at))+positions.map{stamp(it)}
        choice("Bookmarks",actions){i->
            if(i==0){save(positions+at);note("Bookmark saved")}
            else {
                val pos=positions[i-1]
                choice(stamp(pos),listOf("Jump to bookmark","Delete bookmark")){action->
                    if(action==0&&controller()?.currentMediaItem?.mediaId==id){val live=controller();if(live?.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)==true)live.seekTo(pos)}
                    else if(action==1)save(positions.filter{it!=pos})
                }
            }
        }
    }
}
