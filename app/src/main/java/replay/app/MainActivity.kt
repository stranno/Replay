package replay.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.drinkless.tdlib.TdApi
import java.util.concurrent.Executors

@UnstableApi
class MainActivity:ComponentActivity(){
    private val updater by lazy{Updater(this)}
    private val worker=Executors.newSingleThreadExecutor();private val handler=Handler(Looper.getMainLooper())
    private lateinit var root:LinearLayout;private lateinit var body:LinearLayout;private lateinit var status:TextView
    private lateinit var header:LinearLayout
    private val ui=ReplayUiState()
    private var tracksByKey=emptyMap<String,Track>()
    private var queueVisible=false
    private val sourceWorker=Executors.newSingleThreadExecutor()
    private var pickerGeneration=0L
    private var loadGeneration=0L
    private fun reportStatus(message:String?) { val value=message.orEmpty();status.text=value;ui.status=value }
    private val progressTick=object:Runnable{override fun run(){if(foreground&&!isDestroyed){refreshNow();handler.postDelayed(this,500)}}}
    private var controller:MediaController?=null;private var future:com.google.common.util.concurrent.ListenableFuture<MediaController>?=null
    private var readyAccount=0L
    private var screen="auth";private var qrRequested=false
    private val prefs by lazy{getSharedPreferences("session",Context.MODE_PRIVATE)}
    private var foreground=false;private var connected=false;private var pendingSync=false;private var pendingVerify=false;private var retryMs=5000L
    private val retrySync=Runnable{if(foreground&&pendingSync)sync()}
    private var refreshScheduled=false
    private val refreshRows=Runnable{refreshScheduled=false;if(!isDestroyed&&foreground&&screen=="library")loadRows()}
    private val indexListener:()->Unit={runOnUiThread{if(!isDestroyed){if(!refreshScheduled){refreshScheduled=true;handler.postDelayed(refreshRows,350)}}}}
    private val gapListener:(Long)->Unit={chat->if(!isDestroyed)runCatching{worker.execute{if(Library.isSelected(Telegram.accountId,chat))runOnUiThread{if(!isDestroyed){pendingSync=true;handler.removeCallbacks(retrySync);handler.postDelayed(retrySync,1000)}}}};Unit}
    private val listener:()->Unit={runOnUiThread{if(!isDestroyed){val oldAccount=readyAccount;auth();val ready=Telegram.isConnected();if(ready&&!connected&&oldAccount==readyAccount&&readyAccount!=0L){pendingSync=true;if(foreground)sync()};connected=ready}}}
    private fun dp(v:Int)=(v*resources.displayMetrics.density+0.5f).toInt()
    private fun text(s:String,size:Float=16f)=TextView(this).apply{text=s;textSize=size;setTextColor(Color.WHITE);setPadding(dp(8),dp(6),dp(8),dp(6))}
    private fun button(s:String,action:()->Unit)=Button(this).apply{text=s;isAllCaps=false;setOnClickListener{action()}}
    private fun line()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    override fun onCreate(state:Bundle?){super.onCreate(state);root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(10),dp(8),dp(10),dp(8))};setContentView(root)
        header=line();root.addView(header);header.addView(text("Replay",28f).apply{setTextColor(Color.rgb(64,219,129));setTypeface(null,1)},LinearLayout.LayoutParams(0,-2,1f));header.addView(button("DBG"){Diagnostics.menu(this){controller}});header.addView(button("Updates"){updater.menu()})
        status=text("",12f);root.addView(status);body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};root.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        ui.theme=prefs.getString("uiTheme","system")?:"system";ui.dynamic=prefs.getBoolean("uiDynamic",false)
        Telegram.observe(listener);Telegram.observeGap(gapListener);Indexer.observe(indexListener)
        val f=MediaController.Builder(this,SessionToken(this,ComponentName(this,PlaybackService::class.java))).buildAsync();future=f
        f.addListener({if(!isDestroyed)runCatching{controller=f.get();controller?.addListener(object:Player.Listener{override fun onEvents(player:Player,events:Player.Events){refreshNow();if(queueVisible&&events.contains(Player.EVENT_TIMELINE_CHANGED))refreshQueue()}});refreshNow()}},mainExecutor)
        if(Telegram.hasClient())auth() else {val id=if(BuildConfig.TELEGRAM_API_ID>0)BuildConfig.TELEGRAM_API_ID else prefs.getInt("apiId",0);val hash=if(BuildConfig.TELEGRAM_API_ID>0)BuildConfig.TELEGRAM_API_HASH else prefs.getString("apiHash","").orEmpty();if(id>0&&hash.isNotBlank())start(id,hash) else credentials()}
        updater.autoCheck()
    }
    private fun refreshNow(){
        val p=controller?:return
        val id=p.currentMediaItem?.mediaId.orEmpty()
        if(id.isEmpty()||id.substringBefore('/').toLongOrNull()!=readyAccount){ui.now=NowUi();return}
        fun can(command:Int)=p.isCommandAvailable(command)
        val track=tracksByKey[id]
        ui.now=NowUi(id=id,title=p.mediaMetadata.title?.toString()?.takeIf{it.isNotBlank()}?:track?.title?:"Unknown title",
            artist=p.mediaMetadata.artist?.toString().orEmpty().ifBlank{track?.artist.orEmpty()},track=track,
            position=p.currentPosition.coerceAtLeast(0L),duration=p.duration.takeIf{it>0}?:0L,buffered=p.bufferedPosition.coerceAtLeast(0L),
            playing=p.playWhenReady&&p.playbackState!=Player.STATE_ENDED,buffering=p.playbackState==Player.STATE_BUFFERING,
            shuffle=p.shuffleModeEnabled,repeat=p.repeatMode,canPlay=can(Player.COMMAND_PLAY_PAUSE),
            canPrevious=can(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM),canNext=can(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM),
            canSeek=can(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),canShuffle=can(Player.COMMAND_SET_SHUFFLE_MODE),
            canRepeat=can(Player.COMMAND_SET_REPEAT_MODE),index=p.currentMediaItemIndex,queueSize=p.mediaItemCount)
        p.playerError?.let{reportStatus("Playback: ${it.message}")}
    }
    private fun refreshQueue(){
        if(!queueVisible)return
        val p=controller
        ui.queueEditable=p?.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)==true
        ui.queue=if(p==null||!p.isCommandAvailable(Player.COMMAND_GET_TIMELINE))emptyList()else List(p.mediaItemCount){i->
            val item=p.getMediaItemAt(i);val track=tracksByKey[item.mediaId]
            QueueUi(i,item.mediaId,item.mediaMetadata.title?.toString()?:track?.title?:"Unknown title",item.mediaMetadata.artist?.toString()?:track?.artist.orEmpty(),track)
        }
    }
    private fun transportCommand(action:String){val p=controller?:return
        when(action){
            "play"->if(p.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)){if(p.playWhenReady&&p.playbackState!=Player.STATE_ENDED)p.pause() else {if(p.playbackState==Player.STATE_ENDED&&p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))p.seekTo(0);p.play()}}
            "previous"->if(p.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))p.seekToPreviousMediaItem()
            "next"->if(p.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))p.seekToNextMediaItem()
            "shuffle"->if(p.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))p.shuffleModeEnabled=!p.shuffleModeEnabled
            "repeat"->if(p.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))p.repeatMode=when(p.repeatMode){Player.REPEAT_MODE_OFF->Player.REPEAT_MODE_ALL;Player.REPEAT_MODE_ALL->Player.REPEAT_MODE_ONE;else->Player.REPEAT_MODE_OFF}
        }
        refreshNow()
    }
    private fun start(id:Int,hash:String){try{prefs.edit().putInt("apiId",id).putString("apiHash",hash).apply();Telegram.start(this,id,hash);auth()}catch(e:Throwable){reportStatus(e.message);credentials()}}
    private fun credentials(){screen="auth";body.removeAllViews();body.addView(text("Telegram API credentials (my.telegram.org). Stored privately on this device."));val id=EditText(this).apply{hint="API ID";inputType=2};val hash=EditText(this).apply{hint="API hash"};body.addView(id);body.addView(hash);body.addView(button("Connect"){val n=id.text.toString().toIntOrNull();if(n!=null)start(n,hash.text.toString().trim())})}
    private fun prompt(label:String,secret:Boolean=false,action:(String)->Unit){val e=EditText(this).apply{if(secret)inputType=129};AlertDialog.Builder(this).setTitle(label).setView(e).setPositiveButton("Continue"){_,_->action(e.text.toString().trim())}.setNegativeButton("Cancel",null).show()}
    private fun resetLibraryUi(){pickerGeneration++;loadGeneration++;ui.picker=null;ui.tracks=emptyList();ui.sources=emptyList();ui.loaded=false;ui.queue=emptyList();ui.now=NowUi();queueVisible=false;tracksByKey=emptyMap()}
    private fun auth(){val s=Telegram.auth
        if(s is TdApi.AuthorizationStateReady){if(Telegram.accountId==0L){reportStatus("Connecting account…");return};if(readyAccount!=Telegram.accountId){resetLibraryUi();readyAccount=Telegram.accountId;library();sync()};return}
        if(readyAccount!=0L)resetLibraryUi()
        readyAccount=0;screen="auth";root.setPadding(dp(10),dp(8),dp(10),dp(8));window.statusBarColor=0xff121212.toInt();window.navigationBarColor=0xff121212.toInt();androidx.core.view.WindowCompat.getInsetsController(window,window.decorView).apply{isAppearanceLightStatusBars=false;isAppearanceLightNavigationBars=false};header.visibility=View.VISIBLE;status.visibility=View.VISIBLE;body.removeAllViews();reportStatus(Telegram.authError?:"Connect to Telegram")
        when(s){
            is TdApi.AuthorizationStateWaitPhoneNumber->{body.addView(button("Log in with phone"){prompt("Phone (+country code)"){Telegram.authorize(TdApi.SetAuthenticationPhoneNumber(it,null))}});body.addView(button("Log in with QR"){if(!qrRequested||Telegram.authError!=null){qrRequested=true;Telegram.authorize(TdApi.RequestQrCodeAuthentication(longArrayOf()))}})}
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation->{val size=dp(250);val qr=QRCodeWriter().encode(s.link,BarcodeFormat.QR_CODE,size,size);val pixels=IntArray(size*size){i->if(qr[i%size,i/size])Color.BLACK else Color.WHITE};body.addView(ImageView(this).apply{setImageBitmap(Bitmap.createBitmap(pixels,size,size,Bitmap.Config.ARGB_8888))},LinearLayout.LayoutParams(size,size));body.addView(text("Telegram > Settings > Devices > Link Desktop Device"))}
            is TdApi.AuthorizationStateWaitCode->body.addView(button("Enter code"){prompt("Telegram login code"){Telegram.authorize(TdApi.CheckAuthenticationCode(it))}})
            is TdApi.AuthorizationStateWaitPassword->body.addView(button("Enter password"){prompt("Two-step verification",true){Telegram.authorize(TdApi.CheckAuthenticationPassword(it))}})
            is TdApi.AuthorizationStateWaitEmailAddress->body.addView(button("Email address"){prompt("Email address"){Telegram.authorize(TdApi.SetAuthenticationEmailAddress(it))}})
            is TdApi.AuthorizationStateWaitEmailCode->body.addView(button("Email code"){prompt("Email verification code"){Telegram.authorize(TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode(it)))}})
            else->body.addView(text(s?.javaClass?.simpleName?:"Starting TDLib…"))
        }
    }
    private fun sync(verify:Boolean=false){
        pendingSync=true;pendingVerify=pendingVerify||verify
        if(readyAccount==0L||!foreground||!Telegram.isConnected()){if(readyAccount!=0L)reportStatus("Waiting for Telegram…");return}
        if(Indexer.busy){handler.removeCallbacks(retrySync);handler.postDelayed(retrySync,1000);return}
        val requestedVerify=pendingVerify
        val started=Indexer.sync(requestedVerify,{msg->runOnUiThread{if(!isDestroyed)reportStatus(msg)}},{ok->runOnUiThread{
            if(!isDestroyed){if(screen=="library")loadRows();if(!ok)pendingSync=true
                if(ok)retryMs=5000L
                if(foreground&&pendingSync){handler.removeCallbacks(retrySync);handler.postDelayed(retrySync,if(ok)500L else retryMs);if(!ok)retryMs=(retryMs*2).coerceAtMost(60000L)}
            }
        }})
        if(started){pendingSync=false;pendingVerify=false;handler.removeCallbacks(retrySync)}
    }
    private fun library(){
        screen="library";body.removeAllViews();header.visibility=View.GONE;status.visibility=View.GONE
        root.setPadding(0,0,0,0)
        val compose=ComposeView(this).apply{
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { ReplayLibrary(ui, actions) }
        }
        body.addView(compose,LinearLayout.LayoutParams(-1,-1))
        loadRows()
    }
    private fun loadRows(){
        if(screen!="library"||readyAccount==0L)return
        val generation=++loadGeneration;val account=readyAccount
        worker.execute{
            try{
                val queryAt=if(Diagnostics.enabled)Diagnostics.now() else 0L
                val sources=Library.sources(account)
                val selected=sources.mapTo(hashSetOf()){it.chat}
                val result=Library.tracks(account).filter{it.chat in selected}
                if(queryAt!=0L)Diagnostics.search(Diagnostics.now()-queryAt,result.size)
                runOnUiThread{
                    if(!isDestroyed&&generation==loadGeneration&&screen=="library"&&account==readyAccount){
                        ui.sources=sources;ui.tracks=result;tracksByKey=result.associateBy{it.key};ui.loaded=true;ui.artRevision++
                        refreshNow();if(queueVisible)refreshQueue()
                        if(!Indexer.busy)reportStatus(if(Indexer.lastStatus.startsWith("Index paused"))Indexer.lastStatus else "${result.size} tracks")
                    }
                }
            }catch(e:Exception){runOnUiThread{if(!isDestroyed&&generation==loadGeneration)reportStatus("Library: ${e.message}")}}
        }
    }
    private fun playRows(snapshot:List<Track>,index:Int,shuffle:Boolean){
        val p=controller?:run{reportStatus("Connecting playback service…");return}
        if(index !in snapshot.indices||!p.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS))return
        val selected=ui.sources.mapTo(hashSetOf()){it.chat}
        if(snapshot.any{it.account!=readyAccount||it.chat !in selected})return
        // Preserve the existing bounded Binder calls and prepare immediately.
        val start=(index-50).coerceAtLeast(0);val end=(index+50).coerceAtMost(snapshot.size)
        if(p.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))p.shuffleModeEnabled=shuffle
        p.setMediaItems(snapshot.subList(start,end).map{it.item()},index-start,0L);p.prepare();p.play()
        for(chunk in snapshot.take(start).chunked(100).asReversed())p.addMediaItems(0,chunk.map{it.item()})
        for(chunk in snapshot.drop(end).chunked(100))p.addMediaItems(chunk.map{it.item()})
        refreshNow()
    }
    private fun openPicker(){
        if(!ui.loaded||readyAccount==0L||ui.picker!=null)return
        val selected=ui.sources.associate{it.chat to it.name}
        ui.picker=SourcePickerUi(selected,selected.map{ChatChoice(it.key,it.value)},loading=false,mainLimit=0)
        fetchChoices(false,null)
    }
    private fun fetchChoices(archived:Boolean,query:String?){
        val old=ui.picker?:return
        if(old.loading||old.saving)return
        val generation=++pickerGeneration;val account=readyAccount
        val limit=(if(archived)old.archiveLimit else old.mainLimit)+100
        ui.picker=old.copy(loading=true,error="")
        sourceWorker.execute{
            try{
                // Only chat metadata is read here, when the user explicitly opens/browses the chooser.
                val chats=if(query!=null)Telegram.findChats(query)else Telegram.chats(limit,archived)
                val choices=chats.filter{it.type is TdApi.ChatTypeSupergroup||it.type is TdApi.ChatTypeBasicGroup}.map{ChatChoice(it.id,it.title)}
                runOnUiThread{
                    if(!isDestroyed&&account==readyAccount&&generation==pickerGeneration)ui.picker?.let{current->
                        ui.picker=current.copy(choices=(current.choices+choices).distinctBy{it.id},loading=false,
                            mainLimit=if(query==null&&!archived)limit else current.mainLimit,
                            archiveLimit=if(query==null&&archived)limit else current.archiveLimit)
                    }
                }
            }catch(e:Exception){runOnUiThread{if(!isDestroyed&&account==readyAccount&&generation==pickerGeneration)ui.picker=ui.picker?.copy(loading=false,error=e.message?:"Unable to load chats")}}
        }
    }
    private fun savePicker(){
        val current=ui.picker?:return
        if(current.loading||current.saving)return
        val a=readyAccount;val generation=++pickerGeneration;val selected=current.selected.toMap()
        if(a==0L)return
        ui.picker=current.copy(saving=true,error="")
        worker.execute{
            try{
                if(a!=Telegram.accountId)throw IllegalStateException("Telegram account changed")
                Library.select(a,selected)
                runOnUiThread{
                    if(!isDestroyed&&generation==pickerGeneration&&a==readyAccount){
                        // Drop queued items from a source explicitly removed from Replay.
                        controller?.let{p->if(p.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)&&p.isCommandAvailable(Player.COMMAND_GET_TIMELINE)){
                            for(i in p.mediaItemCount-1 downTo 0){
                                val parts=p.getMediaItemAt(i).mediaId.split('/')
                                if(parts.getOrNull(0)?.toLongOrNull()==a&&parts.getOrNull(1)?.toLongOrNull()?.let{it !in selected}==true)p.removeMediaItem(i)
                            }
                        }}
                        ui.picker=null
                        ui.sources=selected.map{(id,name)->ui.sources.firstOrNull{it.chat==id}?.copy(name=name)?:Source(id,name,0,0,0)}.sortedBy{it.name.lowercase()};ui.tracks=ui.tracks.filter{it.chat in selected}
                        tracksByKey=ui.tracks.associateBy{it.key}
                        loadRows();sync()
                    }
                }
            }catch(e:Exception){runOnUiThread{if(!isDestroyed&&generation==pickerGeneration)ui.picker=ui.picker?.copy(saving=false,error=e.message?:"Unable to save sources")}}
        }
    }
    private val actions=object:ReplayActions{
        override fun play(rows:List<Track>,index:Int,shuffle:Boolean)=playRows(rows,index,shuffle)
        override fun transport(action:String)=transportCommand(action)
        override fun seek(id:String,position:Long){controller?.let{p->if(p.currentMediaItem?.mediaId==id&&p.duration>0&&p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))p.seekTo(position.coerceIn(0L,p.duration))}}
        override fun showQueue(visible:Boolean){queueVisible=visible;if(visible)refreshQueue()else ui.queue=emptyList()}
        override fun jumpQueue(index:Int,id:String){controller?.let{p->if(index in 0 until p.mediaItemCount&&p.getMediaItemAt(index).mediaId==id&&p.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)){p.seekToDefaultPosition(index);if(p.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))p.play()}}}
        override fun editQueue(index:Int,id:String,action:String){controller?.let{p->
            if(index in 0 until p.mediaItemCount&&p.getMediaItemAt(index).mediaId==id&&p.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)){
                when(action){"up"->if(index>0)p.moveMediaItem(index,index-1);"down"->if(index<p.mediaItemCount-1)p.moveMediaItem(index,index+1);"remove"->p.removeMediaItem(index)}
                refreshQueue()
            }
        }}
        override fun openSources()=openPicker()
        override fun loadChats(archived:Boolean)=fetchChoices(archived,null)
        override fun searchChats(query:String)=fetchChoices(false,query)
        override fun toggleSource(choice:ChatChoice){ui.picker?.let{p->if(!p.saving){val selected=p.selected.toMutableMap();if(choice.id in selected)selected.remove(choice.id)else selected[choice.id]=choice.name;ui.picker=p.copy(selected=selected)}}}
        override fun saveSources()=savePicker()
        override fun closeSources(){if(ui.picker?.saving!=true){pickerGeneration++;ui.picker=null}}
        override fun sync(){AlertDialog.Builder(this@MainActivity).setTitle("Library synchronization").setItems(arrayOf("Sync now","Verify full history (keep cached files)")){_,i->this@MainActivity.sync(i==1)}.show()}
        override fun settings()=this@MainActivity.settings()
        override fun diagnostics()=Diagnostics.menu(this@MainActivity){controller}
        override fun updates()=updater.menu()
        override fun theme(mode:String,dynamic:Boolean){ui.theme=mode;ui.dynamic=dynamic;prefs.edit().putString("uiTheme",mode).putBoolean("uiDynamic",dynamic).apply()}
    }
    private fun settings(){val p=Library.prefs();val view=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))};val complete=CheckBox(this).apply{text="Wait for full download before playing";isChecked=p.getBoolean("complete",false)};view.addView(complete);val eventDriven=CheckBox(this).apply{text="Event-driven streaming (recommended)";isChecked=p.getBoolean("eventWait",true)};view.addView(eventDriven);view.addView(text("Off: legacy 100 ms polling. On: TDLib file updates, 500 ms fallback. Applies on next source open.",12f));val mins=EditText(this).apply{inputType=2;setText((p.getInt("prefetch",900)/60).toString())};val cache=EditText(this).apply{inputType=2;setText(p.getInt("cacheMiB",512).toString())};view.addView(text("Prefetch minutes (0–60)"));view.addView(mins);view.addView(text("Audio cache target (MiB, 64–8192)"));view.addView(cache);AlertDialog.Builder(this).setTitle("Playback & storage").setView(view).setNegativeButton("Cancel",null).setPositiveButton("Save"){_,_->p.edit().putBoolean("complete",complete.isChecked).putBoolean("eventWait",eventDriven.isChecked).putInt("prefetch",(mins.text.toString().toIntOrNull()?:15).coerceIn(0,60)*60).putInt("cacheMiB",(cache.text.toString().toIntOrNull()?:512).coerceIn(64,8192)).apply()}.show()}
    override fun onResume(){super.onResume();foreground=true;handler.removeCallbacks(progressTick);handler.post(progressTick);Telegram.activityResumed();if(readyAccount!=0L){loadRows();sync()}}
    override fun onPause(){foreground=false;handler.removeCallbacks(progressTick);handler.removeCallbacks(retrySync);Telegram.activityPaused();super.onPause()}
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?){super.onActivityResult(requestCode,resultCode,data);if(requestCode==718)updater.permissionResult()}
    override fun onDestroy(){updater.close();Telegram.remove(listener);Telegram.removeGap(gapListener);Indexer.remove(indexListener);future?.let{MediaController.releaseFuture(it)};worker.shutdownNow();sourceWorker.shutdownNow();handler.removeCallbacksAndMessages(null);super.onDestroy()}
}
