package replay.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
    private var pendingEqImport:String?=null
    private val advancedMenus by lazy{AdvancedMenus(this,{controller},{key->catalog.canonical(key)},{key->
        pendingEqImport=key
        val intent=android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply{
            type="*/*";addCategory(android.content.Intent.CATEGORY_OPENABLE)
        }
        runCatching{startActivityForResult(intent,719)}.onFailure{pendingEqImport=null;reportStatus("Cannot open file picker")}
    })}
    private val worker=Executors.newSingleThreadExecutor();private val handler=Handler(Looper.getMainLooper())
    private lateinit var root:LinearLayout;private lateinit var body:LinearLayout;private lateinit var status:TextView
    private lateinit var header:LinearLayout
    private val ui=ReplayUiState()
    private var tracksByKey=emptyMap<String,Track>()
    @Volatile private var catalog=RecordingCatalog(emptyList(),false)
    private var queueVisible=false
    private var lyricsVisible=false
    private val sourceWorker=Executors.newSingleThreadExecutor()
    private var pickerGeneration=0L
    private var loadGeneration=0L
    private fun reportStatus(message:String?) { val value=message.orEmpty();status.text=value;ui.status=value }
    private val progressTick=object:Runnable{override fun run(){if(foreground&&!isDestroyed){refreshNow();handler.postDelayed(this,if(lyricsVisible&&ui.now.playing&&!ui.now.buffering)75L else 500L)}}}
    private var controller:MediaController?=null;private var future:com.google.common.util.concurrent.ListenableFuture<MediaController>?=null
    private var readyAccount=0L
    private var screen="auth";private var qrRequested=false
    private val prefs by lazy{getSharedPreferences("session",Context.MODE_PRIVATE)}
    private var foreground=false;private var connected=false;private var pendingSync=false;private var pendingVerify=false;private var retryMs=5000L
    private val retrySync=Runnable{if(foreground&&pendingSync)sync()}
    private var refreshScheduled=false
    private val refreshRows=Runnable{refreshScheduled=false;if(!isDestroyed&&foreground&&screen=="library")loadRows()}
    private val indexListener:()->Unit={runOnUiThread{if(!isDestroyed){if(!refreshScheduled){refreshScheduled=true;handler.postDelayed(refreshRows,350)}}}}
    private val personalListener:()->Unit={runOnUiThread{if(!isDestroyed&&readyAccount!=0L)ui.personal=catalog.project(PersonalStore.current(readyAccount))}}
    private val gapListener:(Long)->Unit={chat->if(!isDestroyed)runCatching{worker.execute{if(Library.isSelected(Telegram.accountId,chat))runOnUiThread{if(!isDestroyed){pendingSync=true;handler.removeCallbacks(retrySync);handler.postDelayed(retrySync,1000)}}}};Unit}
    private val listener:()->Unit={runOnUiThread{if(!isDestroyed){val oldAccount=readyAccount;auth();val ready=Telegram.isConnected();if(ready&&!connected&&oldAccount==readyAccount&&readyAccount!=0L){pendingSync=true;if(foreground)sync();PersonalSync.request()};connected=ready}}}
    private fun dp(v:Int)=(v*resources.displayMetrics.density+0.5f).toInt()
    private fun text(s:String,size:Float=16f)=TextView(this).apply{text=s;textSize=size;setTextColor(Color.WHITE);setPadding(dp(8),dp(6),dp(8),dp(6))}
    private fun button(s:String,action:()->Unit)=Button(this).apply{text=s;isAllCaps=false;setOnClickListener{action()}}
    private fun line()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    override fun onCreate(state:Bundle?){super.onCreate(state);root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(10),dp(8),dp(10),dp(8))};setContentView(root)
        header=line();root.addView(header);header.addView(text("Replay",28f).apply{setTextColor(Color.rgb(64,219,129));setTypeface(null,1)},LinearLayout.LayoutParams(0,-2,1f));header.addView(button("DBG"){Diagnostics.menu(this){controller}});header.addView(button("Updates"){updater.menu()})
        status=text("",12f);root.addView(status);body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};root.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        ui.theme=prefs.getString("uiTheme","system")?:"system";ui.dynamic=prefs.getBoolean("uiDynamic",false);ui.songSort=Library.prefs().getInt("songSort",0);ui.albumsByTitle=Library.prefs().getBoolean("albumsByTitle",false)
        Telegram.observe(listener);Telegram.observeGap(gapListener);Indexer.observe(indexListener);PersonalStore.observe(personalListener)
        connectPlayback()
        if(Telegram.hasClient())auth() else {val id=if(BuildConfig.TELEGRAM_API_ID>0)BuildConfig.TELEGRAM_API_ID else prefs.getInt("apiId",0);val hash=if(BuildConfig.TELEGRAM_API_ID>0)BuildConfig.TELEGRAM_API_HASH else prefs.getString("apiHash","").orEmpty();if(id>0&&hash.isNotBlank())start(id,hash) else credentials()}
        widgetIntent(intent)
        updater.autoCheck()
    }
    override fun onNewIntent(intent:Intent){super.onNewIntent(intent);setIntent(intent);widgetIntent(intent)}
    private fun widgetIntent(intent:Intent){
        ui.widgetDestination=when(intent.action){"replay.app.widget.OPEN_PLAYER"->"player";"replay.app.widget.OPEN_QUEUE"->"queue";else->""}
    }
    private fun connectPlayback(retries:Int=3){
        if(isDestroyed||future!=null||controller!=null)return
        val f=MediaController.Builder(this,SessionToken(this,ComponentName(this,PlaybackService::class.java))).buildAsync();future=f
        f.addListener({
            if(!isDestroyed&&future===f){
                val p=runCatching{f.get()}.getOrNull()
                if(p!=null){
                    controller=p
                    p.addListener(object:Player.Listener{override fun onEvents(player:Player,events:Player.Events){refreshNow();if(queueVisible&&events.contains(Player.EVENT_TIMELINE_CHANGED))refreshQueue()}})
                    refreshNow();if(queueVisible)refreshQueue()
                }else{
                    future=null
                    MediaController.releaseFuture(f)
                    // A previous service may be finishing task-removal teardown.
                    // Retry briefly, only while the UI is actually in the foreground.
                    if(retries>0)handler.postDelayed({if(foreground&&!isDestroyed)connectPlayback(retries-1)},350)
                }
            }
        },mainExecutorCompat())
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
            "play"->if(p.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)){if(PlaybackService.advanced()?.toggleFade()==true)return;if(p.playWhenReady&&p.playbackState!=Player.STATE_ENDED)p.pause() else {if(p.playbackState==Player.STATE_ENDED&&p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))p.seekTo(0);p.play()}}
            "previous"->if(p.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))p.seekToPreviousMediaItem()
            "next"->if(p.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))p.seekToNextMediaItem()
            "seekBack","seekForward"->if(p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)){
                val delta=if(action=="seekBack")-AudioOptions.seekBack()*1000L else AudioOptions.seekForward()*1000L
                val at=(p.currentPosition+delta).coerceAtLeast(0)
                p.seekTo(if(p.duration>0)at.coerceAtMost(p.duration) else at)
            }
            "shuffle"->if(p.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))p.shuffleModeEnabled=!p.shuffleModeEnabled
            "repeat"->if(p.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))p.repeatMode=when(p.repeatMode){Player.REPEAT_MODE_OFF->Player.REPEAT_MODE_ALL;Player.REPEAT_MODE_ALL->Player.REPEAT_MODE_ONE;else->Player.REPEAT_MODE_OFF}
        }
        refreshNow()
    }
    private fun start(id:Int,hash:String){try{prefs.edit().putInt("apiId",id).putString("apiHash",hash).apply();Telegram.start(this,id,hash);auth()}catch(e:Throwable){reportStatus(e.message);credentials()}}
    private fun credentials(){screen="auth";body.removeAllViews();body.addView(text("Telegram API credentials (my.telegram.org). Stored privately on this device."));val id=EditText(this).apply{hint="API ID";inputType=2};val hash=EditText(this).apply{hint="API hash"};body.addView(id);body.addView(hash);body.addView(button("Connect"){val n=id.text.toString().toIntOrNull();if(n!=null)start(n,hash.text.toString().trim())})}
    private fun prompt(label:String,secret:Boolean=false,action:(String)->Unit){val e=EditText(this).apply{if(secret)inputType=129};AlertDialog.Builder(this).setTitle(label).setView(e).setPositiveButton("Continue"){_,_->action(e.text.toString().trim())}.setNegativeButton("Cancel",null).show()}
    private fun resetLibraryUi(){pickerGeneration++;loadGeneration++;ui.picker=null;ui.tracks=emptyList();ui.sources=emptyList();ui.personal=PersonalView();ui.loaded=false;ui.queue=emptyList();ui.now=NowUi();queueVisible=false;lyricsVisible=false;Lyrics.show(null);tracksByKey=emptyMap();catalog=RecordingCatalog(emptyList(),false);ui.aliases=emptyMap();ui.recordingIds=emptyMap();ui.variantCounts=emptyMap()}
    private fun auth(){val s=Telegram.auth
        if(s is TdApi.AuthorizationStateReady){if(Telegram.accountId==0L){reportStatus("Connecting account…");return};if(readyAccount!=Telegram.accountId){resetLibraryUi();readyAccount=Telegram.accountId;library();sync();PersonalSync.request(true)};return}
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
            id=R.id.replay_library_compose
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
                val selected=sources.mapTo(hashSetOf()){it.key}
                val result=Library.tracks(account)
                val available=result.mapTo(hashSetOf()){it.key}
                val grouped=RecordingCatalog(result,RecordingCatalog.saver())
                PersonalStore.ensure(account)
                if(queryAt!=0L)Diagnostics.search(Diagnostics.now()-queryAt,result.size)
                runOnUiThread{
                    if(!isDestroyed&&generation==loadGeneration&&screen=="library"&&account==readyAccount){
                        val selectionChanged=ui.sources.map{it.key}.toSet()!=selected
                        catalog=grouped;ui.sources=sources;ui.tracks=grouped.tracks;ui.personal=grouped.project(PersonalStore.current(account));tracksByKey=result.associateBy{it.key};ui.aliases=result.associate{it.key to grouped.representative(it.key)};ui.recordingIds=grouped.tracks.associate{it.key to grouped.canonical(it.key)};ui.variantCounts=grouped.variantCounts;ui.quality=if(grouped.saver)"Data saver" else "High quality";ui.loaded=true;ui.artRevision++;Diagnostics.recordings(grouped.summary())
                        ui.theme=prefs.getString("uiTheme","system")?:"system";ui.dynamic=prefs.getBoolean("uiDynamic",false);ui.songSort=Library.prefs().getInt("songSort",0);ui.albumsByTitle=Library.prefs().getBoolean("albumsByTitle",false)
                        val dbg=getSharedPreferences("diagnostics",Context.MODE_PRIVATE).getBoolean("enabled",false)
                        if(dbg!=Diagnostics.enabled)Diagnostics.toggle(this,dbg)
                        if(selectionChanged){
                            controller?.let{p->if(p.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)&&p.isCommandAvailable(Player.COMMAND_GET_TIMELINE)){
                                for(i in p.mediaItemCount-1 downTo 0){val parts=p.getMediaItemAt(i).mediaId.split('/');if(parts.getOrNull(0)?.toLongOrNull()==account&&p.getMediaItemAt(i).mediaId !in available)p.removeMediaItem(i)}
                            }}
                            if(sources.isNotEmpty())sync()
                        }
                        refreshNow();if(queueVisible)refreshQueue()
                        if(!Indexer.busy)reportStatus(if(Indexer.lastStatus.startsWith("Index paused"))Indexer.lastStatus else "${grouped.tracks.size} tracks")
                    }
                }
            }catch(e:Exception){runOnUiThread{if(!isDestroyed&&generation==loadGeneration)reportStatus("Library: ${e.message}")}}
        }
    }
    private fun playRows(snapshot:List<Track>,index:Int,shuffle:Boolean){
        val p=controller?:run{reportStatus("Connecting playback service…");return}
        if(index !in snapshot.indices||!p.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS))return
        if(catalog.saver!=RecordingCatalog.saver()){reportStatus("Updating playback quality… select again shortly");loadRows();return}
        val selected=ui.sources.mapTo(hashSetOf()){it.key}
        if(snapshot.any{t->t.account!=readyAccount||SourceKey(t.chat) !in selected&&SourceKey(t.chat,t.topic) !in selected})return
        // Resolve against the visible quality and deduplicate if two previously
        // ungrouped rows merged during a metadata refresh.
        val chosenKey=catalog.representative(snapshot[index].key)
        val resolved=snapshot.mapNotNull{tracksByKey[catalog.representative(it.key)]}.distinctBy{it.key}
        val smart=shuffle&&AudioOptions.smart()
        val rows=if(smart){
            val byKey=resolved.associateBy{it.key}
            SmartShuffle.order(resolved.map{SmartShuffle.Entry(it.key,it.artist,ui.personal.stats[it.key]?.lastPlayed?:0L)},chosenKey,java.util.Random(),System.currentTimeMillis()).mapNotNull{byKey[it]}
        }else resolved
        val chosenIndex=rows.indexOfFirst{it.key==chosenKey}
        if(chosenIndex<0)return
        // Preserve the existing bounded Binder calls and prepare immediately.
        val start=(chosenIndex-50).coerceAtLeast(0);val end=(chosenIndex+50).coerceAtMost(rows.size)
        if(p.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))p.shuffleModeEnabled=shuffle&&!smart
        val chosen=rows[chosenIndex]
        val pos=if(ui.personal.podcast(chosen))ui.personal.positions[chosen.key]?.takeIf{it>=5000L&&(chosen.duration<=0||it<chosen.duration*1000L-5000L)}?:0L else 0L
        p.setMediaItems(rows.subList(start,end).map{it.item()},chosenIndex-start,pos);p.prepare();p.play()
        for(chunk in rows.take(start).chunked(100).asReversed())p.addMediaItems(0,chunk.map{it.item()})
        for(chunk in rows.drop(end).chunked(100))p.addMediaItems(chunk.map{it.item()})
        refreshNow()
    }
    private fun openPicker(){
        if(!ui.loaded||readyAccount==0L||ui.picker!=null)return
        val selected=ui.sources.associate{it.key to it.name}
        ui.picker=SourcePickerUi(selected,selected.map{ChatChoice(it.key,it.value,it.key.topic==WHOLE_CHAT)},loading=false,mainLimit=0)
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
                val choices=chats.filter{it.type is TdApi.ChatTypeSupergroup||it.type is TdApi.ChatTypeBasicGroup}.map{ChatChoice(SourceKey(it.id),it.title,(it.type as? TdApi.ChatTypeSupergroup)?.isChannel==false)}
                runOnUiThread{
                    if(!isDestroyed&&account==readyAccount&&generation==pickerGeneration)ui.picker?.let{current->
                        ui.picker=current.copy(choices=(choices+current.choices).distinctBy{it.id},loading=false,
                            mainLimit=if(query==null&&!archived)limit else current.mainLimit,
                            archiveLimit=if(query==null&&archived)limit else current.archiveLimit)
                    }
                }
            }catch(e:Exception){runOnUiThread{if(!isDestroyed&&account==readyAccount&&generation==pickerGeneration)ui.picker=ui.picker?.copy(loading=false,error=e.message?:"Unable to load chats")}}
        }
    }
    private fun fetchTopics(choice:ChatChoice){
        val old=ui.picker?:return
        if(old.loading||old.saving||choice.id.topic!=WHOLE_CHAT)return
        val generation=++pickerGeneration;val account=readyAccount
        ui.picker=old.copy(loading=true,error="",topicChat=choice)
        sourceWorker.execute{
            try{
                val topics=Telegram.topics(choice.id.chat).map{ChatChoice(SourceKey(choice.id.chat,it.id),"${choice.name} / ${it.name}")}
                runOnUiThread{
                    if(!isDestroyed&&account==readyAccount&&generation==pickerGeneration)ui.picker?.let{current->
                        ui.picker=current.copy(choices=(current.choices.filter{it.id.chat!=choice.id.chat||it.id.topic==WHOLE_CHAT}+topics).distinctBy{it.id},loading=false,error=if(topics.isEmpty())"No forum topics found." else "")
                    }
                }
            }catch(e:Exception){runOnUiThread{if(!isDestroyed&&account==readyAccount&&generation==pickerGeneration)ui.picker=ui.picker?.copy(loading=false,error=e.message?:"Unable to load topics")}}
        }
    }
    private fun savePicker(){
        val current=ui.picker?:return
        if(current.loading||current.saving)return
        val a=readyAccount;val generation=++pickerGeneration;val selected=current.selected.toMap()
        if(a==0L)return
        ui.picker=current.copy(saving=true,error="")
        PersonalStore.worker.execute{
            try{
                if(a!=Telegram.accountId)throw IllegalStateException("Telegram account changed")
                Library.select(a,selected);PersonalSync.sourceRecord(a,selected)
                val available=Library.tracks(a).mapTo(hashSetOf()){it.key}
                runOnUiThread{
                    if(!isDestroyed&&generation==pickerGeneration&&a==readyAccount){
                        // Drop queued items from a source explicitly removed from Replay.
                        controller?.let{p->if(p.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)&&p.isCommandAvailable(Player.COMMAND_GET_TIMELINE)){
                            for(i in p.mediaItemCount-1 downTo 0){
                                val parts=p.getMediaItemAt(i).mediaId.split('/')
                                if(parts.getOrNull(0)?.toLongOrNull()==a&&p.getMediaItemAt(i).mediaId !in available)p.removeMediaItem(i)
                            }
                        }}
                        ui.picker=null
                        ui.sources=selected.map{(id,name)->ui.sources.firstOrNull{it.key==id}?.copy(name=name)?:Source(id.chat,name,0,0,0,id.topic)}.sortedBy{it.name.lowercase()};ui.tracks=ui.tracks.filter{it.key in available}
                        tracksByKey=tracksByKey.filterKeys{it in available}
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
        override fun openTopics(choice:ChatChoice)=fetchTopics(choice)
        override fun closeTopics(){ui.picker?.let{if(!it.saving){pickerGeneration++;ui.picker=it.copy(topicChat=null,loading=false,error="")}}}
        override fun toggleSource(choice:ChatChoice){ui.picker?.let{p->if(!p.saving){
            val selected=p.selected.toMutableMap()
            if(choice.id in selected)selected.remove(choice.id)
            else{
                // Selecting a topic switches that group to topic-only mode, and vice versa.
                if(choice.id.topic==WHOLE_CHAT)selected.keys.removeAll{it.chat==choice.id.chat}
                else selected.remove(SourceKey(choice.id.chat))
                selected[choice.id]=choice.name
            }
            ui.picker=p.copy(selected=selected)
        }}}
        override fun saveSources()=savePicker()
        override fun closeSources(){if(ui.picker?.saving!=true){pickerGeneration++;ui.picker=null}}
        override fun sync(){AlertDialog.Builder(this@MainActivity).setTitle("Library synchronization").setItems(arrayOf("Sync now","Verify full history (keep cached files)","Metadata progress","Metadata network: "+(if(MetadataIndexer.mobileAllowed())"Wi-Fi + mobile data" else "Wi-Fi only"),"Enricher catalog")){_,i->when(i){0,1->{this@MainActivity.sync(i==1);MetadataIndexer.resume(true)};2->metadataProgress();3->metadataNetwork();4->catalogSettings()}}.show()}
        override fun widgets()=WidgetProviders.configurePlaced(this@MainActivity)
        override fun settings()=this@MainActivity.settings()
        override fun audio()=advancedMenus.audio()
        override fun advanced()=advancedMenus.playback()
        override fun quality()=qualityMenu()
        override fun diagnostics()=Diagnostics.menu(this@MainActivity){controller}
        override fun updates()=updater.menu()
        override fun personalSync()=personalSyncMenu()
        override fun lyricsSettings()=lyricsMenu()
        override fun showLyrics(key:String?){lyricsVisible=key!=null;Lyrics.show(if(foreground)key else null);handler.removeCallbacks(progressTick);if(foreground)handler.post(progressTick)}
        override fun fetchLyrics(key:String)=Lyrics.fetch(key)
        override fun adjustLyrics(key:String,delta:Long,reset:Boolean)=Lyrics.setOffset(key,delta,reset)
        override fun trackOptions(track:Track,playlist:String?)=trackMenu(track,playlist)
        override fun playlistOptions(id:String?)=playlistMenu(id)
        override fun groupAlbumsByTitle(enabled:Boolean){ui.albumsByTitle=enabled;Library.prefs().edit().putBoolean("albumsByTitle",enabled).apply()}
        override fun sortSongs(sort:Int){ui.songSort=sort;Library.prefs().edit().putInt("songSort",sort).apply()}
        override fun theme(mode:String,dynamic:Boolean){ui.theme=mode;ui.dynamic=dynamic;prefs.edit().putString("uiTheme",mode).putBoolean("uiDynamic",dynamic).apply()}
    }
    private fun lyricsMenu(){
        val modes=arrayOf("Embedded only","Manual online search","Automatic on Wi-Fi","Automatic on any network")
        AlertDialog.Builder(this).setTitle("Lyrics")
            .setMessage("Embedded lyrics always win. Online lookup sends title, artist, album and duration to external lyrics services; no Telegram identifiers or audio are sent. Automatic search follows the configured audio prefetch window.")
            .setPositiveButton("Download mode"){_,_->AlertDialog.Builder(this).setTitle("Lyrics download mode").setSingleChoiceItems(modes,Lyrics.mode()){dialog,i->Library.prefs().edit().putInt("lyricsMode",i).apply();Lyrics.settingsChanged();dialog.dismiss()}.setNegativeButton("Cancel",null).show()}
            .setNeutralButton(if(Lyrics.third())"Disable Lyrically" else "Enable Lyrically"){_,_->
                if(Lyrics.third()){Library.prefs().edit().putBoolean("lyricsLyrically",false).apply();Lyrics.settingsChanged()}
                else AlertDialog.Builder(this).setTitle("Lyrically (optional)").setMessage("Allows public iTunes catalogue matching and the third-party Lyrically service. Availability and rights may vary. No Apple account or login is used.").setNegativeButton("Cancel",null).setPositiveButton("Enable"){_,_->Library.prefs().edit().putBoolean("lyricsLyrically",true).apply();Lyrics.settingsChanged()}.show()
            }
            .setNegativeButton("Clear online cache"){_,_->AlertDialog.Builder(this).setTitle("Clear downloaded lyrics?").setMessage("Embedded lyrics and timing offsets are retained. If the personal lyrics cache is enabled, previously uploaded lyrics can be restored.").setNegativeButton("Cancel",null).setPositiveButton("Clear"){_,_->Lyrics.clearRemote()}.show()}
            .show()
    }
    private fun catalogSettings(){
        val account=Telegram.accountId;if(account==0L)return
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),dp(8))}
        val enabled=Switch(this).apply{text="Import Enricher catalogs during library sync";isChecked=CatalogImporter.enabled(account)}
        box.addView(enabled)
        box.addView(text("Catalogs are optional metadata from selected Telegram sources. Only your own user ID is trusted by default. A post attributed to a channel may have been sent by any of its administrators. Explicitly trust only senders you control or know. Imports wait for idle playback and follow the metadata network setting.",14f))
        val sources=Library.sources(account).distinctBy{it.chat}.filter{it.chat< -1000000000000L}
        val trusted=CatalogImporter.trusted(account)
        val checks=sources.map{s->
            CheckBox(this).apply{text="Trust channel sender: ${s.name} (${s.chat})";isChecked=s.chat.toString() in trusted;box.addView(this)} to s.chat.toString()
        }
        val other=EditText(this).apply{
            hint="Other trusted sender IDs (comma-separated)"
            setText(trusted.filter{v->sources.none{it.chat.toString()==v}}.joinToString(","))
            inputType=android.text.InputType.TYPE_CLASS_TEXT
        }
        box.addView(other)
        box.addView(text(CatalogImporter.debug(),14f))
        val dialog=AlertDialog.Builder(this).setTitle("Enricher catalog").setView(ScrollView(this).apply{addView(box)})
            .setPositiveButton("Save and sync",null).setNegativeButton("Cancel",null)
            .setNeutralButton("Verify catalogs",null).create()
        fun save(verify:Boolean){
            val ids=other.text.toString().split(',',' ','\n',';').filter{it.isNotBlank()}
            if(ids.any{it.toLongOrNull()?.let{v->v<=0L&&v>=-1000000000000L}!=false}||ids.size>64){other.error="Use Telegram numeric user IDs or TDLib channel IDs";return}
            val selected=(ids.map{it.toLong().toString()}+checks.filter{it.first.isChecked}.map{it.second}).toSet()
            if(account!=Telegram.accountId){dialog.dismiss();return}
            if(verify&&!enabled.isChecked){enabled.error="Enable catalog imports first";return}
            CatalogImporter.configure(account,enabled.isChecked,selected)
            if(verify)CatalogImporter.requestVerify(account)
            dialog.dismiss();sync()
            // Resume cold-test metadata after catalog sync has acquired the
            // indexer gate; do not retry already deferred native metadata.
            MetadataIndexer.resume()
        }
        dialog.setOnShowListener{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{save(false)}
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener{save(true)}
        }
        dialog.show()
    }
    private fun metadataNetwork(){
        AlertDialog.Builder(this).setTitle("Metadata indexing network")
            .setSingleChoiceItems(arrayOf("Wi-Fi only","Wi-Fi and mobile data"),if(MetadataIndexer.mobileAllowed())1 else 0){dialog,i->
                MetadataIndexer.setMobileAllowed(i==1);dialog.dismiss()
            }.setNegativeButton("Cancel",null).show()
    }
    private fun metadataProgress(){
        val dialog=AlertDialog.Builder(this).setTitle("Metadata index")
            .setMessage(MetadataIndexer.debug()+"\n\n"+MetadataIndexer.transferDebug())
            .setPositiveButton("OK",null).create()
        dialog.show()
        val refresh=object:Runnable{override fun run(){
            if(!dialog.isShowing||isDestroyed)return
            dialog.setMessage(MetadataIndexer.debug()+"\n\n"+MetadataIndexer.transferDebug())
            handler.postDelayed(this,1000)
        }}
        dialog.setOnDismissListener{handler.removeCallbacks(refresh)}
        handler.post(refresh)
    }
    private fun personalSyncMenu(){
        if(readyAccount==0L)return
        val account=readyAccount
        val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;val pad=(24*resources.displayMetrics.density).toInt();setPadding(pad,pad/2,pad,pad/2)}
        val explanation=TextView(this).apply{text="Sync configuration, EQ profile definitions, sources, playlists, favorites and listening history as compressed JSON in Telegram Saved Messages. Confirmed personal batches are consolidated automatically; unrelated messages and lyric documents are retained. EQ activation, selected output and effects remain local. Update all syncing devices to 0.5.5 or later. Not end-to-end encrypted. No credentials or audio files."}
        val sync=Switch(this).apply{text="Account synchronization";isChecked=PersonalSync.enabled()}
        val lyrics=Switch(this).apply{text="Personal lyrics cache";isChecked=LyricsCloud.configured();isEnabled=sync.isChecked}
        val hint=TextView(this).apply{text="Optional: group downloaded lyrics into compressed batches (up to 256 songs) and retrieve them on demand. Sync now also flushes smaller pending batches. Enable on each device. Clearing the local cache does not delete these documents."}
        val live=TextView(this)
        layout.addView(explanation);layout.addView(sync);layout.addView(lyrics);layout.addView(hint);layout.addView(live)
        sync.setOnCheckedChangeListener{_,on->PersonalSync.enable(on);lyrics.isEnabled=on}
        lyrics.setOnCheckedChangeListener{_,on->LyricsCloud.enable(on)}
        val dialog=AlertDialog.Builder(this).setTitle("Account sync").setView(ScrollView(this).apply{addView(layout)})
            .setPositiveButton("Sync now",null).setNegativeButton("Close",null).create()
        dialog.show()
        val refresh=object:Runnable{override fun run(){
            if(!dialog.isShowing||readyAccount!=account)return
            live.text="\nPersonal data: ${PersonalSync.detail()}\n\nLyrics cache: ${LyricsCloud.debug()}"
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=PersonalSync.enabled()
            handler.postDelayed(this,500)
        }}
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{LyricsCloud.flush();PersonalSync.request(true,true)}
        dialog.setOnDismissListener{handler.removeCallbacks(refresh)}
        handler.post(refresh)
    }
    private fun createPlaylist(track:Track?=null){
        val a=readyAccount;if(a==0L)return
        val grouping=catalog
        prompt("Playlist name"){name->if(name.isNotBlank()&&a==readyAccount)PersonalStore.change(a){
            PersonalStore.playlist(a,java.util.UUID.randomUUID().toString(),name,track?.let{listOf(grouping.canonical(it.key))}?:emptyList())
        }}
    }
    private fun playlistMenu(id:String?){
        if(id==null){createPlaylist();return}
        val a=readyAccount;val list=ui.personal.playlists.firstOrNull{it.id==id}?:return
        AlertDialog.Builder(this).setTitle(list.name).setItems(arrayOf("Rename","Delete playlist")){_,i->
            if(i==0)prompt("New playlist name"){name->if(name.isNotBlank())PersonalStore.change(a){
                val latest=PersonalStore.reload(a).playlists.firstOrNull{it.id==id}?:return@change
                PersonalStore.playlist(a,id,name,latest.keys)
            }}
            else AlertDialog.Builder(this).setTitle("Delete playlist?").setMessage("Audio files and listening history will not be deleted.").setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->PersonalStore.change(a){PersonalStore.playlist(a,id,list.name,emptyList(),true)}}.show()
        }.setNegativeButton("Close",null).show()
    }
    private fun addToPlaylist(track:Track){
        val a=readyAccount;val lists=ui.personal.playlists;val grouping=catalog
        AlertDialog.Builder(this).setTitle("Add to playlist").setItems((listOf("New playlist…")+lists.map{it.name}).toTypedArray()){_,i->
            if(i==0)createPlaylist(track)else{
                val id=lists[i-1].id
                PersonalStore.change(a){val latest=PersonalStore.reload(a).playlists.firstOrNull{it.id==id}?:return@change;PersonalStore.playlist(a,id,latest.name,grouping.canonicalKeys(latest.keys+track.key))}
            }
        }.setNegativeButton("Cancel",null).show()
    }
    private fun trackMenu(track:Track,playlist:String?){
        val a=readyAccount;if(track.account!=a)return
        val grouping=catalog;val selectedKey=grouping.representative(track.key);val aliases=grouping.aliases(track.key);val f=selectedKey in ui.personal.favorites;val podcast=ui.personal.podcast(tracksByKey[selectedKey]?:track)
        val choices=mutableListOf(if(f)"Remove from favorites" else "Add to favorites","Add to playlist…",if(podcast)"Treat as music" else "Treat as podcast")
        if(podcast)choices.add("Reset saved playback position")
        if(playlist!=null)choices.addAll(listOf("Remove from this playlist","Move up in playlist","Move down in playlist"))
        AlertDialog.Builder(this).setTitle(track.title).setItems(choices.toTypedArray()){_,i->
            when(choices[i]){
                "Add to favorites","Remove from favorites"->PersonalStore.change(a){if(f)aliases.forEach{PersonalStore.favorite(a,it,false)} else PersonalStore.favorite(a,grouping.canonical(track.key),true)}
                "Add to playlist…"->addToPlaylist(track)
                "Treat as music","Treat as podcast"->PersonalStore.change(a){aliases.forEach{PersonalStore.podcast(a,it,!podcast)}}
                "Reset saved playback position"->PersonalStore.change(a){aliases.forEach{PersonalStore.position(a,it,0)}}
                else->if(playlist!=null)PersonalStore.change(a){
                    val latest=PersonalStore.reload(a).playlists.firstOrNull{it.id==playlist}?:return@change
                    val keys=grouping.canonicalKeys(latest.keys).toMutableList();val index=keys.indexOf(grouping.canonical(track.key))
                    if(index>=0){
                        when(choices[i]){
                            "Remove from this playlist"->keys.removeAt(index)
                            "Move up in playlist"->if(index>0)java.util.Collections.swap(keys,index,index-1)
                            "Move down in playlist"->if(index<keys.lastIndex)java.util.Collections.swap(keys,index,index+1)
                        }
                        PersonalStore.playlist(a,playlist,latest.name,keys)
                    }
                }
            }
        }.setNegativeButton("Close",null).show()
    }
    private fun qualityMenu(){
        AlertDialog.Builder(this).setTitle("Playback quality")
            .setSingleChoiceItems(arrayOf("High quality","Data saver"),if(RecordingCatalog.saver())1 else 0){dialog,i->
                Library.prefs().edit().putInt("qualityMode",i).apply()
                ui.quality=RecordingCatalog.label()
                Diagnostics.event("Playback quality: "+ui.quality)
                loadRows();dialog.dismiss()
            }.setNegativeButton("Close",null)
            .setNeutralButton("Info"){_,_->AlertDialog.Builder(this).setMessage("High quality prefers lossless, then higher estimated bitrate. Data saver prefers a lighter MP3, otherwise the smallest alternative. A song with one file is unchanged. The current playback queue is kept; select a song again to use the new quality.").setPositiveButton("OK",null).show()}.show()
    }
    private fun settings(){val p=Library.prefs();val view=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))};val complete=CheckBox(this).apply{text="Wait for full download before playing";isChecked=p.getBoolean("complete",false)};view.addView(complete);val eventDriven=CheckBox(this).apply{text="Event-driven streaming (recommended)";isChecked=p.getBoolean("eventWait",true)};view.addView(eventDriven);view.addView(text("Off: legacy 100 ms polling. On: TDLib file updates, 500 ms fallback. Applies on next source open.",12f));val mins=EditText(this).apply{inputType=2;setText((p.getInt("prefetch",900)/60).toString())};val cache=EditText(this).apply{inputType=2;setText(p.getInt("cacheMiB",512).toString())};view.addView(text("Prefetch minutes (0–60)"));view.addView(mins);view.addView(text("Audio cache target (MiB, 64–8192)"));view.addView(cache);AlertDialog.Builder(this).setTitle("Playback & storage").setView(view).setNegativeButton("Cancel",null).setPositiveButton("Save"){_,_->p.edit().putBoolean("complete",complete.isChecked).putBoolean("eventWait",eventDriven.isChecked).putInt("prefetch",(mins.text.toString().toIntOrNull()?:15).coerceIn(0,60)*60).putInt("cacheMiB",(cache.text.toString().toIntOrNull()?:512).coerceIn(64,8192)).apply()}.show()}
    override fun onResume(){super.onResume();foreground=true;connectPlayback();handler.removeCallbacks(progressTick);handler.post(progressTick);Telegram.activityResumed();MetadataIndexer.foreground(true);CatalogImporter.foreground(true);if(lyricsVisible) Lyrics.show(ui.now.id.takeIf{it.isNotBlank()});if(readyAccount!=0L){loadRows();sync();PersonalSync.request()}}
    override fun onPause(){foreground=false;MetadataIndexer.foreground(false);CatalogImporter.foreground(false);handler.removeCallbacks(progressTick);handler.removeCallbacks(retrySync);Lyrics.show(null);Telegram.activityPaused();PersonalSync.request();super.onPause()}
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==718)updater.permissionResult()
        if(requestCode==719){
            val key=pendingEqImport;pendingEqImport=null
            val uri=data?.data
            if(resultCode!=android.app.Activity.RESULT_OK||key==null||uri==null)return
            worker.execute{
                val result=runCatching{
                    contentResolver.openInputStream(uri)?.use{stream->
                        val buffer=ByteArray(4096);val bytes=java.io.ByteArrayOutputStream()
                        while(true){val n=stream.read(buffer);if(n<0)break;if(n==0)continue;require(bytes.size()+n<=16384){"EQ file exceeds 16 KiB"};bytes.write(buffer,0,n)}
                        bytes.toString("UTF-8").removePrefix("\uFEFF")
                    }?:error("Cannot read selected file")
                }
                runOnUiThread{if(!isDestroyed)result.onSuccess{advancedMenus.imported(key,it)}.onFailure{reportStatus("EQ import: ${it.message}")}}
            }
        }
    }
    override fun onDestroy(){updater.close();Telegram.remove(listener);Telegram.removeGap(gapListener);Indexer.remove(indexListener);PersonalStore.remove(personalListener);val previousFuture=future;future=null;previousFuture?.let{MediaController.releaseFuture(it)};worker.shutdownNow();sourceWorker.shutdownNow();handler.removeCallbacksAndMessages(null);super.onDestroy()}
}
