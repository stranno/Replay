package replay.app

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionError
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import android.os.Bundle
import com.google.common.collect.ImmutableList
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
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

internal val audioFileWakeups=FileWakeups<TdApi.File>()

/** TDLib owns the only audio copy. All deletions use its API, never unlink paths manually. */
object Downloads {
    private val lock=Any()
    private val clearing=AtomicBoolean(false)
    val isClearing: Boolean get()=clearing.get()
    fun beginClear():Boolean=clearing.compareAndSet(false,true)
    fun endClear(){clearing.set(false)}
    data class ClearReport(val cleared:Int,val alreadyCold:Int,val failed:Int,val freed:Long,val unknown:Int,val reasons:Map<String,Int>) {
        fun summary()="$cleared cleared, $alreadyCold already empty, $failed not verified; ${String.format(java.util.Locale.US,"%.2f",freed/1048576.0)} MiB released"+if(unknown>0)"; $unknown untracked IDs unavailable" else ""
    }
    private val pins=mutableMapOf<Int,Int>()
    private data class Transfer(val account:Long,val key:String,val id:Int,val requestedAt:Long)
    @Volatile private var prefetch:Transfer?=null
    @Volatile private var urgentCancelId:Int?=null
    private val demand=mutableMapOf<Int,Transfer>()
    @Volatile private var allowPrefetch=false
    fun setPrefetchAllowed(allowed:Boolean){allowPrefetch=allowed}
    @Volatile private var protectedIds=emptySet<Int>()
    class MetadataTicket(val account:Long,val id:Int,val unique:String,initial:TdApi.File){
        val events=MetadataEvents(initial)
        @Volatile var requestedLimit=0L
        // The TDLib result callback and UpdateFile may arrive on different threads.
        // Ignore an older snapshot that would regress a verified prefix.
        @Synchronized fun offer(f:TdApi.File){
            if(f.id!=id||f.remote.uniqueId!=unique)return
            val old=events.snapshot().value
            fun prefix(x:TdApi.File)=if(x.local.downloadOffset==0L)x.local.downloadedPrefixSize else 0L
            if(old.local.isDownloadingCompleted&&!f.local.isDownloadingCompleted)return
            if(!f.local.isDownloadingCompleted&&prefix(f)<prefix(old))return
            if(prefix(f)==prefix(old)&&f.local.downloadedSize==old.local.downloadedSize&&f.local.path==old.local.path&&f.local.isDownloadingCompleted==old.local.isDownloadingCompleted&&f.local.isDownloadingActive==old.local.isDownloadingActive)return
            events.publish(f)
        }
    }
    private val metadata=java.util.concurrent.ConcurrentHashMap<Int,MetadataTicket>()
    @Volatile private var idlePlayback=false
    fun metadataIdle()=idlePlayback&&prefetch==null
    fun setMetadataIdle(idle:Boolean){
        if(idlePlayback!=idle){idlePlayback=idle;MetadataIndexer.gateChanged()}
    }
    fun ownsMetadata(t:MetadataTicket)=metadata[t.id]===t
    fun hasMetadata()=metadata.isNotEmpty()
    fun metadataTransferUpdate(f:TdApi.File){metadata[f.id]?.offer(f)}
    private fun sendMetadataRange(ticket:MetadataTicket,limit:Long){
        ticket.requestedLimit=limit
        MetadataIndexer.rangeRequested()
        Telegram.send(TdApi.DownloadFile(ticket.id,2,0,limit,false)){r->
            if(ownsMetadata(ticket)){
                when(r){
                    is TdApi.File->ticket.offer(r)
                    is TdApi.Error->{if(ticket.events.fail("TDLib ${r.code}"))Diagnostics.event("Metadata range failed: TDLib ${r.code}");Unit}
                    else->Unit
                }
            }
        }
    }
    fun beginMetadata(t:Track,f:TdApi.File,limit:Long,maxSlots:Int,safe:()->Boolean):MetadataTicket?=synchronized(lock){
        if(!safe()||isClearing||!idlePlayback||metadata.size>=maxSlots.coerceIn(1,MetadataPolicy.SLOTS)||metadata.containsKey(f.id)||prefetch!=null||f.id in pins||f.local.isDownloadingActive||f.remote.uniqueId!=t.unique)return@synchronized null
        val ticket=MetadataTicket(t.account,f.id,t.unique,f)
        Library.touch(t.account,f)
        metadata[f.id]=ticket
        try{
            sendMetadataRange(ticket,limit)
            ticket
        }catch(e:Exception){metadata.remove(f.id);ticket.events.cancel();throw e}
    }
    fun extendMetadata(ticket:MetadataTicket,t:Track,f:TdApi.File,limit:Long,safe:()->Boolean):Boolean=synchronized(lock){
        if(!safe()||isClearing||!ownsMetadata(ticket)||ticket.account!=t.account||ticket.id!=f.id||f.id in pins||f.remote.uniqueId!=t.unique)return@synchronized false
        sendMetadataRange(ticket,limit)
        true
    }
    private fun revokeMetadataTicketLocked(t:MetadataTicket){
        if(!ownsMetadata(t))return
        metadata.remove(t.id)
        t.events.cancel()
        val latest=t.events.snapshot().value
        val rangeFinished=!latest.local.isDownloadingActive&&latest.local.downloadOffset==0L&&latest.local.downloadedPrefixSize>=t.requestedLimit&&t.requestedLimit>0
        if(t.account==Telegram.accountId&&t.id !in pins&&!latest.local.isDownloadingCompleted&&!rangeFinished)runCatching{Telegram.send(TdApi.CancelDownloadFile(t.id,false))}
    }
    private fun revokeMetadataLocked(){metadata.values.toList().forEach{revokeMetadataTicketLocked(it)}}
    fun revokeMetadata()=synchronized(lock){revokeMetadataLocked()}
    fun releaseMetadata(t:MetadataTicket)=synchronized(lock){revokeMetadataTicketLocked(t)}
    private val metadataWorker=Executors.newSingleThreadExecutor()
    private val tagged=mutableSetOf<String>()
    // Only watched demand/prefetch files. File updates are coalesced, never read or queried
    // on the TDLib callback or audio thread. The required byte boundary avoids repeated parsing.
    private data class MetadataWatch(val track:Track,var needed:Long=4,var busy:Boolean=false,var latest:TdApi.File?=null)
    private val metadataWatches=LinkedHashMap<Int,MetadataWatch>()
    private fun prefixLength(f:TdApi.File)=if(f.local.downloadOffset==0L)f.local.downloadedPrefixSize else 0L
    fun metadataUpdate(f:TdApi.File){
        val t=synchronized(tagged){metadataWatches[f.id]?.takeIf{f.local.isDownloadingCompleted||it.needed!=Long.MAX_VALUE}?.track}?:return
        tags(t,f)
    }
    private fun prefixTags(t:Track,f:TdApi.File){
        if(t.unique.isBlank()||t.unique!=f.remote.uniqueId||t.account!=Telegram.accountId)return
        synchronized(tagged){
            if(isClearing||t.key+"/"+f.remote.uniqueId in tagged)return
            val old=metadataWatches[f.id]
            val watch=if(old!=null&&old.track.key==t.key&&old.track.unique==t.unique)old else MetadataWatch(t).also{metadataWatches[f.id]=it}
            while(metadataWatches.size>64){val remove=metadataWatches.entries.firstOrNull{!it.value.busy&&it.key!=f.id}?:break;metadataWatches.remove(remove.key)}
            watch.latest=f
            val available=prefixLength(f)
            if(watch.busy||watch.needed==Long.MAX_VALUE||available<watch.needed||f.local.path.isNullOrBlank())return
            watch.busy=true
            val path=f.local.path
            metadataWorker.execute{
                var next=Long.MAX_VALUE
                try{
                    if(!isClearing&&t.account==Telegram.accountId&&Library.track(t.key)?.unique==t.unique&&!Library.catalogUsable(t)){
                        val began=android.os.SystemClock.elapsedRealtime()
                        val result=PrefixTags.scan(File(path),available)
                        when(result.state){
                            "NEED"->{
                                next=maxOf(available+1,result.needed)
                                if(MetadataExtractor.publishText(t,result))Indexer.changed()
                            }
                            "READY"->{
                                MetadataExtractor.prefix(t,result)
                                Diagnostics.event("Metadata prefix: ready at "+available+" bytes / "+(android.os.SystemClock.elapsedRealtime()-began)+" ms")
                            }
                            else->Diagnostics.event("Metadata prefix: complete-file fallback")
                        }
                    }
                }catch(_:Exception){next=Long.MAX_VALUE}
                finally{
                    val latest=synchronized(tagged){
                        watch.needed=next;watch.busy=false
                        if(metadataWatches[f.id]===watch&&!isClearing)watch.latest else null
                    }
                    // If the needed bytes arrived while parsing, process the newest snapshot.
                    if(latest!=null&&next!=Long.MAX_VALUE&&prefixLength(latest)>=next)tags(t,latest)
                }
            }
        }
    }
    fun resolve(t:Track,cancelled:()->Boolean={false}):TdApi.File {
        if(t.account!=Telegram.accountId || !Library.isSelected(t.account,t.chat,t.topic))throw IOException("Source unavailable")
        val cached=runCatching { Telegram.call(TdApi.GetFile(t.fileId),cancelled) as TdApi.File }.getOrNull()
        if(cancelled())throw IOException("File resolution cancelled")
        if(cached!=null && t.unique.isNotEmpty() && cached.remote.uniqueId==t.unique)return cached
        val msg=Telegram.call(TdApi.GetMessage(t.chat,t.message),cancelled) as TdApi.Message
        val resolved=audioFile(msg)?:throw IOException("Audio no longer available")
        if(t.unique.isNotBlank()&&resolved.remote.uniqueId!=t.unique)throw IOException("Audio identity changed; synchronize library")
        return resolved
    }
    fun request(t:Track,priority:Int,pin:Boolean=false,position:Long=0L,completeMode:Boolean=false):TdApi.File = synchronized(lock) {
        if(isClearing)throw IOException("Audio cache cleanup in progress")
        if(pin)setMetadataIdle(false)
        revokeMetadataLocked()
        val started=if(pin&&Diagnostics.enabled)Diagnostics.now() else 0L
        val f=resolve(t)
        if(started!=0L){Diagnostics.resolved(Diagnostics.now()-started);Diagnostics.cacheAtResolve(f)}
        // Do not let a lower-priority prefetch reposition an active playback download.
        if(!pin&&f.id in pins)return@synchronized f
        if(pin){
            // A Media3 source takes ownership of this download. Never cancel a pinned file.
            if(prefetch?.id==f.id){prefetch=null;urgentCancelId=null}
            else if(!allowPrefetch||position>0){requestUrgentCancelLocked(t.key)}
            pins[f.id]=(pins[f.id]?:0)+1
            demand[f.id]=Transfer(t.account,t.key,f.id,System.nanoTime())
        }
        try {
            Library.touch(t.account,f)
            if(f.local.isDownloadingCompleted) { tags(t,f); f }
            else {prefixTags(t,f);val requestAt=if(pin&&Diagnostics.enabled)Diagnostics.now() else 0L;val offset=if(pin)ReadPolicy.downloadOffset(position,f.local.downloadOffset,f.local.downloadedPrefixSize,completeMode) else 0L;val result=Telegram.call(TdApi.DownloadFile(f.id,priority,offset,0,false)) as TdApi.File;if(pin&&offset!=0L)Diagnostics.event("Range request at $offset");if(requestAt!=0L)Diagnostics.requested(Diagnostics.now()-requestAt);tags(t,result);result}
        } catch(e:Exception) { if(pin)unpin(f.id);throw e }
    }
    // At most one explicit background download owns this slot. Cancel, not delete, to
    // preserve any downloaded prefix and allow resumption when the buffer recovers.
    // Send an urgent cancellation ahead of the foreground request without waiting for
    // acknowledgement on the Media3 loader. The planner retains the slot and verifies
    // cancellation before granting another speculative download.
    private fun requestUrgentCancelLocked(currentKey:String?){
        val old=prefetch?:return
        if(old.account!=Telegram.accountId||old.id in pins||old.key==currentKey||urgentCancelId==old.id)return
        runCatching{
            Telegram.send(TdApi.CancelDownloadFile(old.id,false))
            urgentCancelId=old.id
            Diagnostics.event("Adaptive prefetch: urgent cancellation requested")
        }
    }
    fun protectWaitingRead(currentKey:String?){
        if(!idlePlayback&&hasMetadata())revokeMetadata()
        val old=prefetch
        if(!allowPrefetch&&old!=null&&urgentCancelId!=old.id)synchronized(lock){if(!allowPrefetch)requestUrgentCancelLocked(currentKey);Unit}
    }
    private fun cancelPrefetchLocked(currentKey:String?):Boolean {
        val old=prefetch?:return true
        if(old.account!=Telegram.accountId){prefetch=null;urgentCancelId=null;return true}
        if(old.id in pins||old.key==currentKey){
            demand[old.id]=old;prefetch=null;urgentCancelId=null;return true
        }
        val cancelled=runCatching{Telegram.call(TdApi.CancelDownloadFile(old.id,false))}.isSuccess||
            runCatching{(Telegram.call(TdApi.GetFile(old.id)) as TdApi.File).local.isDownloadingCompleted}.getOrDefault(false)
        if(cancelled){
            prefetch=null;urgentCancelId=null
            Diagnostics.prefetchTransfer("suspended")
        }else Diagnostics.prefetchTransfer("cancel pending")
        return cancelled
    }
    fun suspendPrefetch(currentKey:String?,stillCurrent:()->Boolean){
        synchronized(lock){if(stillCurrent())cancelPrefetchLocked(currentKey);Unit}
    }
    fun reconcilePrefetch(currentKey:String?,eligible:Set<String>,stillCurrent:()->Boolean){
        synchronized(lock){
            val old=prefetch
            if(stillCurrent()&&old!=null&&(old.key==currentKey||old.key !in eligible))cancelPrefetchLocked(currentKey)
            Unit
        }
    }
    fun retireDemand(currentKey:String?,stillCurrent:()->Boolean)=synchronized(lock){
        if(!stillCurrent())return@synchronized
        for(old in demand.values.toList()){
            if(!stillCurrent())break
            if(old.account!=Telegram.accountId){demand.remove(old.id);continue}
            if(old.key==currentKey||old.id in pins)continue
            val stopped=runCatching{
                val f=Telegram.call(TdApi.GetFile(old.id)) as TdApi.File
                if(!f.local.isDownloadingCompleted)Telegram.call(TdApi.CancelDownloadFile(old.id,false))
            }.isSuccess
            if(stopped)demand.remove(old.id)
        }
    }
    fun prefetchNext(t:Track,currentKey:String?,stillSafe:()->Boolean):TdApi.File? {
        if(isClearing||!allowPrefetch||!stillSafe())return null
        // Resolving a stale TDLib ID can fetch a message; do not hold the playback lock for it.
        val f=resolve(t)
        tags(t,f)
        return synchronized(lock){
            if(isClearing||!allowPrefetch||!stillSafe())return@synchronized null
            revokeMetadataLocked()
            if(f.local.isDownloadingCompleted){
                if(prefetch?.id==f.id){prefetch=null;urgentCancelId=null}
                Library.touch(t.account,f);tags(t,f)
                return@synchronized f
            }
            if(f.id in pins){
                if(prefetch?.id!=f.id)cancelPrefetchLocked(currentKey)
                return@synchronized f
            }
            val old=prefetch
            if(old!=null&&old.id!=f.id&&!cancelPrefetchLocked(currentKey))return@synchronized null
            val now=System.nanoTime()
            val active=prefetch
            if(active!=null&&active.id==f.id&&(f.local.isDownloadingActive||now-active.requestedAt<3_000_000_000L))return@synchronized f
            if(isClearing||!allowPrefetch||!stillSafe())return@synchronized null
            Library.touch(t.account,f)
            // Preserve a contiguous prefix. All speculative downloads request the full file.
            // Register before sending so a timed-out request can still be cancelled.
            prefetch=Transfer(t.account,t.key,f.id,now);urgentCancelId=null
            val requested=Telegram.call(TdApi.DownloadFile(f.id,16,0,0,false)) as TdApi.File
            Diagnostics.prefetchTransfer("started")
            tags(t,requested)
            if(requested.local.isDownloadingCompleted){prefetch=null;urgentCancelId=null}
            requested
        }
    }
    fun unpin(id:Int) = synchronized(lock) { val n=(pins[id]?:0)-1; if(n<=0)pins.remove(id) else pins[id]=n; Unit }
    fun tags(t:Track,f:TdApi.File) {
        if(t.account!=Telegram.accountId||(t.unique.isNotBlank()&&t.unique!=f.remote.uniqueId))return
        if(!f.local.isDownloadingCompleted){prefixTags(t,f);return}
        if(f.local.path.isNullOrBlank())return
        // Read basic embedded tags once per process; no duplicate audio copy.
        synchronized(tagged) {
            metadataWatches.remove(f.id)
            if(isClearing||!tagged.add(t.key+"/"+f.remote.uniqueId))return
            metadataWorker.execute {
                if(MetadataExtractor.complete(t,f.local.path)){
                    Library.metadataMark(t,"READY");Indexer.changed()
                }else synchronized(tagged){tagged.remove(t.key+"/"+f.remote.uniqueId)}
            }
        }
    }
    fun protect(ids:Set<Int>) { synchronized(lock){protectedIds=ids} }
    fun trim(limit:Long,stillSafe:()->Boolean){
        if(isClearing||!stillSafe())return
        val account=Telegram.accountId;if(account==0L)return
        val files=mutableListOf<TdApi.File>()
        for(c in Library.cached(account)){
            if(isClearing||!stillSafe()||account!=Telegram.accountId)return
            val f=runCatching{Telegram.call(TdApi.GetFile(c.id)){!stillSafe()||isClearing||account!=Telegram.accountId} as TdApi.File}.getOrNull()?:continue
            if(c.unique.isBlank()||f.remote.uniqueId!=c.unique)continue
            files.add(f)
        }
        var total=files.sumOf{it.local.downloadedSize};var count=files.size
        if(Diagnostics.enabled)files.forEach{Diagnostics.file(it)}
        for(f in files){
            if(total<=limit||isClearing||!stillSafe()||account!=Telegram.accountId)break
            val ok=synchronized(lock){
                if(isClearing||!stillSafe()||metadata.containsKey(f.id)||f.id in pins||f.id in demand||f.id in protectedIds||prefetch?.id==f.id||!f.local.canBeDeleted)return@synchronized false
                val deleted=runCatching {
                    if(f.local.isDownloadingActive)Telegram.call(TdApi.CancelDownloadFile(f.id,false)){!stillSafe()||isClearing||account!=Telegram.accountId}
                    if(!stillSafe()||isClearing||account!=Telegram.accountId)return@runCatching false
                    Telegram.call(TdApi.DeleteFile(f.id)){!stillSafe()||isClearing||account!=Telegram.accountId}
                    val check=Telegram.call(TdApi.GetFile(f.id)){!stillSafe()||isClearing||account!=Telegram.accountId} as TdApi.File
                    check.remote.uniqueId==f.remote.uniqueId&&!check.local.isDownloadingActive&&!check.local.isDownloadingCompleted&&check.local.downloadedSize==0L
                }.getOrDefault(false)
                if(deleted)Library.uncache(account,f.id)
                deleted
            }
            if(ok){total-=f.local.downloadedSize;count--}
        }
        Diagnostics.cache(total,count)
    }
    // Run only on the service worker after its pending prefetch task, with new requests gated.
    // Wait for Media3 and metadata readers to release local files before deleting through TDLib.
    fun awaitCacheReaders(account:Long){
        check(isClearing)
        check(account!=0L&&account==Telegram.accountId&&Telegram.isReady())
        val deadline=System.nanoTime()+15_000_000_000L
        while(!synchronized(lock){pins.isEmpty()}){
            check(account==Telegram.accountId&&Telegram.isReady()){"Telegram account unavailable"}
            if(System.nanoTime()>=deadline)throw IOException("Audio readers are still active; try again")
            Thread.sleep(50)
        }
        // tags() schedules under the same lock and refuses new jobs during cleanup.
        val barrier=synchronized(tagged){metadataWatches.clear();metadataWorker.submit(Runnable {})}
        barrier.get(15,TimeUnit.SECONDS)
        protect(emptySet())
        synchronized(tagged){tagged.clear()}
    }
    fun clearTracked(account:Long):ClearReport {
        check(isClearing)
        fun checkAccount(){
            if(account==0L||account!=Telegram.accountId||!Telegram.isReady())throw IOException("Telegram account unavailable")
            if(Thread.currentThread().isInterrupted)throw IOException("Cache cleanup interrupted")
        }
        checkAccount()
        awaitCacheReaders(account)
        var cleared=0;var alreadyCold=0;var failed=0;var freed=0L;var unknown=0
        val reasons=linkedMapOf<String,Int>()
        val handled=hashSetOf<Int>()
        fun cold(f:TdApi.File)=!f.local.isDownloadingActive&&!f.local.isDownloadingCompleted&&f.local.downloadedSize==0L&&f.local.downloadedPrefixSize==0L
        fun get(id:Int,unique:String):TdApi.File {
            checkAccount()
            val f=Telegram.call(TdApi.GetFile(id)) as TdApi.File
            checkAccount()
            if(unique.isBlank()||f.remote.uniqueId!=unique)throw IOException("Audio file identity no longer matches")
            return f
        }
        fun erase(original:Library.Cached,tracked:Boolean){
            try{
                var f=try{get(original.id,original.unique)}catch(e:Exception){
                    if(e is TdRequestTimeout||e is InterruptedException)throw e
                    if(!tracked){unknown++;return}
                    val t=Library.trackByUnique(account,original.unique)?:throw IOException("Cached identity unavailable")
                    val found=resolve(t)
                    if(found.remote.uniqueId!=original.unique)throw IOException("Cached identity changed")
                    found
                }
                if(!handled.add(f.id)){
                    // A stale tracked ID and a current library ID may refer to the same file.
                    if(cold(get(f.id,original.unique)))Library.uncache(account,original.id)
                    return
                }
                val id=f.id
                val wasCold=cold(f)
                val before=f.local.downloadedSize
                // Cancelling a completed/non-running download is unnecessary and may fail.
                if(f.local.isDownloadingActive){
                    val cancel=runCatching{Telegram.call(TdApi.CancelDownloadFile(id,false))}
                    repeat(5){if(f.local.isDownloadingActive){Thread.sleep(100);f=get(id,original.unique)}}
                    if(f.local.isDownloadingActive){
                        cancel.exceptionOrNull()?.let{throw it}
                        throw IOException("Audio download still active")
                    }
                }
                if(!cold(f)){
                    if(!f.local.canBeDeleted)throw IOException("TDLib file cannot be deleted")
                    Telegram.call(TdApi.DeleteFile(id))
                    f=get(id,original.unique)
                    repeat(5){if(!cold(f)){Thread.sleep(100);f=get(id,original.unique)}}
                }
                if(!cold(f))throw IOException("TDLib did not confirm an empty local file")
                checkAccount()
                Library.uncache(account,original.id)
                Library.uncache(account,id)
                synchronized(lock){
                    if(prefetch?.id==id||prefetch?.id==original.id){prefetch=null;urgentCancelId=null}
                    demand.remove(id);demand.remove(original.id)
                }
                if(wasCold)alreadyCold++ else{cleared++;freed+=before}
            }catch(e:Exception){
                checkAccount()
                if(e is TdRequestTimeout||e is InterruptedException)throw e
                failed++
                val reason=if(e is TdException)"TDLib ${e.code}: ${e.message?.substringAfter(": ")?.take(100)}"else e.message?.take(120)?:e.javaClass.simpleName
                reasons[reason]=(reasons[reason]?:0)+1
            }
        }
        val tracked=Library.cached(account)
        val trackedIds=tracked.mapTo(hashSetOf()){it.id}
        for(c in tracked)erase(c,true)
        // Also check known audio IDs in selected sources, including files cached by
        // earlier releases or TDLib before Replay registered them. Never resolve
        // missing untracked IDs over the network, nor delete unverified files.
        for(c in Library.audioCandidates(account)){
            if(c.id !in trackedIds&&c.id !in handled)erase(c,false)
        }
        return ClearReport(cleared,alreadyCold,failed,freed,unknown,reasons)

    }

}
@UnstableApi
class AudioSource : BaseDataSource(true) {
    private var uri:Uri?=null;private var id=-1;private var position=0L;private var remaining=0L
    private var handle:RandomAccessFile?=null;private var path:String?=null;private var started=false;private var track:Track?=null
    private var lastRequest=0L;private var state:TdApi.File?=null
    private var debugOpened=0L;private var debugFirst=false
    private var completeMode=false;private var taggedComplete=false
    private var wakeTicket:FileWakeups.Ticket<TdApi.File>?=null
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
            if(Library.prefs().getBoolean("eventWait",true))wakeTicket=audioFileWakeups.subscribe(id)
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
    private fun eventSnapshot(f:TdApi.File)=AudioEventPolicy.Snapshot(
        f.id,f.remote.uniqueId,f.local.path,f.size,f.local.downloadOffset,f.local.downloadedPrefixSize,
        f.local.downloadedSize,f.local.isDownloadingActive,f.local.isDownloadingCompleted)
    private fun waitForBytes(complete:Boolean=false):TdApi.File {
        val deadline=System.nanoTime()+90_000_000_000L
        var debugWait=0L
        val ticket=wakeTicket
        var generation=ticket?.snapshot()?:0L
        var verifiedAt=0L
        var next:TdApi.File?=null
        var reason="initial"
        while(true){
            if(Thread.currentThread().isInterrupted||Downloads.isClearing||track?.account!=Telegram.accountId)throw IOException("Cancelled")
            val old=state;if(old!=null && (if(complete)old.local.isDownloadingCompleted else available(old)>0)){if(debugWait!=0L)Diagnostics.waited(Diagnostics.now()-debugWait);return old}
            if(debugWait==0L&&Diagnostics.enabled)debugWait=Diagnostics.now()
            Downloads.protectWaitingRead(track?.key)
            // Every new wait starts with a fresh query. Updates during this wait
            // can replace redundant queries only while their identity/range is compatible.
            val f=next?:run{
                generation=ticket?.snapshot()?:0L
                Diagnostics.waitQuery(reason)
                val result=Telegram.call(TdApi.GetFile(id)) as TdApi.File
                verifiedAt=System.nanoTime()
                result
            }
            next=null;state=f
            Diagnostics.file(f)
            if(if(complete)f.local.isDownloadingCompleted else available(f)>0){if(debugWait!=0L)Diagnostics.waited(Diagnostics.now()-debugWait);return f}
            if(System.nanoTime()>=deadline){if(Diagnostics.enabled)Diagnostics.event("Source data wait timeout");throw IOException("Waiting for Telegram audio timed out")}
            val now=System.nanoTime()
            val offset=ReadPolicy.downloadOffset(position,f.local.downloadOffset,f.local.downloadedPrefixSize,completeMode||complete)
            if((!f.local.isDownloadingActive||offset!=f.local.downloadOffset)&&now-lastRequest>2_000_000_000L){
                lastRequest=now;Diagnostics.event("TDLib range/retry at $offset")
                generation=ticket?.snapshot()?:0L
                state=Telegram.call(TdApi.DownloadFile(id,32,offset,0,false)) as TdApi.File
                verifiedAt=System.nanoTime()
            }
            val updated=state
            if(updated!=null&&(if(complete)updated.local.isDownloadingCompleted else available(updated)>0))continue
            try {
                if(ticket==null){Thread.sleep(100);Diagnostics.waitWake("poll");reason="poll"}
                else {
                    val update=ticket.awaitUpdate(generation,500)
                    if(update==null){Diagnostics.waitWake("fallback");reason="safety"}
                    else {
                        generation=update.generation
                        Diagnostics.waitWake("event")
                        val candidate=update.value
                        val prior=state
                        if(prior!=null&&candidate!=null&&AudioEventPolicy.compatible(eventSnapshot(prior),eventSnapshot(candidate))&&System.nanoTime()-verifiedAt<2_000_000_000L){
                            // Only confirmed contiguous TDLib bytes may be read;
                            // timeout/retry and sparse-range policy remain unchanged.
                            next=candidate;Diagnostics.waitEventUsed()
                        }else {Diagnostics.waitEventRejected();reason="safety"}
                    }
                }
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
    override fun close(){invalidateHandle();ahead=null;state=null;track=null;uri=null;if(id!=-1){wakeTicket?.let{audioFileWakeups.release(id,it)};Downloads.unpin(id)};wakeTicket=null;id=-1;if(started){started=false;transferEnded()}}

}
@UnstableApi
class PlaybackService:MediaLibraryService(){
    data class CacheReset(val audio:Downloads.ClearReport?,val metadata:Int?,val artCleared:Boolean){
        fun summary()=listOfNotNull(audio?.let{"Audio: "+it.summary()},metadata?.let{"Metadata: $it tracks reset; artwork "+(if(artCleared)"cleared" else "not fully cleared")}).joinToString("\n")
        val incomplete get()=(audio?.let{it.failed>0||it.unknown>0}?:false)||!artCleared
    }
    companion object {
        // Activity and MediaLibraryService share the main thread and application process.
        @Volatile private var active:PlaybackService?=null
        fun clearCaches(audio:Boolean,metadata:Boolean,done:(Result<CacheReset>)->Unit):Boolean =
            active?.startCacheClear(audio,metadata,done)?:false
        internal fun advanced():AdvancedPlayback?=active?.advancedPlayback
        internal fun watchPlayer():Player?=active?.takeUnless{it.destroyed}?.player
        internal fun widgetQueue(group:String,account:Long)=active?.takeUnless{it.destroyed}?.browser?.widgetQueue(group,account)
        internal fun widgetDetail(key:String)=active?.takeUnless{it.destroyed}?.browser?.detail(key)
        fun accountSyncIdle():Boolean=active==null||Downloads.metadataIdle()
        fun audioDebug():String=active?.advancedPlayback?.debug()?:"DSP: unavailable"
        fun resetAudioDiagnostics(){active?.advancedPlayback?.reset()}
        fun applyPersonalSettings(account:Long,selected:Set<String>){active?.let{s->s.handler.post{
            if(!s.destroyed&&Telegram.accountId==account){
                val p=Library.prefs();s.player.shuffleModeEnabled=p.getBoolean("shuffle",false);s.player.repeatMode=p.getInt("repeat",0).coerceIn(0,2)
                for(i in s.player.mediaItemCount-1 downTo 0){
                    val parts=s.player.getMediaItemAt(i).mediaId.split('/')
                    if(parts.getOrNull(0)?.toLongOrNull()==account&&s.player.getMediaItemAt(i).mediaId !in selected)s.player.removeMediaItem(i)
                }
            }
        }}}
    }
    private lateinit var player:ExoPlayer;private lateinit var session:MediaLibrarySession
    private lateinit var ledger:PlaybackLedger
    private lateinit var advancedPlayback:AdvancedPlayback
    private val processor=ReplayAudioProcessor()
    private var lastPersonalSync=0L
    private lateinit var browser:CarBrowser
    private lateinit var carControls:CarControls
    // Media3 1.6.1 requests a session using an anonymous legacy placeholder
    // during the synchronous platform onBind call, before authenticating the
    // actual browser in its onGetRoot. This flag is confined to the main thread.
    private var legacyBinding=false
    private val handler=Handler(Looper.getMainLooper());private val worker=Executors.newSingleThreadExecutor()
    private data class PlanSpec(val current:String?,val next:List<String>,val seconds:Int,val limit:Long)
    private data class PlanRequest(val spec:PlanSpec,val gate:PrefetchPolicy.Gate,val trimSafe:Boolean)
    @Volatile private var desired:PlanRequest?=null
    private var destroyed=false
    private var spec:PlanSpec?=null
    private var gate=PrefetchPolicy.Gate.IDLE
    private var advanced=false;private var startPosition=0L;private var playingSince=0L
    private var planning=false;private var lastWorkerAt=0L
    // Only the serial worker accesses these.
    private var workerSpec:PlanSpec?=null
    private var plannedTracks=emptyList<Track>()
    private val ids=mutableMapOf<String,Int>()
    private val completed=mutableSetOf<String>()
    private var lastTrimAt=0L
    private val tick=object:Runnable{override fun run(){plan();ledger.tick();advancedPlayback.update();WidgetHub.tick();val now=android.os.SystemClock.elapsedRealtime();if(now-lastPersonalSync>=300000L){lastPersonalSync=now;PersonalSync.request()};handler.postDelayed(this,500)}}
    override fun onCreate(){super.onCreate()
        browser=CarBrowser(this);CarBrowser.trace("Playback service created");browser.restore()
        val renderers=object:DefaultRenderersFactory(this){
            override fun buildAudioSink(context:android.content.Context,enableFloatOutput:Boolean,enableAudioTrackPlaybackParams:Boolean):AudioSink {
                return DefaultAudioSink.Builder(context).setEnableFloatOutput(false).setAudioProcessors(arrayOf<androidx.media3.common.audio.AudioProcessor>(processor)).build()
            }
        }
        player=ExoPlayer.Builder(this,renderers).setMediaSourceFactory(DefaultMediaSourceFactory(DataSource.Factory{AudioSource()})).build()
        advancedPlayback=AdvancedPlayback(player,processor)
        Diagnostics.attach(player)
        ledger=PlaybackLedger(player,handler)
        player.shuffleModeEnabled=Library.prefs().getBoolean("shuffle",false);player.repeatMode=Library.prefs().getInt("repeat",0).coerceIn(0,2)
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),true)
        player.setHandleAudioBecomingNoisy(true);player.setWakeMode(C.WAKE_MODE_LOCAL)
        val intent=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        carControls=CarControls(browser,player,handler){advancedPlayback.settingsChanged()}
        session=MediaLibrarySession.Builder(this,player,object:MediaLibrarySession.Callback{
            override fun onConnect(session:MediaSession,controller:MediaSession.ControllerInfo):MediaSession.ConnectionResult {
                CarBrowser.trace("Connected controller: ${controller.packageName}, uid=${controller.uid}, version=${controller.controllerVersion}, trusted=${controller.isTrusted}")
                val auto=this@PlaybackService.browser.verifiedAuto(controller)
                if(auto||session.isMediaNotificationController(controller)){
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(CarControls.sessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS)).build()
                }
                return super.onConnect(session,controller)
            }
            override fun onGetLibraryRoot(session:MediaLibrarySession,browser:MediaSession.ControllerInfo,params:LibraryParams?):ListenableFuture<LibraryResult<MediaItem>> {
                val allowed=this@PlaybackService.browser.allowed(browser)
                CarBrowser.trace("Root requested: ${browser.packageName}, uid=${browser.uid}, accepted=$allowed")
                // A legacy binder is shared infrastructure, NOT authorization
                // to access the private Telegram-backed music library.
                if(!allowed)return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
                carControls.connected(session,browser)
                return Futures.immediateFuture(LibraryResult.ofItem(this@PlaybackService.browser.root(params),this@PlaybackService.browser.rootParams()))
            }
            override fun onGetChildren(session:MediaLibrarySession,browser:MediaSession.ControllerInfo,parentId:String,page:Int,pageSize:Int,params:LibraryParams?):ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                if(!this@PlaybackService.browser.allowed(browser))return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
                val car = this@PlaybackService.browser
                val preview = if ((parentId == "home" || parentId.startsWith("home/compact/")) &&
                    car.verifiedAuto(browser) && Library.prefs().getBoolean("labLyrics", false)) {
                    player.currentMediaItem?.mediaId?.let { it to player.currentPosition }
                } else null
                return car.getChildren(parentId, params, preview)
            }
            override fun onGetItem(session:MediaLibrarySession,browser:MediaSession.ControllerInfo,mediaId:String):ListenableFuture<LibraryResult<MediaItem>> {
                if(!this@PlaybackService.browser.allowed(browser))return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
                return this@PlaybackService.browser.getItem(mediaId)
            }
            override fun onPostConnect(session:MediaSession,controller:MediaSession.ControllerInfo){
                carControls.connected(session,controller)
            }
            override fun onDisconnected(session:MediaSession,controller:MediaSession.ControllerInfo){
                carControls.disconnected(controller)
            }
            override fun onCustomCommand(session:MediaSession,controller:MediaSession.ControllerInfo,customCommand:SessionCommand,args:Bundle):ListenableFuture<SessionResult>{
                if(customCommand.customAction.startsWith(CarControls.PREFIX))return carControls.command(controller,customCommand)
                return super.onCustomCommand(session,controller,customCommand,args)
            }
            override fun onSearch(session:MediaLibrarySession,browser:MediaSession.ControllerInfo,query:String,params:LibraryParams?):ListenableFuture<LibraryResult<Void>>{
                if(!this@PlaybackService.browser.allowed(browser))return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
                val f=this@PlaybackService.browser.searchItems(query)
                return Futures.catching(Futures.transform(f,{items->
                    if(destroyed)return@transform LibraryResult.ofError<Void>(SessionError.ERROR_INVALID_STATE)
                    session.notifySearchResultChanged(browser,query,items!!.size,params)
                    LibraryResult.ofVoid()
                },mainExecutorCompat()),Exception::class.java,{LibraryResult.ofError<Void>(SessionError.ERROR_IO)},mainExecutorCompat())
            }
            override fun onGetSearchResult(session:MediaLibrarySession,browser:MediaSession.ControllerInfo,query:String,page:Int,pageSize:Int,params:LibraryParams?):ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>{
                if(!this@PlaybackService.browser.allowed(browser))return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
                if(page<0||pageSize<=0)return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                return Futures.catching(Futures.transform(this@PlaybackService.browser.searchItems(query),{items->
                    val rows=items.orEmpty()
                    val from=(page.toLong()*pageSize).coerceAtMost(rows.size.toLong()).toInt()
                    val end=(from.toLong()+pageSize).coerceAtMost(rows.size.toLong()).toInt()
                    LibraryResult.ofItemList(rows.subList(from,end),params)
                },mainExecutorCompat()),Exception::class.java,{LibraryResult.ofError<ImmutableList<MediaItem>>(SessionError.ERROR_IO)},mainExecutorCompat())
            }
            override fun onSetMediaItems(session:MediaSession,controller:MediaSession.ControllerInfo,mediaItems:List<MediaItem>,startIndex:Int,startPositionMs:Long):ListenableFuture<MediaSession.MediaItemsWithStartPosition>{
                if(!this@PlaybackService.browser.allowed(controller))return Futures.immediateFailedFuture(SecurityException("Media library access denied"))
                if(Downloads.isClearing)return Futures.immediateFailedFuture(IllegalStateException("Audio cache cleanup in progress"))
                if(mediaItems.size==1&&this@PlaybackService.browser.isContextual(mediaItems[0])){
                    val future=this@PlaybackService.browser.queue(mediaItems[0],startPositionMs)
                    return Futures.transform(future,{plan->
                        val p=requireNotNull(plan)
                        check(!destroyed&&!Downloads.isClearing&&p.account==Telegram.accountId&&Telegram.isReady())
                        if(p.smart)player.shuffleModeEnabled=false
                        else p.restoredShuffle?.let{player.shuffleModeEnabled=it}
                        MediaSession.MediaItemsWithStartPosition(p.items,p.index,p.position)
                    },mainExecutorCompat())
                }
                return super.onSetMediaItems(session,controller,mediaItems,startIndex,startPositionMs)
            }
            override fun onAddMediaItems(session:MediaSession,controller:MediaSession.ControllerInfo,mediaItems:List<MediaItem>):ListenableFuture<List<MediaItem>> {
                if(!this@PlaybackService.browser.allowed(controller))return Futures.immediateFailedFuture(SecurityException("Media library access denied"))
                if(Downloads.isClearing)return Futures.immediateFailedFuture(IllegalStateException("Audio cache cleanup in progress"))
                if(controller.packageName==CarBrowser.AUTO)CarBrowser.trace("Playback items requested: ${mediaItems.size}")
                if(this@PlaybackService.browser.verifiedAuto(controller)||mediaItems.any{this@PlaybackService.browser.isContextual(it)})
                    return this@PlaybackService.browser.addItems(mediaItems)
                val result=mediaItems.mapNotNull { Library.track(it.mediaId)?.item() }
                return if(result.size==mediaItems.size)Futures.immediateFuture(result) else Futures.immediateFailedFuture(IllegalArgumentException("Unknown Replay media item"))
            }
        }).setSessionActivity(intent).build()
        player.addListener(object:Player.Listener{
            override fun onMediaItemTransition(mediaItem:MediaItem?,reason:Int){if(!destroyed){ledger.onTransition(reason);advancedPlayback.transition(reason)}}
            override fun onEvents(player:Player,events:Player.Events){
                if(destroyed)return
                WatchPhone.playerChanged()
                WidgetHub.playerChanged(events.contains(Player.EVENT_POSITION_DISCONTINUITY))
                if(events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)||events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)||
                    events.contains(Player.EVENT_REPEAT_MODE_CHANGED)||events.contains(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)||
                    events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)||events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED))carControls.changed()
                if(Downloads.isClearing){
                    if(events.contains(Player.EVENT_TIMELINE_CHANGED)&&player.mediaItemCount>0){player.stop();player.clearMediaItems()}
                    return
                }
                if(events.contains(Player.EVENT_IS_PLAYING_CHANGED)||events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)||events.contains(Player.EVENT_POSITION_DISCONTINUITY))ledger.tick()
                if(events.contains(Player.EVENT_REPEAT_MODE_CHANGED)||events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED))Library.prefs().edit().putBoolean("shuffle",player.shuffleModeEnabled).putInt("repeat",player.repeatMode).apply()
                val reset=events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)||events.contains(Player.EVENT_POSITION_DISCONTINUITY)
                val rebuild=reset||events.contains(Player.EVENT_TIMELINE_CHANGED)||events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)||events.contains(Player.EVENT_REPEAT_MODE_CHANGED)
                if(reset||rebuild||events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)||events.contains(Player.EVENT_IS_PLAYING_CHANGED)){
                    plan(rebuild,reset)
                }
            }
        })
        active=this
        WatchPhone.playerChanged()
        WidgetHub.playerChanged(true)
        handler.post(tick)
    }
    private fun startCacheClear(audio:Boolean,metadata:Boolean,done:(Result<CacheReset>)->Unit):Boolean {
        val account=Telegram.accountId
        if(account==0L||!Telegram.isReady()||!Downloads.beginClear())return false
        // Stop playback and discard the active queue so no background request repopulates it.
        // The library, playlist definitions, repeat/shuffle and prefetch preferences are untouched.
        desired=null;spec=null;gate=PrefetchPolicy.Gate.IDLE;Downloads.setPrefetchAllowed(false);Downloads.setMetadataIdle(false);MetadataIndexer.holdForColdTest()
        try{
            player.pause()
            player.stop()
            player.clearMediaItems()
            advancedPlayback.clearQueue();advancedPlayback.clearLoop()
            worker.execute{
                val result=runCatching{
                    MetadataIndexer.waitForIdle()
                    val report=if(audio)Downloads.clearTracked(account) else {
                        Downloads.awaitCacheReaders(account)
                        Downloads.suspendPrefetch(null){Downloads.isClearing&&account==Telegram.accountId}
                        Downloads.retireDemand(null){Downloads.isClearing&&account==Telegram.accountId}
                        null
                    }
                    val count=if(metadata)Library.clearMetadata(account) else null
                    val art=if(metadata)ArtCache.clear(account) else true
                    Diagnostics.reset()
                    if(report!=null&&report.failed==0&&report.unknown==0)Diagnostics.cache(0L,0)
                    val reset=CacheReset(report,count,art)
                    Diagnostics.event("Cache cleanup: "+reset.summary().replace('\n',';'))
                    report?.reasons?.forEach{(reason,count)->Diagnostics.event("Audio cache cleanup: $count × $reason")}
                    if(metadata)Indexer.changed()
                    reset
                }
                workerSpec=null;plannedTracks=emptyList();ids.clear();completed.clear();lastTrimAt=0
                Downloads.endClear()
                Handler(Looper.getMainLooper()).post{done(result)}
            }
        }catch(e:Exception){
            Downloads.endClear()
            Handler(Looper.getMainLooper()).post{done(Result.failure(e))}
        }
        return true
    }
    override fun onBind(intent:Intent?):IBinder? {
        // Do not infer the remote client's identity from the bind Intent.
        // The platform passes the real UID/package later, in the browser handshake.
        val action=intent?.action
        val wasLegacyBinding=legacyBinding
        legacyBinding=action==android.service.media.MediaBrowserService.SERVICE_INTERFACE
        CarBrowser.trace("Service bind: ${when(action){
            android.service.media.MediaBrowserService.SERVICE_INTERFACE->"platform browser"
            MediaLibraryService.SERVICE_INTERFACE->"Media3 library"
            androidx.media3.session.MediaSessionService.SERVICE_INTERFACE->"Media3 session"
            else->"other"
        }}")
        try {
            val binder=super.onBind(intent)
            CarBrowser.trace("Service bind result: ${if(binder!=null)"binder returned" else "no binder"}")
            return binder
        }finally{legacyBinding=wasLegacyBinding}
    }
    override fun onGetSession(controllerInfo:MediaSession.ControllerInfo):MediaLibrarySession? {
        if(destroyed)return null // Never hand out a released session during teardown.
        // The anonymous identity is generated by Media3 itself, not accepted
        // as a real controller, and only during the specific legacy bind phase.
        val probe=legacyBinding&&
            controllerInfo.packageName==MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME&&
            controllerInfo.controllerVersion==MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION&&
            controllerInfo.uid<0
        val accepted=probe||browser.allowed(controllerInfo)
        CarBrowser.trace("Service connection: ${controllerInfo.packageName}, uid=${controllerInfo.uid}, trusted=${controllerInfo.isTrusted}, legacy probe=$probe, accepted=$accepted")
        return if(accepted)session else null
    }
    private fun plan(rebuild:Boolean=false,reset:Boolean=false){
        if(destroyed||Downloads.isClearing){Downloads.setMetadataIdle(false);Lyrics.safety(null,false,false);return}
        val current=player.currentMediaItem?.mediaId
        Downloads.setMetadataIdle(current==null||(!player.playWhenReady&&player.playbackState!=Player.STATE_BUFFERING))
        val maxSeconds=Library.prefs().getInt("prefetch",900)
        val limit=Library.prefs().getInt("cacheMiB",512)*1048576L
        val ready=player.playbackState==Player.STATE_READY
        val position=player.currentPosition
        val now=android.os.SystemClock.elapsedRealtime()
        if(reset||spec?.current!=current||!ready||!player.isPlaying){
            advanced=false;startPosition=position;playingSince=0L;gate=PrefetchPolicy.Gate.STARTING
            Downloads.setPrefetchAllowed(false)
        }
        // isPlaying alone can become true just before the audio sink actually advances.
        // Observe progression over a short grace period, including after seek/resume.
        if(ready&&player.isPlaying){
            if(playingSince==0L)playingSince=now
            if(now-playingSince>=250L&&position>startPosition+50L)advanced=true
        }
        if(rebuild||spec?.current!=current||spec?.seconds!=maxSeconds||spec?.limit!=limit||spec==null){
            val next=mutableListOf<String>()
            if(current!=null&&maxSeconds>0){
                val timeline=player.currentTimeline;var i=player.currentMediaItemIndex;val visited=mutableSetOf(i)
                while(next.size<39){
                    i=timeline.getNextWindowIndex(i,if(player.repeatMode==Player.REPEAT_MODE_ONE)Player.REPEAT_MODE_OFF else player.repeatMode,player.shuffleModeEnabled)
                    if(i==C.INDEX_UNSET||!visited.add(i)||i>=player.mediaItemCount)break
                    next.add(player.getMediaItemAt(i).mediaId)
                }
            }
            spec=PlanSpec(current,next,maxSeconds,limit)
        }
        val buffered=(player.bufferedPosition-position).coerceAtLeast(0)
        val duration=player.duration
        val remaining=if(duration==C.TIME_UNSET||duration<0L)-1L else (duration-position).coerceAtLeast(0)
        val connected=Telegram.isReady()
        gate=PrefetchPolicy.decide(maxSeconds>0,current!=null&&connected,ready,player.isPlaying,advanced,gate==PrefetchPolicy.Gate.RUNNING,buffered,remaining)
        val trimSafe=PrefetchPolicy.decide(true,current!=null&&connected,ready,player.isPlaying,advanced,false,buffered,remaining)==PrefetchPolicy.Gate.RUNNING
        val request=PlanRequest(spec!!,gate,trimSafe)
        val changed=desired!=request
        if(changed)desired=request
        Downloads.setPrefetchAllowed(gate==PrefetchPolicy.Gate.RUNNING)
        Lyrics.safety(current,ready&&(!player.playWhenReady||trimSafe),gate==PrefetchPolicy.Gate.RUNNING)
        Diagnostics.prefetchGate(gate.name,buffered,maxSeconds)
        if(planning||(!changed&&now-lastWorkerAt<1000))return
        val snapshot=desired?:return
        planning=true;lastWorkerAt=now
        worker.execute{
            try{processPlan(snapshot)}
            catch(_:Exception){/* next tick retries; playback never waits for the planner */}
            finally{handler.post{if(!destroyed){planning=false;if(desired!==snapshot&&!Downloads.isClearing)plan()}}}
        }
    }
    private fun processPlan(request:PlanRequest){
        fun current()=desired===request&&!Downloads.isClearing
        fun safe()=current()&&request.gate==PrefetchPolicy.Gate.RUNNING
        if(!current())return
        val spec=request.spec
        // Cancellation is urgent. Do it before any SQL, cache scan or speculative download.
        if(!safe())Downloads.suspendPrefetch(spec.current,::current)
        Downloads.retireDemand(spec.current,::current)
        if(!current()||!Telegram.isReady())return
        if(workerSpec!=spec){
            val tracks=mutableListOf<Track>()
            val head=spec.current?.let{Library.track(it)}
            if(head!=null)tracks.add(head)
            var bytes=head?.size?:0L;var seconds=0
            if(head!=null)for(key in spec.next){
                if(!current()||seconds>=spec.seconds)break
                val t=Library.track(key)?:continue
                if(t.size>spec.limit-bytes)break
                tracks.add(t);bytes+=t.size;seconds+=t.duration.takeIf{it>0}?:240
            }
            if(!current())return
            plannedTracks=tracks;ids.clear();tracks.forEach{ids[it.key]=it.fileId};completed.clear();workerSpec=spec
        }
        fun publish(){
            if(!current())return
            val protected=ids.values.toSet()
            Downloads.protect(protected)
            Diagnostics.plan(protected,spec.current?.let{ids[it]}?:-1)
        }
        publish()
        if(current())Lyrics.plan(plannedTracks)
        if(safe()){
            val upcoming=plannedTracks.drop(1)
            Downloads.reconcilePrefetch(spec.current,upcoming.map{it.key}.toSet(),::safe)
            for(t in upcoming){
                if(!safe())break
                if(t.key in completed)continue
                val f=Downloads.prefetchNext(t,spec.current,::safe)?:break
                ids[t.key]=f.id;publish();Diagnostics.file(f)
                if(f.local.isDownloadingCompleted){completed.add(t.key);continue}
                break // Never launch the next speculative download until this one completes.
            }
        }
        val now=android.os.SystemClock.elapsedRealtime()
        if(request.trimSafe&&current()&&now-lastTrimAt>=20_000L){
            lastTrimAt=now
            Downloads.trim(spec.limit){current()&&request.trimSafe}
        }
    }
    override fun onTaskRemoved(rootIntent:Intent?){
        if(AudioOptions.continueOnTaskRemoval()&&!destroyed&&player.playWhenReady&&player.mediaItemCount>0&&
            player.playbackState!=Player.STATE_IDLE&&player.playbackState!=Player.STATE_ENDED){
            // Do not delegate active task removal to Media3's default policy.
            // Keep the existing foreground notification and session while playing/buffering.
            Diagnostics.event("Playback: task removed, keeping media session")
            return
        }
        Diagnostics.event("Playback: task removed, closing media session")
        // A watch, car or system controller may still be bound. Merely requesting
        // stopSelf is insufficient; explicitly release the media session/resources.
        try{closePlayback()}finally{
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }
    private fun closePlayback(){
        // onTaskRemoved can be followed by onDestroy. Only release once.
        if(destroyed)return
        destroyed=true
        desired=null
        handler.removeCallbacksAndMessages(null)
        if(active===this){
            active=null
            WatchPhone.playerChanged()
            WidgetHub.sessionClosed()
            Downloads.setMetadataIdle(false)
            Downloads.setPrefetchAllowed(false)
            Lyrics.safety(null,false,false)
        }
        CarBrowser.trace("Playback session closed");carControls.close();browser.close()
        // Freeze playback and record the actual position before releasing the player.
        // Closing AdvancedPlayback also cancels fades, timers and pending restores.
        player.pause()
        advancedPlayback.close();ledger.close()
        session.release();player.release()
        // The ledger queues its final write on this executor. Request the usual
        // throttled sync only after that write, without waiting on the UI thread.
        PersonalStore.worker.execute{PersonalSync.request()}
        // Run cleanup behind any in-flight planner work. Do not clear protection
        // or cancel transfers belonging to a newly opened playback service.
        worker.execute{
            if(active==null){
                Downloads.protect(emptySet())
                if(!Downloads.isClearing){
                    Downloads.suspendPrefetch(null){active==null}
                    Downloads.retireDemand(null){active==null}
                }
            }
        }
        worker.shutdown()
    }
    override fun onDestroy(){
        closePlayback()
        super.onDestroy()
    }
}
