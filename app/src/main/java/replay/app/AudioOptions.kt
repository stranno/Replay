package replay.app

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONArray
import org.json.JSONObject

/** EQ definitions are account-scoped and synchronized. Selection, activation and
 * output-dependent effects remain local to each phone. */
internal object AudioOptions {
    private val p get()=Library.prefs()
    private val local get()=Library.app.getSharedPreferences("audio-profiles",Context.MODE_PRIVATE)
    val profile=AudioDsp.parse("")
    private const val DEFAULT="Default"
    private val profilesLock=Any()
    // Guard local edits while the sync worker is importing newer remote records.
    private val pending=mutableMapOf<Pair<Long,String>,Long>()
    private var editSerial=0L
    private fun definitionsPrefs(a:Long):android.content.SharedPreferences{
        if(a==0L)return local
        val prefs=Library.app.getSharedPreferences("audio-profiles-$a",Context.MODE_PRIVATE)
        // Migrate old device-local definitions only into the first authenticated account.
        if(!local.contains("legacyAccount")){
            val editor=prefs.edit()
            for((k,v) in local.all){
                if(k.startsWith("eq:")&&v is String&&runCatching{EqProfileRecord.validate(EqProfileRecord.key(k.removePrefix("eq:")),k.removePrefix("eq:"),v)}.isSuccess&&!prefs.contains(k))editor.putString(k,v)
            }
            editor.apply();local.edit().putLong("legacyAccount",a).apply()
        }
        return prefs
    }
    private fun definitions(a:Long):Map<String,String> = definitionsPrefs(a).all.mapNotNull{(k,v)->
        if(k.startsWith("eq:")&&v is String)k.removePrefix("eq:") to v else null
    }.toMap()
    private fun recordValue(name:String,text:String)=JSONObject().put("name",name).put("text",text)
    /** Called on PersonalStore.worker after remote merge, so legacy definitions
     * only seed missing records. Imported profiles must not echo into the outbox. */
    fun mergeProfiles(a:Long):Boolean{
        val records=PersonalStore.eqProfiles(a)
        val remoteNames=records.mapTo(hashSetOf()){it.value.getString("name")}
        val seeds=mutableListOf<Pair<String,String>>()
        var changed=false
        synchronized(profilesLock){
            if(a!=Telegram.accountId)return false
            val prefs=definitionsPrefs(a)
            for((name,text) in definitions(a)){
                if(name !in remoteNames&&(a to name) !in pending)seeds.add(name to text)
            }
            val editor=prefs.edit()
            for(r in records){
                val name=r.value.getString("name");val text=r.value.getString("text")
                if((a to name) !in pending&&prefs.getString("eq:$name",null)!=text){
                    editor.putString("eq:$name",text);changed=true
                }
            }
            if(changed)editor.apply()
        }
        for((name,text) in seeds)if(a==Telegram.accountId){
            // A simultaneous edit will be queued after this task and win.
            PersonalStore.put(a,EqProfileRecord.key(name),recordValue(name,text))
        }
        return changed
    }
    fun route():String {
        val am=Library.app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if(Build.VERSION.SDK_INT<33)return DEFAULT
        return runCatching{
            val attrs=android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val device=am.getAudioDevicesForAttributes(attrs).firstOrNull()?:return@runCatching DEFAULT
            val name=device.productName?.toString()?.take(80).orEmpty().ifBlank{"Audio output"}
            "$name [${device.type}]"
        }.getOrDefault(DEFAULT)
    }
    fun mode()=p.getInt("gainMode",0).coerceIn(0,3)
    fun profileKey()=local.getString("selected","")?.takeIf{it.isNotBlank()}?:route()
    fun selected()=local.getString("selected","").orEmpty()
    fun select(key:String){local.edit().putString("selected",key).apply()}
    fun names():List<String> = synchronized(profilesLock){
        (listOf(DEFAULT,route())+definitions(Telegram.accountId).keys+selected().takeIf{it.isNotBlank()}.orEmpty()).filter{it.isNotBlank()}.distinct().sorted()
    }
    fun text(key:String):String=synchronized(profilesLock){
        val prefs=definitionsPrefs(Telegram.accountId)
        prefs.getString("eq:$key",null)?:prefs.getString("eq:$DEFAULT","").orEmpty()
    }
    fun save(key:String,text:String){
        val recordKey=EqProfileRecord.key(key)
        EqProfileRecord.validate(recordKey,key,text)
        val a=Telegram.accountId
        synchronized(profilesLock){
            definitionsPrefs(a).edit().putString("eq:$key",text).apply()
            if(a!=0L){
                val version=++editSerial;val identity=a to key
                val at=System.currentTimeMillis()
                pending[identity]=version
                PersonalStore.worker.execute{
                    try{PersonalStore.put(a,recordKey,recordValue(key,text),at)}
                    finally{synchronized(profilesLock){if(pending[identity]==version)pending.remove(identity)}}
                }
            }
        }
    }
    fun enabled()=p.getBoolean("eqEnabled",false)
    fun protect()=p.getBoolean("protectClipping",true)
    fun balance()=p.getInt("audioBalance",0).coerceIn(-100,100)
    fun compress()=p.getBoolean("audioCompression",false)
    fun speed(podcast:Boolean)=p.getInt(if(podcast)"podcastSpeed" else "musicSpeed",100).coerceIn(50,300)
    fun skipSilence(podcast:Boolean)=p.getBoolean(if(podcast)"podcastSilence" else "musicSilence",false)
    fun seekBack()=p.getInt("seekBack",15).coerceIn(5,120)
    fun seekForward()=p.getInt("seekForward",30).coerceIn(5,120)
    fun smart()=p.getBoolean("smartShuffle",false)
    fun fade()=p.getBoolean("fadePause",false)
    // Device-local lifecycle preference; older syncing clients need no new record type.
    fun continueOnTaskRemoval()=p.getBoolean("continueOnTaskRemoval",false)
}

