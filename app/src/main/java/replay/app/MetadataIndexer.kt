package replay.app

import android.media.MediaMetadataRetriever
import android.os.SystemClock
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Idle-only metadata enrichment: give each selected file a bounded, revocable
 * TDLib transfer slot. Publish text as soon as verified and finish larger art
 * or other metadata after the first pass. The coordinator never reads audio. */
internal object MetadataIndexer {
    private const val FALLBACK_MS=1500L
    private const val STALL_MS=15000L
    private const val RANGE_MAX_MS=60000L
    private const val TRIM_BYTES=64L*1024*1024
    private val coordinator=Executors.newSingleThreadScheduledExecutor()
    private val workers=Executors.newFixedThreadPool(MetadataPolicy.SLOTS)
    private val maintenance=Executors.newSingleThreadExecutor()
    private val monitor=java.lang.Object()
    private val active=linkedMapOf<String,Library.MetadataCandidate>()
    private var maintaining=false
    private val kickPending=AtomicBoolean(false)
    private val refreshPending=AtomicBoolean(false)
    private val bytesSinceTrim=java.util.concurrent.ConcurrentHashMap<Long,AtomicLong>()
    private fun growthFor(account:Long)=bytesSinceTrim.computeIfAbsent(account){AtomicLong()}
    private val observedBytes=AtomicLong()
    private val requests=AtomicLong()
    private val eventWakes=AtomicLong()
    private val fallbackQueries=AtomicLong()
    private val completed=AtomicLong()
    private val deferred=AtomicLong()
    private val partial=AtomicLong()
    private val retries=AtomicLong()
    private val benchmarkStart=AtomicLong()
    private val benchmarkIdle=AtomicLong()
    @Volatile private var foreground=false
    @Volatile private var held=false
    @Volatile private var status="idle"
    @Volatile private var progress="—"
    @Volatile private var runningCount=0
    @Volatile private var nextDispatchAt=0L
    @Volatile private var lastCount=0L
    private var lastRefresh=0L
    private var lastTrim=0L
    fun init(){coordinator.scheduleWithFixedDelay({runCatching{pump()}},100,250,TimeUnit.MILLISECONDS)}
    fun mobileAllowed()=Library.prefs().getBoolean("metadataMobile",false)
    fun setMobileAllowed(on:Boolean){Library.prefs().edit().putBoolean("metadataMobile",on).apply();gateChanged()}
    fun foreground(on:Boolean){foreground=on;gateChanged()}
    fun holdForColdTest(){held=true;gateChanged()}
    fun resume(retry:Boolean=false){
        held=false
        if(retry)coordinator.execute{val a=Telegram.accountId;if(a!=0L)Library.retryMetadata(a);lastCount=0;nextDispatchAt=0;pump()}
        gateChanged()
    }
    fun gateChanged(){
        nextDispatchAt=0
        if(kickPending.compareAndSet(false,true))coordinator.execute{
            kickPending.set(false);runCatching{pump()}
        }
    }
    fun rangeRequested(){requests.incrementAndGet()}
    fun resetDiagnostics(){
        for(c in listOf(requests,eventWakes,fallbackQueries,observedBytes,completed,partial,deferred,retries,benchmarkStart,benchmarkIdle))c.set(0)
        progress="—";lastCount=0
    }
    fun benchmarkDebug():String{
        val start=benchmarkStart.get()
        if(start==0L)return "Metadata benchmark: waiting for first dispatch"
        val idle=benchmarkIdle.get()
        val elapsed=((if(idle>0)idle else SystemClock.elapsedRealtime())-start).coerceAtLeast(1L)
        val rate=completed.get()*60000.0/elapsed
        return "Metadata benchmark: ${elapsed/1000}s wall | ${String.format(java.util.Locale.US,"%.1f",rate)} completed/min | "+(if(idle>0)"last idle (may have retries)" else "running / waiting")
    }
    fun debug()="$status | $progress | active $runningCount/${MetadataPolicy.SLOTS} | "+(if(mobileAllowed())"Wi-Fi + mobile" else "Wi-Fi only")
    fun transferDebug()="Metadata transfers: requests ${requests.get()} | event wakes ${eventWakes.get()} | fallback queries ${fallbackQueries.get()} | observed ${String.format(java.util.Locale.US,"%.2f",observedBytes.get()/1048576.0)} MiB | completed ${completed.get()} / text-first ${partial.get()} / deferred ${deferred.get()} / retries ${retries.get()}"
    private fun networkAllowed()=MetadataPolicy.networkAllowed(Telegram.isWifi(),Telegram.isMobile(),mobileAllowed())
    private fun allowed(a:Long)=foreground&&!held&&a!=0L&&a==Telegram.accountId&&Telegram.isConnected()&&networkAllowed()&&!Indexer.busy&&!Downloads.isClearing&&Downloads.metadataIdle()

