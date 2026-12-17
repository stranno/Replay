package replay.app

import android.app.PendingIntent
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** TDLib owns the only audio copy. All deletions use its API, never unlink paths manually. */
object Downloads {
    private val lock=Any()
    private val clearing=AtomicBoolean(false)
    val isClearing: Boolean get()=clearing.get()
    fun beginClear():Boolean=clearing.compareAndSet(false,true)
    fun endClear(){clearing.set(false)}
    data class ClearReport(val cleared:Int,val alreadyCold:Int,val failed:Int) {
        fun summary()="$cleared cleared, $alreadyCold already empty, $failed not verified"
    }
    private val pins=mutableMapOf<Int,Int>()
    @Volatile private var protectedIds=emptySet<Int>()
    private val metadataWorker=Executors.newSingleThreadExecutor()
    private val tagged=mutableSetOf<String>()
    fun resolve(t:Track):TdApi.File {
        if(t.account!=Telegram.accountId || !Library.isSelected(t.account,t.chat))throw IOException("Source unavailable")
        val cached=runCatching { Telegram.call(TdApi.GetFile(t.fileId)) as TdApi.File }.getOrNull()
        if(cached!=null && t.unique.isNotEmpty() && cached.remote.uniqueId==t.unique)return cached
        val msg=Telegram.call(TdApi.GetMessage(t.chat,t.message)) as TdApi.Message
        return audioFile(msg) ?: throw IOException("Audio no longer available")
    }
    fun request(t:Track,priority:Int,pin:Boolean=false,position:Long=0L,completeMode:Boolean=false):TdApi.File = synchronized(lock) {
        if(isClearing)throw IOException("Audio cache cleanup in progress")
        val started=if(pin&&Diagnostics.enabled)Diagnostics.now() else 0L
        val f=resolve(t)
        if(started!=0L){Diagnostics.resolved(Diagnostics.now()-started);Diagnostics.cacheAtResolve(f)}
        // Do not let a lower-priority prefetch reposition an active playback download.
        if(!pin&&f.id in pins)return@synchronized f
        if(pin)pins[f.id]=(pins[f.id]?:0)+1
        try {
            Library.touch(t.account,f)
            if(f.local.isDownloadingCompleted) { tags(t,f); f }
            else {val requestAt=if(pin&&Diagnostics.enabled)Diagnostics.now() else 0L;val offset=if(pin)ReadPolicy.downloadOffset(position,f.local.downloadOffset,f.local.downloadedPrefixSize,completeMode) else 0L;val result=Telegram.call(TdApi.DownloadFile(f.id,priority,offset,0,false)) as TdApi.File;if(pin&&offset!=0L)Diagnostics.event("Range request at $offset");if(requestAt!=0L)Diagnostics.requested(Diagnostics.now()-requestAt);result}
        } catch(e:Exception) { if(pin)unpin(f.id);throw e }
    }
    fun unpin(id:Int) = synchronized(lock) { val n=(pins[id]?:0)-1; if(n<=0)pins.remove(id) else pins[id]=n; Unit }
    fun tags(t:Track,f:TdApi.File) {
        if(!f.local.isDownloadingCompleted || f.local.path.isNullOrBlank())return
        // Read basic embedded tags once per process; no duplicate audio copy.
        synchronized(tagged) {
            if(isClearing||!tagged.add(t.key+"/"+f.remote.uniqueId))return
            metadataWorker.execute {
                val r=MediaMetadataRetriever()
                try {
                    r.setDataSource(f.local.path)
                    r.embeddedPicture?.let { art -> runCatching { ArtCache.store(t,art) } }
                    Library.updateTags(t,r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),((r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0)/1000).toInt(),null)
                } catch(_:Exception){ synchronized(tagged){tagged.remove(t.key+"/"+f.remote.uniqueId)} }
                finally { runCatching{r.release()} }
            }
        }
    }
    fun protect(ids:Set<Int>) { synchronized(lock){protectedIds=ids} }
    fun trim(limit:Long) = synchronized(lock) {
        if(isClearing)return@synchronized
        val account=Telegram.accountId;if(account==0L)return@synchronized
        val files=Library.cached(account).mapNotNull{c ->
            val f=runCatching{Telegram.call(TdApi.GetFile(c.id)) as TdApi.File}.getOrNull()?:return@mapNotNull null
            if(c.unique.isBlank()||f.remote.uniqueId!=c.unique){Library.uncache(account,c.id);null}else f
        }
        var total=files.sumOf{it.local.downloadedSize};var count=files.size
        if(Diagnostics.enabled)files.forEach{Diagnostics.file(it)}
        for(f in files){if(total<=limit)break;if(f.id in pins||f.id in protectedIds)continue
            if(!f.local.canBeDeleted)continue
            val ok=runCatching { Telegram.call(TdApi.CancelDownloadFile(f.id,false)); Telegram.call(TdApi.DeleteFile(f.id)) }.isSuccess
            if(ok){total-=f.local.downloadedSize;count--;Library.uncache(account,f.id)}
        }
        Diagnostics.cache(total,count)
    }
    // Run only on the service worker after its pending prefetch task, with new requests gated.
    // Wait for Media3 and metadata readers to release local files before deleting through TDLib.
    fun clearTracked(account:Long):ClearReport {
        check(isClearing)
        fun checkAccount(){
            if(account==0L||account!=Telegram.accountId||!Telegram.isReady())throw IOException("Telegram account unavailable")
            if(Thread.currentThread().isInterrupted)throw IOException("Cache cleanup interrupted")
        }
        checkAccount()
        val deadline=System.nanoTime()+15_000_000_000L
        while(!synchronized(lock){pins.isEmpty()}){
            checkAccount()
            if(System.nanoTime()>=deadline)throw IOException("Audio readers are still active; try again")
            Thread.sleep(50)
        }
        // tags() schedules under the same lock and refuses new jobs during cleanup.
        val barrier=synchronized(tagged){metadataWorker.submit(Runnable {})}
        barrier.get(15,TimeUnit.SECONDS)
        protect(emptySet())
        val pending=mutableListOf<Pair<Library.Cached,Boolean>>()
        var cleared=0;var alreadyCold=0;var failed=0
        fun cold(f:TdApi.File)=!f.local.isDownloadingActive&&!f.local.isDownloadingCompleted&&f.local.downloadedSize==0L&&f.local.downloadedPrefixSize==0L
        fun verified(c:Library.Cached):TdApi.File {
            checkAccount()
            val f=Telegram.call(TdApi.GetFile(c.id)) as TdApi.File
            checkAccount()
            if(c.unique.isBlank()||f.remote.uniqueId!=c.unique)throw IOException("Audio file identity no longer matches")
            return f
        }
        fun tolerateFileError(action:()->Unit){
            try{action()}catch(e:Exception){
                // Stop promptly for an unavailable session or a stalled TDLib request.
                checkAccount()
                if(e is TdRequestTimeout||e is InterruptedException)throw e
                failed++
            }
        }
        // Cancel every eligible pending download first; no prefetch may start during this pass.
        for(c in Library.cached(account)){
            tolerateFileError {
                val f=verified(c)
                val wasCold=cold(f)
                Telegram.call(TdApi.CancelDownloadFile(f.id,false))
                pending.add(c to wasCold)
            }
        }
        // Delete only identified audio files, and remove their cache rows only after verification.
        for((c,wasCold) in pending){
            tolerateFileError {
                var f=verified(c)
                for(attempt in 0 until 3){
                    if(!f.local.isDownloadingActive)break
                    Thread.sleep(100)
                    f=verified(c)
                }
                if(f.local.isDownloadingActive)throw IOException("Audio download is still active")
                if(!cold(f)){
                    if(!f.local.canBeDeleted)throw IOException("Audio file cannot be deleted")
                    Telegram.call(TdApi.DeleteFile(f.id))
                    f=verified(c)
                    for(attempt in 0 until 3){
                        if(cold(f))break
                        Thread.sleep(100)
                        f=verified(c)
                    }
                }
                if(!cold(f))throw IOException("TDLib did not confirm an empty local file")
                checkAccount()
                Library.uncache(account,c.id)
                if(wasCold)alreadyCold++ else cleared++
            }
        }
        return ClearReport(cleared,alreadyCold,failed)
    }

}
@UnstableApi
class AudioSource : BaseDataSource(true) {
    private var uri:Uri?=null;private var id=-1;private var position=0L;private var remaining=0L
    private var handle:RandomAccessFile?=null;private var path:String?=null;private var started=false;private var track:Track?=null
    private var lastRequest=0L;private var state:TdApi.File?=null
    private var debugOpened=0L;private var debugFirst=false
    private var completeMode=false;private var taggedComplete=false
    private var wakeTicket:FileWakeups.Ticket?=null
    private var ahead:ByteArray?=null;private var aheadStart=0L;private var aheadSize=0;private var physicalPosition=-1L
    override fun getUri():Uri?=uri
    override fun open(spec:DataSpec):Long {
        transferInitializing(spec);uri=spec.uri
        try {
            if(uri?.scheme!="replay"||uri?.host!="track")throw IOException("Unsupported URI")
            val t=Library.track(uri!!.pathSegments.joinToString("/"))?:throw IOException("Track not in selected library")
            track=t;debugOpened=if(Diagnostics.enabled)Diagnostics.now() else 0L;debugFirst=false
            if(debugOpened!=0L)Diagnostics.sourceBegin(t)
            completeMode=Library.prefs().getBoolean("complete",false);taggedComplete=false;lastRequest=0L
            val f=Downloads.request(t,32,true,spec.position,completeMode);id=f.id;state=f;position=spec.position;lastRequest=System.nanoTime()
            if(Library.prefs().getBoolean("eventWait",true))wakeTicket=FileWakeups.subscribe(id)
            Diagnostics.waitMode(wakeTicket!=null)
            if(debugOpened!=0L)Diagnostics.opened(f,Diagnostics.now()-debugOpened,position)
            val size=if(f.size>0)f.size else t.size
            if(size<=0||position>size)throw IOException("Unknown or invalid file size")
            remaining=if(spec.length==C.LENGTH_UNSET.toLong())size-position else minOf(size-position,spec.length)
            if(completeMode)waitForBytes(true)
            transferStarted(spec);started=true;return remaining
        } catch(e:Exception){close();throw IOException("Cannot open audio: ${e.message}",e)}
    }
    private fun available(f:TdApi.File):Long {val l=f.local;return if(l.path.isNullOrBlank())0 else if(l.isDownloadingCompleted)remaining else if(position>=l.downloadOffset && position-l.downloadOffset<l.downloadedPrefixSize)l.downloadedPrefixSize-(position-l.downloadOffset) else 0}
    private fun waitForBytes(complete:Boolean=false):TdApi.File {
        val deadline=System.nanoTime()+90_000_000_000L
        var debugWait=0L
        while(true){
            if(Thread.currentThread().isInterrupted||Downloads.isClearing)throw IOException("Cancelled")
            val old=state;if(old!=null && (if(complete)old.local.isDownloadingCompleted else available(old)>0)){if(debugWait!=0L)Diagnostics.waited(Diagnostics.now()-debugWait);return old}
            if(debugWait==0L&&Diagnostics.enabled)debugWait=Diagnostics.now()
            val ticket=wakeTicket;val generation=ticket?.snapshot()?:0L
            Diagnostics.waitQuery()
            val f=Telegram.call(TdApi.GetFile(id)) as TdApi.File;state=f
            Diagnostics.file(f)
            if(if(complete)f.local.isDownloadingCompleted else available(f)>0){if(debugWait!=0L)Diagnostics.waited(Diagnostics.now()-debugWait);return f}
            if(System.nanoTime()>=deadline){if(Diagnostics.enabled)Diagnostics.event("Source data wait timeout");throw IOException("Waiting for Telegram audio timed out")}
            val now=System.nanoTime()
            val offset=ReadPolicy.downloadOffset(position,f.local.downloadOffset,f.local.downloadedPrefixSize,completeMode||complete)
            if((!f.local.isDownloadingActive||offset!=f.local.downloadOffset)&&now-lastRequest>2_000_000_000L){lastRequest=now;Diagnostics.event("TDLib range/retry at $offset");state=Telegram.call(TdApi.DownloadFile(id,32,offset,0,false)) as TdApi.File}
            val updated=state
            if(updated!=null&&(if(complete)updated.local.isDownloadingCompleted else available(updated)>0))continue
            try {
                if(ticket==null){Thread.sleep(100);Diagnostics.waitWake("poll")}
                else {val notified=ticket.awaitChange(generation,500);Diagnostics.waitWake(if(notified)"event" else "fallback")}
            }catch(e:InterruptedException){Thread.currentThread().interrupt();throw IOException("Cancelled",e)}
        }
    }
    private fun delivered(n:Int):Int {
        if(Diagnostics.enabled){if(!debugFirst&&debugOpened!=0L){Diagnostics.first(id,Diagnostics.now()-debugOpened);debugFirst=true};Diagnostics.read(n)}
        position+=n;remaining-=n;bytesTransferred(n);return n
    }
    private fun invalidateHandle(){runCatching{handle?.close()};handle=null;path=null;physicalPosition=-1L;aheadSize=0}
    override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
        if(Downloads.isClearing)throw IOException("Audio cache cleanup in progress")
        if(length==0)return 0;if(remaining<=0)return C.RESULT_END_OF_INPUT
        if(aheadSize>0&&position>=aheadStart&&position-aheadStart<aheadSize){
            val start=(position-aheadStart).toInt();val n=minOf(length,aheadSize-start,remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            System.arraycopy(ahead!!,start,buffer,offset,n);return delivered(n)
        }
        repeat(3){
            val f=waitForBytes();val l=f.local
            try {
                if(handle==null||path!=l.path){invalidateHandle();handle=RandomAccessFile(l.path,"r");path=l.path}
                val h=handle!!;if(physicalPosition!=position){h.seek(position);physicalPosition=position;Diagnostics.physicalSeek()}
                val safe=minOf(remaining,available(f))
                // Read ahead only within TDLib's confirmed contiguous prefix; never read sparse holes.
                val n=if(length<ReadPolicy.READ_AHEAD&&safe>length){
                    val data=ahead?:ByteArray(ReadPolicy.READ_AHEAD).also{ahead=it}
                    val actual=h.read(data,0,minOf(safe,ReadPolicy.READ_AHEAD.toLong()).toInt())
                    if(actual>0){physicalPosition+=actual;Diagnostics.physicalRead(actual);aheadStart=position;aheadSize=actual;val copy=minOf(length,actual);System.arraycopy(data,0,buffer,offset,copy);copy}else actual
                }else{
                    aheadSize=0;val actual=h.read(buffer,offset,minOf(length.toLong(),safe).toInt());if(actual>0){physicalPosition+=actual;Diagnostics.physicalRead(actual)};actual
                }
                if(n>0){if(l.isDownloadingCompleted&&!taggedComplete){taggedComplete=true;track?.let{Downloads.tags(it,f)}};return delivered(n)}
            }catch(_:IOException){}
            invalidateHandle();state=null
        }
        throw IOException("TDLib audio path changed while reading")
    }
    override fun close(){invalidateHandle();ahead=null;state=null;track=null;uri=null;if(id!=-1){wakeTicket?.let{FileWakeups.release(id,it)};Downloads.unpin(id)};wakeTicket=null;id=-1;if(started){started=false;transferEnded()}}

}
@UnstableApi
class PlaybackService:MediaLibraryService(){
    companion object {
        // Activity and MediaLibraryService share the main thread and application process.
        private var active:PlaybackService?=null
        fun clearAudioCache(done:(Result<Downloads.ClearReport>)->Unit):Boolean =
            active?.startCacheClear(done)?:false
    }
    private lateinit var player:ExoPlayer;private lateinit var session:MediaLibrarySession
    private val handler=Handler(Looper.getMainLooper());private val worker=Executors.newSingleThreadExecutor()
    private var lastPlan="";private var lastPlanAt=0L;private var planning=false;@Volatile private var epoch=0L
    private val tick=object:Runnable{override fun run(){plan();handler.postDelayed(this,5000)}}
    override fun onCreate(){super.onCreate()
        player=ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(DataSource.Factory{AudioSource()})).build()
        Diagnostics.attach(player)
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),true)
        player.setHandleAudioBecomingNoisy(true);player.setWakeMode(C.WAKE_MODE_LOCAL)
        val intent=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session=MediaLibrarySession.Builder(this,player,object:MediaLibrarySession.Callback{
            private fun folder(id:String,title:String)=MediaItem.Builder().setMediaId(id).setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false).build()).build()
            override fun onGetLibraryRoot(session:MediaLibrarySession,browser:MediaSession.ControllerInfo,params:LibraryParams?):ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(LibraryResult.ofItem(folder("root","Replay"),params))
            override fun onGetChildren(session:MediaLibrarySession,browser:MediaSession.ControllerInfo,parentId:String,page:Int,pageSize:Int,params:LibraryParams?):ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                val account=Telegram.accountId;val size=pageSize.coerceIn(1,500);val start=(page.toLong().coerceAtLeast(0)*pageSize.toLong().coerceAtLeast(1)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val children=when {
                    account==0L -> emptyList()
                    parentId=="root" -> (listOf(folder("all","All songs"))+Library.playlists(account).map{folder("topic/${it.chat}/${it.topic}",it.name)}).drop(start).take(size)
                    parentId=="all" -> Library.browse(account,null,start,size).map{it.item()}
                    parentId.startsWith("topic/") -> {val parts=parentId.split('/');val chat=parts.getOrNull(1)?.toLongOrNull();val topic=parts.getOrNull(2)?.toLongOrNull();if(chat!=null&&topic!=null)Library.browse(account,chat to topic,start,size).map{it.item()}else emptyList()}
                    else -> emptyList()
                }
                return Futures.immediateFuture(LibraryResult.ofItemList(children,params))
            }
            override fun onGetItem(session:MediaLibrarySession,browser:MediaSession.ControllerInfo,mediaId:String):ListenableFuture<LibraryResult<MediaItem>> {
                val item=Library.track(mediaId)?.item() ?: return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                return Futures.immediateFuture(LibraryResult.ofItem(item,null))
            }
            override fun onAddMediaItems(session:MediaSession,controller:MediaSession.ControllerInfo,mediaItems:List<MediaItem>):ListenableFuture<List<MediaItem>> {
                if(Downloads.isClearing)return Futures.immediateFailedFuture(IllegalStateException("Audio cache cleanup in progress"))
                val result=mediaItems.mapNotNull { Library.track(it.mediaId)?.item() }
                return if(result.size==mediaItems.size)Futures.immediateFuture(result) else Futures.immediateFailedFuture(IllegalArgumentException("Unknown Replay media item"))
            }
        }).setSessionActivity(intent).build()
        player.addListener(object:Player.Listener{
            override fun onEvents(player:Player,events:Player.Events){
                if(Downloads.isClearing){
                    if(events.contains(Player.EVENT_TIMELINE_CHANGED)&&player.mediaItemCount>0){player.stop();player.clearMediaItems()}
                    return
                }
                if(events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)||events.contains(Player.EVENT_TIMELINE_CHANGED)||events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)||events.contains(Player.EVENT_REPEAT_MODE_CHANGED)){lastPlan="";plan()}
            }
        })
        active=this
        handler.post(tick)
    }
    private fun startCacheClear(done:(Result<Downloads.ClearReport>)->Unit):Boolean {
        val account=Telegram.accountId
        if(account==0L||!Telegram.isReady()||!Downloads.beginClear())return false
        // Stop playback and discard the active queue so no background request repopulates it.
        // The library, playlist definitions, repeat/shuffle and prefetch preferences are untouched.
        epoch++;lastPlan=""
        try{
            player.pause()
            player.stop()
            player.clearMediaItems()
            worker.execute{
                val result=runCatching{
                    val report=Downloads.clearTracked(account)
                    Diagnostics.reset()
                    if(report.failed==0)Diagnostics.cache(0L,0)
                    Diagnostics.event("Audio cache cleanup: "+report.summary())
                    report
                }
                Downloads.endClear()
                Handler(Looper.getMainLooper()).post{done(result)}
            }
        }catch(e:Exception){
            Downloads.endClear()
            Handler(Looper.getMainLooper()).post{done(Result.failure(e))}
        }
        return true
    }
    override fun onGetSession(controllerInfo:MediaSession.ControllerInfo):MediaLibrarySession? = if(controllerInfo.packageName==packageName||controllerInfo.isTrusted)session else null
    private fun plan(){
        if(Downloads.isClearing||player.mediaItemCount==0||!Telegram.isReady()||planning)return
        val current=player.currentMediaItem ?: return
        val maxSeconds=Library.prefs().getInt("prefetch",900)
        val limit=Library.prefs().getInt("cacheMiB",512)*1048576L
        val list=mutableListOf(current.mediaId);var i=player.currentMediaItemIndex;var seconds=0
        val timeline=player.currentTimeline;val visited=mutableSetOf(i)
        while(seconds<maxSeconds && list.size<40){
            i=timeline.getNextWindowIndex(i,if(player.repeatMode==Player.REPEAT_MODE_ONE)Player.REPEAT_MODE_OFF else player.repeatMode,player.shuffleModeEnabled)
            if(i==C.INDEX_UNSET||!visited.add(i)||i>=player.mediaItemCount)break
            val key=player.getMediaItemAt(i).mediaId;list.add(key);seconds+=(Library.track(key)?.duration?.takeIf{it>0}?:240)
        }
        val key=list.joinToString("|")+"/$limit"; if(key==lastPlan&&android.os.SystemClock.elapsedRealtime()-lastPlanAt<20000)return;lastPlan=key;lastPlanAt=android.os.SystemClock.elapsedRealtime();planning=true;val generation=++epoch
        worker.execute{try{
            val ids=mutableSetOf<Int>();var bytes=0L
            for((index,k) in list.withIndex()){
                if(generation!=epoch)return@execute
                val t=Library.track(k)?:continue
                if(index>0&&bytes+t.size>limit)break
                // Current download belongs to AudioSource; do not lower its priority.
                val f=if(index==0)Downloads.resolve(t) else Downloads.request(t,(24-index).coerceAtLeast(1))
                ids.add(f.id);bytes+=maxOf(f.size,t.size)
            }
            if(generation==epoch){Downloads.protect(ids);Diagnostics.plan(ids,ids.firstOrNull()?:-1);Downloads.trim(limit)}
        }catch(_:Exception){handler.post{if(generation==epoch)lastPlan=""}}finally{handler.post{planning=false}}}
    }
    override fun onDestroy(){
        if(active===this)active=null
        handler.removeCallbacksAndMessages(null);epoch++
        // A confirmed cleanup can finish even if Android destroys the playback service.
        if(Downloads.isClearing)worker.shutdown() else worker.shutdownNow()
        session.release();player.release();Downloads.protect(emptySet());super.onDestroy()
    }
}