@UnstableApi
internal class AdvancedPlayback(private val player:ExoPlayer,private val processor:ReplayAudioProcessor){
    private var lastKey=""
    private var gain:AudioDsp.Gain?=null
    private var gainKey=""
    private var metadataKnown=false
    private var track:Track?=null
    private var configKey=""
    private var lastRouteAt=0L
    private var route=""
    private var currentProfile=""
    private var speedKey=""
    private var lastLookupAt=0L
    private var sleepAt=0L
    private var sleepKey=""
    private var loopKey=""
    private var a=-1L
    private var b=-1L
    private var fadeToken=0L
    private var fadeRunning=false
    private var fadeBase=1f
    private val handler=android.os.Handler(android.os.Looper.getMainLooper())
    private var lookupGeneration=0L
    private val lookup=java.util.concurrent.Executors.newSingleThreadExecutor()
    private var lookupBusy=false
    private var lookupTries=0
    private var closed=false
    private var gainLabel="off"
    private var lastSaved=0L
    private var lastQueueJson=""
    private var saving=false

    fun settingsChanged(){configKey="";speedKey="";lastRouteAt=0;update()}
    fun transition(reason:Int){
        cancelFade()
        // Stop at the next item rather than allowing a timer to persist across a new choice.
        if(sleepKey.isNotEmpty()&&(player.currentMediaItem?.mediaId!=sleepKey||reason==Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)){sleepKey="";player.pause()}
        if(loopKey.isNotEmpty()&&player.currentMediaItem?.mediaId!=loopKey)clearLoop()
        update()
    }
    fun update(){
        if(closed)return
        val now=SystemClock.elapsedRealtime()
        val key=player.currentMediaItem?.mediaId.orEmpty()
        if(key!=lastKey){
            lastKey=key;gain=null;track=null;gainKey="";metadataKnown=false;configKey="";speedKey="";lastLookupAt=0;lookupGeneration++;lookupTries=0
        }
        if(key.isNotEmpty()&&!lookupBusy&&(gainKey!=key||(!metadataKnown&&AudioOptions.mode()!=0&&lookupTries<5&&now-lastLookupAt>=3000))){
            lookupBusy=true;lastLookupAt=now;lookupTries++
            val generation=lookupGeneration
            lookup.execute{
                val t=runCatching{Library.track(key)}.getOrNull()
                val g=t?.let{runCatching{Library.gain(it)}.getOrNull()}
                handler.post{
                    lookupBusy=false
                    if(!closed&&generation==lookupGeneration&&key==player.currentMediaItem?.mediaId){
                        track=t;gain=g;gainKey=key;metadataKnown=g?.present()==true;update()
                    }
                }
            }
        }
        if(lastRouteAt==0L||now-lastRouteAt>=3000L){
            lastRouteAt=now;route=AudioOptions.route()
        }
        currentProfile=AudioOptions.selected().ifBlank{route.ifBlank{"Default"}}
        val eqText=if(AudioOptions.enabled())AudioOptions.text(currentProfile) else ""
        val mode=AudioOptions.mode()
        val album=player.mediaMetadata.albumTitle?.toString().orEmpty()
        val artist=player.mediaMetadata.artist?.toString().orEmpty()
        fun sameAlbum(index:Int):Boolean{
            if(index !in 0 until player.mediaItemCount)return false
            val m=player.getMediaItemAt(index).mediaMetadata
            return album.isNotBlank()&&album==m.albumTitle?.toString()&&artist==m.artist?.toString()
        }
        val albumContext=!player.shuffleModeEnabled&&album.isNotBlank()&&(sameAlbum(player.currentMediaItemIndex-1)||sameAlbum(player.currentMediaItemIndex+1))
        val db=AudioDsp.selectedGain(gain,mode,albumContext)
        val peak=AudioDsp.selectedPeak(gain,mode,albumContext)
        val ck=listOf(eqText,db,peak,AudioOptions.balance(),AudioOptions.protect(),AudioOptions.compress()).toString()
        if(ck!=configKey){
            configKey=ck
            val profile=runCatching{AudioDsp.parse(eqText)}.getOrDefault(AudioOptions.profile)
            processor.setConfig(AudioDsp.Config(profile,db,peak,AudioOptions.balance()/100.0,AudioOptions.protect(),AudioOptions.compress()))
        }
        gainLabel=if(mode==0)"off" else if(gain?.present()!=true)"no tags" else "${if(mode==2||mode==3&&albumContext)"album" else "track"} / ${java.lang.String.format(java.util.Locale.US,"%.2f",db)} dB"
        val podcast=track?.let{PersonalStore.current(it.account).podcast(it)}?:(player.duration>=1200000)
        val speed=AudioOptions.speed(podcast)
        val skip=AudioOptions.skipSilence(podcast)
        val sk="$key/$podcast/$speed/$skip"
        if(sk!=speedKey){
            speedKey=sk
            if(player.playbackParameters.speed!=speed/100f)player.setPlaybackSpeed(speed/100f)
            if(player.skipSilenceEnabled!=skip)player.setSkipSilenceEnabled(skip)
        }
        if(sleepAt>0&&now>=sleepAt){sleepAt=0;player.pause();Diagnostics.event("Sleep timer elapsed")}
        if(sleepKey.isNotEmpty()&&player.playbackState==Player.STATE_ENDED){sleepKey="";player.pause()}
        if(!Downloads.isClearing&&now-lastSaved>=15000){lastSaved=now;saveQueue()}
    }