    fun waitForIdle(){
        // The caller has already gated new work (cold-test hold / cache clearing).
        Downloads.revokeMetadata()
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15)
        synchronized(monitor){
            while(active.isNotEmpty()||maintaining){
                val remaining=deadline-System.nanoTime()
                if(remaining<=0)throw IOException("Metadata readers are still active; try again")
                TimeUnit.NANOSECONDS.timedWait(monitor,remaining)
            }
        }
    }
    private fun notifyLibrary(now:Long,force:Boolean=false){
        if((force||now-lastRefresh>=750L)&&refreshPending.compareAndSet(true,false)){
            lastRefresh=now;Indexer.changed()
        }
    }
    private fun pump(){
        val a=Telegram.accountId
        val now=SystemClock.elapsedRealtime()
        if(!allowed(a)){
            if(Downloads.hasMetadata())Downloads.revokeMetadata()
            notifyLibrary(now,true)
            status=when{held->"paused for cold tests";!foreground->"background paused";!networkAllowed()->"waiting for allowed network";!Telegram.isConnected()->"waiting for Telegram";Indexer.busy->"waiting for library";else->"waiting for idle playback"}
            return
        }
        notifyLibrary(now)
        if(now-lastCount>=2000||lastCount==0L){progress=Library.metadataCounts(a);lastCount=now}
        val snapshot=synchronized(monitor){if(maintaining)null else active.values.toList()}?:return
        // Drain the at most four readers before doing cache maintenance. Scan known
        // cache IDs only after substantial observed growth, not every 24 songs.
        val growth=growthFor(a).get()
        val trimDue=growth>=TRIM_BYTES&&(now-lastTrim>=20000L||(growth>=TRIM_BYTES*2&&now-lastTrim>=5000L))
        if(trimDue){
            status="cache maintenance"
            if(snapshot.isEmpty())startMaintenance(a)
            return
        }
        if(snapshot.size>=MetadataPolicy.SLOTS||now<nextDispatchAt)return
        val excluded=snapshot.filter{it.track.account==a}.mapTo(hashSetOf()){it.track.unique}
        val candidates=Library.metadataCandidates(a,excluded,MetadataPolicy.SLOTS-snapshot.size)
        if(candidates.isEmpty()){
            nextDispatchAt=now+3000L
            if(snapshot.isEmpty()){
                notifyLibrary(now,true)
                if(growth>0&&now-lastTrim>=20000L){startMaintenance(a);return}
                status="idle / no eligible tracks"
                if(benchmarkStart.get()>0)benchmarkIdle.compareAndSet(0,now)
            }
            return
        }
        status="scanning"
        benchmarkStart.compareAndSet(0,now);benchmarkIdle.set(0)
        for(candidate in candidates){
            val t=candidate.track
            val accepted=synchronized(monitor){
                if(!allowed(a)||maintaining||active.size>=MetadataPolicy.SLOTS||active.containsKey(t.key)||active.values.any{it.track.account==a&&it.track.unique==t.unique})false
                else{active[t.key]=candidate;runningCount=active.size;true}
            }
            if(!accepted)continue
            workers.execute{
                try{scan(candidate)}
                finally{
                    synchronized(monitor){active.remove(t.key);runningCount=active.size;monitor.notifyAll()}
                    gateChanged()
                }
            }
        }
    }
    private fun startMaintenance(a:Long){
        val accepted=synchronized(monitor){
            if(!allowed(a)||active.isNotEmpty()||maintaining)false else{maintaining=true;true}
        }
        if(!accepted)return
        val bytes=growthFor(a).getAndSet(0)
        lastTrim=SystemClock.elapsedRealtime()
        maintenance.execute{
            var finished=false
            try{
                if(allowed(a)){Downloads.trim(Library.prefs().getInt("cacheMiB",512)*1048576L){allowed(a)};finished=allowed(a)}
            }finally{
                if(!finished)growthFor(a).addAndGet(bytes)
                synchronized(monitor){maintaining=false;monitor.notifyAll()}
                gateChanged()
            }
        }
    }
    private fun prefixLength(f:TdApi.File)=if(f.local.downloadOffset==0L)f.local.downloadedPrefixSize else 0L
    private fun awaitRange(a:Long,ticket:Downloads.MetadataTicket,limit:Long):TdApi.File?{
        val hardDeadline=SystemClock.elapsedRealtime()+RANGE_MAX_MS
        var stallDeadline=SystemClock.elapsedRealtime()+STALL_MS
        var seenPrefix=-1L
        var state=ticket.events.snapshot()
        while(allowed(a)&&Downloads.ownsMetadata(ticket)&&!state.cancelled){
            state.error?.let{throw IOException("Metadata range: $it")}
            val f=state.value
            if(f.local.isDownloadingCompleted||prefixLength(f)>=limit)return f
            val now=SystemClock.elapsedRealtime()
            if(prefixLength(f)>seenPrefix){seenPrefix=prefixLength(f);stallDeadline=now+STALL_MS}
            val remaining=minOf(hardDeadline,stallDeadline)-now
            if(remaining<=0)throw IOException("Metadata range timeout")
            val next=ticket.events.awaitChange(state.generation,minOf(FALLBACK_MS,remaining))
            if(!allowed(a)||!Downloads.ownsMetadata(ticket)||next.cancelled)return null
            if(next.generation!=state.generation){eventWakes.incrementAndGet();state=next;continue}
            // If TDLib does not emit a notification, verify the current state once.
            // No fixed polling or GetFile call for each incoming chunk.
            fallbackQueries.incrementAndGet()
            val fresh=Telegram.call(TdApi.GetFile(ticket.id)){!allowed(a)||!Downloads.ownsMetadata(ticket)} as TdApi.File
            if(fresh.remote.uniqueId!=ticket.unique)throw IOException("Metadata identity changed")
            ticket.offer(fresh);state=ticket.events.snapshot()
        }
        return null
    }
    private fun scan(candidate:Library.MetadataCandidate){
        val t=candidate.track;val a=t.account
        var ticket:Downloads.MetadataTicket?=null
        var initialBytes=0L
        var latest:TdApi.File?=null
        fun eligible()=allowed(a)&&Library.isSelected(a,t.chat,t.topic)
        fun retry(delay:Long){
            Library.metadataMark(t,if(candidate.finishing)"PARTIAL" else "RETRY",System.currentTimeMillis()+delay)
            retries.incrementAndGet()
        }
        fun finish(f:TdApi.File){
            if(!eligible())return
            if(MetadataExtractor.complete(t,f.local.path)){Library.metadataMark(t,"READY");completed.incrementAndGet();refreshPending.set(true)}
            else retry(3600000)
        }
        fun defer(){Library.metadataMark(t,"DEFERRED");deferred.incrementAndGet()}
        try{
            if(!eligible())return
            var f=Downloads.resolve(t){!allowed(a)}
            latest=f;initialBytes=f.local.downloadedSize
            if(!eligible())return
            if(f.remote.uniqueId!=t.unique||Library.track(t.key)?.unique!=t.unique){retry(3600000);return}
            runCatching{ArtCache.migrate(t)}
            val ceiling=minOf(MetadataPolicy.CAP,t.size.takeIf{it>0}?:MetadataPolicy.CAP)
            while(eligible()){
                if(f.local.isDownloadingCompleted){finish(f);return}
                val prefix=prefixLength(f)
                var needed=minOf(MetadataPolicy.FIRST,ceiling)
                if(prefix>=4&&!f.local.path.isNullOrBlank()){
                    val result=PrefixTags.scan(File(f.local.path),prefix)
                    when(result.state){
                        "READY"->{
                            MetadataExtractor.prefix(t,result,false);completed.incrementAndGet();refreshPending.set(true)
                            return
                        }
                        "FALLBACK"->{defer();return}
                        else->{
                            if(MetadataExtractor.publishText(t,result))refreshPending.set(true)
                            needed=result.needed
                            if(needed>ceiling||prefix>=ceiling){defer();return}
                            // A complete, verified album field lets the song enter its
                            // collection now. Prioritize unexamined songs over art tails.
                            if(MetadataPolicy.deferRemainder(candidate.finishing,result.album)){
                                Library.metadataMark(t,"PARTIAL");partial.incrementAndGet();return
                            }
                        }
                    }
                }
                val limit=MetadataPolicy.nextLimit(prefix,needed,ceiling)
                if(limit<=prefix){defer();return}
                val owned=ticket
                val acquired=if(owned!=null){
                    if(!Downloads.extendMetadata(owned,t,f,limit){allowed(a)})return
                    owned
                }else Downloads.beginMetadata(t,f,limit,MetadataPolicy.SLOTS){allowed(a)}?:run{
                    if(eligible())retry(15000)
                    return
                }
                ticket=acquired
                f=awaitRange(a,acquired,limit)?:return
                latest=f
            }
        }catch(e:Exception){
            if(eligible()){
                retry(60000)
                Diagnostics.event("Metadata index: retry (${e.javaClass.simpleName})")
            }
        }finally{
            ticket?.let{
                val f=it.events.snapshot().value
                val observed=(maxOf(f.local.downloadedSize,latest?.local?.downloadedSize?:0L)-initialBytes).coerceAtLeast(0)
                if(observed>0){observedBytes.addAndGet(observed);growthFor(a).addAndGet(observed)}
                Downloads.releaseMetadata(it)
            }
        }
    }
}

internal object MetadataExtractor {
    /** Publish only complete, verified text fields. Do not mark the file READY,
     * store a partial cover, or assert that embedded lyrics are absent. */
    fun publishText(t:Track,result:PrefixTags.Result):Boolean{
        val fresh=Library.track(t.key)?.takeIf{it.unique==t.unique&&it.account==Telegram.accountId}?:return false
        // Gain values from complete frames/comments are safe before artwork arrives.
        if(result.gain.present()&&Library.gain(t)==null)Library.putGain(t,result.gain)
        fun changed(value:String,old:String)=value.isNotBlank()&&value!=old
        if(!changed(result.title,fresh.title)&&!changed(result.artist,fresh.artist)&&!changed(result.album,fresh.album)&&!changed(result.albumArtist,fresh.albumArtist)&&!changed(result.genre,fresh.genre)&&(result.duration<=0||result.duration==fresh.duration))return false
        Library.updateTags(t,result.title,result.artist,result.album,result.duration,null,result.genre,result.albumArtist)
        return true
    }
    fun prefix(t:Track,result:PrefixTags.Result,notify:Boolean=true){
        if(t.account!=Telegram.accountId||Library.track(t.key)?.unique!=t.unique)return
        Library.updateTags(t,result.title,result.artist,result.album,result.duration,null,result.genre,result.albumArtist)
        Library.putGain(t,result.gain)
        result.art?.let{runCatching{ArtCache.store(t,it)}}
        val fresh=Library.track(t.key)
        if(fresh!=null&&fresh.unique==t.unique)Lyrics.acceptEmbedded(fresh,result.lyrics,"prefix")
        Library.metadataMark(t,"READY")
        if(notify)Indexer.changed()
    }
    fun complete(t:Track,path:String):Boolean{
        if(t.account!=Telegram.accountId||Library.track(t.key)?.unique!=t.unique||path.isBlank())return false
        if(Library.catalogUsable(t))return true
        val file=File(path)
        val native=PrefixTags.scan(file,file.length()).takeIf{it.state=="READY"}
        if(native!=null)prefix(t,native,false)
        val r=MediaMetadataRetriever()
        return try{
            r.setDataSource(path)
            fun tag(value:String?,key:Int)=value?.takeIf{it.isNotBlank()}?:r.extractMetadata(key)
            Library.updateTags(t,tag(native?.title,MediaMetadataRetriever.METADATA_KEY_TITLE),tag(native?.artist,MediaMetadataRetriever.METADATA_KEY_ARTIST),tag(native?.album,MediaMetadataRetriever.METADATA_KEY_ALBUM),native?.duration?.takeIf{it>0}?:((r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0)/1000).toInt(),null,tag(native?.genre,MediaMetadataRetriever.METADATA_KEY_GENRE),tag(native?.albumArtist,MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST))
            if(native?.art==null)r.embeddedPicture?.let{art->runCatching{ArtCache.store(t,art)}}
            true
        }catch(_:Exception){native!=null}
        finally{
            runCatching{r.release()}
            runCatching{Lyrics.inspect(Library.track(t.key)?.takeIf{it.unique==t.unique}?:t,path)}
        }
    }
}