    fun debug()="DSP: ${processor.debug()} | ReplayGain: $gainLabel | output profile: $currentProfile | speed ${player.playbackParameters.speed}× | skip silence ${player.skipSilenceEnabled}"
    fun reset(){processor.resetStats()}
    fun sleep(minutes:Int){
        sleepKey="";sleepAt=if(minutes>0)SystemClock.elapsedRealtime()+minutes*60000L else 0L
        if(minutes<0)sleepKey=player.currentMediaItem?.mediaId.orEmpty()
    }
    fun sleepStatus()=when{sleepKey.isNotEmpty()->"End of track";sleepAt>0->"${((sleepAt-SystemClock.elapsedRealtime()).coerceAtLeast(0)+59999)/60000} min remaining";else->"Off"}
    fun markA(){loopKey=player.currentMediaItem?.mediaId.orEmpty();a=player.currentPosition;b=-1}
    fun markB():Boolean{
        val end=player.currentPosition
        if(loopKey!=player.currentMediaItem?.mediaId||a<0||end-a<500)return false
        b=end;handler.removeCallbacks(loopTick);handler.post(loopTick);return true
    }
    private val loopTick=object:Runnable{override fun run(){
        if(closed||a<0||b<=a||loopKey!=player.currentMediaItem?.mediaId)return
        if(player.isPlaying&&player.currentPosition>=b)player.seekTo(a)
        handler.postDelayed(this,75)
    }}
    fun clearLoop(){a=-1;b=-1;loopKey="";handler.removeCallbacks(loopTick)}
    fun loopStatus()=if(a<0)"Off" else "A=${a/1000}s" + (if(b>a)" / B=${b/1000}s" else " (set B)")
    fun clearQueue(){val account=Telegram.accountId;if(account!=0L)queuePrefs(account).edit().remove("saved").apply();lastQueueJson=""}
    private fun queuePrefs(account:Long)=Library.app.getSharedPreferences("replay-queue-$account",Context.MODE_PRIVATE)
    private fun saveQueue(){
        val account=Telegram.accountId
        if(account==0L||player.mediaItemCount==0||saving)return
        val count=player.mediaItemCount
        // Keep bounded queue around the active track; no Binder payload.
        val current=player.currentMediaItemIndex.coerceIn(0,count-1)
        val start=(current-1000).coerceAtLeast(0);val end=(start+2000).coerceAtMost(count)
        val keys=JSONArray()
        for(i in start until end){
            val id=player.getMediaItemAt(i).mediaId
            if(!id.startsWith("$account/"))return
            keys.put(id)
        }
        val json=JSONObject().put("keys",keys).put("index",current-start).put("pos",player.currentPosition.coerceAtLeast(0)).put("shuffle",player.shuffleModeEnabled).toString()
        if(json!=lastQueueJson){lastQueueJson=json;queuePrefs(account).edit().putString("saved",json).apply()}
    }
    fun restoreQueue(done:(Boolean)->Unit){
        val account=Telegram.accountId
        val previous=player.currentMediaItem?.mediaId
        val json=queuePrefs(account).getString("saved",null)
        if(account==0L||json==null||saving||Downloads.isClearing){done(false);return}
        saving=true
        lookup.execute{
            val result=runCatching{
                val data=JSONObject(json);val keys=data.getJSONArray("keys")
                require(keys.length() in 1..2000)
                val oldIndex=data.getInt("index").coerceIn(0,keys.length()-1)
                val desired=keys.getString(oldIndex)
                val items=(0 until keys.length()).mapNotNull{Library.track(keys.getString(it))?.item()}
                val nextIndex=items.indexOfFirst{it.mediaId==desired}
                Triple(items,nextIndex.coerceAtLeast(0),if(nextIndex>=0)data.optLong("pos").coerceAtLeast(0) else 0L) to data.optBoolean("shuffle")
            }.getOrNull()
            handler.post{
                saving=false
                if(closed||account!=Telegram.accountId||Downloads.isClearing||previous!=player.currentMediaItem?.mediaId||result==null||result.first.first.isEmpty()){done(false);return@post}
                val (items,index,pos)=result.first
                player.pause();player.shuffleModeEnabled=result.second;player.setMediaItems(items,index,pos);player.prepare();done(true)
            }
        }
    }
    fun toggleFade():Boolean{
        if(!AudioOptions.fade()||player.mediaItemCount==0||player.playbackState!=Player.STATE_READY)return false
        cancelFade()
        fadeBase=player.volume;val wasPlaying=player.playWhenReady;val token=++fadeToken;fadeRunning=true
        if(!wasPlaying){player.volume=0f;player.play()}
        for(i in 1..8)handler.postDelayed({
            if(fadeRunning&&fadeToken==token&&!closed){
                player.volume=fadeBase*(if(wasPlaying)1f-i/8f else i/8f)
                if(i==8){if(wasPlaying)player.pause();player.volume=fadeBase;fadeRunning=false}
            }
        },i*25L)
        return true
    }
    fun cancelFade(){if(fadeRunning){fadeToken++;player.volume=fadeBase;fadeRunning=false}}
    fun close(){if(closed)return;saveQueue();closed=true;cancelFade();handler.removeCallbacksAndMessages(null);lookup.shutdownNow()}
}
