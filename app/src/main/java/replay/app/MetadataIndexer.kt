package replay.app

import android.media.MediaMetadataRetriever
import android.os.SystemClock
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Local metadata enrichment is separate from looking up tracks and from prefetch.
 * Run only in the foreground on Wi-Fi with no playback demand; never fetch an
 * unlimited file for tags. The transfer slot is revoked before a playback request. */
internal object MetadataIndexer {
    private const val CAP=8L*1024*1024
    private const val FIRST=64L*1024
    private val worker=Executors.newSingleThreadScheduledExecutor()
    @Volatile private var foreground=false
    @Volatile private var held=false
    @Volatile private var status="idle"
    @Volatile private var progress="—"
    private var lastCount=0L
    private var scanned=0
    private var lastRefresh=0L
    private var refreshPending=false
    fun init(){worker.scheduleWithFixedDelay({runCatching{step()}},500,350,TimeUnit.MILLISECONDS)}
    fun foreground(on:Boolean){foreground=on;if(!on)worker.execute{if(!foreground)Downloads.revokeMetadata()}}
    fun holdForColdTest(){held=true;worker.execute{if(held)Downloads.revokeMetadata()}}
    fun resume(retry:Boolean=false){
        held=false
        if(retry)worker.execute{val a=Telegram.accountId;if(a!=0L)Library.retryMetadata(a);lastCount=0}
    }
    fun debug()="$status | $progress"
    private fun allowed(a:Long)=foreground&&!held&&a!=0L&&a==Telegram.accountId&&Telegram.isConnected()&&Telegram.isWifi()&&!Indexer.busy&&!Downloads.isClearing&&Downloads.metadataIdle()
    fun waitForIdle(){worker.submit(Runnable {}).get(15,TimeUnit.SECONDS)}
    private fun step(){
        val a=Telegram.accountId
        if(!allowed(a)){
            if(refreshPending){Indexer.changed();refreshPending=false}
            status=when{held->"paused for cold tests";!foreground->"background paused";!Telegram.isWifi()->"waiting for Wi-Fi";Indexer.busy->"waiting for library";else->"waiting for idle playback"}
            return
        }
        val now=SystemClock.elapsedRealtime()
        if(now-lastCount>=2000||lastCount==0L){progress=Library.metadataCounts(a);lastCount=now}
        val t=Library.metadataNext(a)?:run{status="idle / indexed";if(refreshPending){Indexer.changed();refreshPending=false};return}
        status="scanning"
        var ticket:Downloads.MetadataTicket?=null
        try{
            var f=Downloads.resolve(t)
            if(!allowed(a))return
            if(f.remote.uniqueId!=t.unique||Library.track(t.key)?.unique!=t.unique){Library.metadataMark(t,"RETRY",System.currentTimeMillis()+3600000);return}
            runCatching{ArtCache.migrate(t)}
            if(f.local.isDownloadingCompleted){
                if(MetadataExtractor.complete(t,f.local.path)){Library.metadataMark(t,"READY");refreshPending=true}
                else Library.metadataMark(t,"RETRY",System.currentTimeMillis()+3600000)
                return
            }
            val ceiling=minOf(CAP,t.size.takeIf{it>0}?:CAP)
            var wanted=minOf(FIRST,ceiling)
            while(allowed(a)){
                val prefix=if(f.local.downloadOffset==0L)f.local.downloadedPrefixSize else 0L
                if(f.local.isDownloadingCompleted){
                    if(MetadataExtractor.complete(t,f.local.path)){Library.metadataMark(t,"READY");refreshPending=true}
                    else Library.metadataMark(t,"RETRY",System.currentTimeMillis()+3600000)
                    return
                }
                if(prefix>=4&&!f.local.path.isNullOrBlank()){
                    val result=PrefixTags.scan(File(f.local.path),prefix)
                    when(result.state){
                        "READY"->{
                            MetadataExtractor.prefix(t,result,false);refreshPending=true
                            Diagnostics.event("Metadata index: prefix ready ($prefix bytes)")
                            return
                        }
                        "FALLBACK"->{Library.metadataMark(t,"DEFERRED");return}
                        else->{if(result.needed>ceiling){Library.metadataMark(t,"DEFERRED");return};wanted=maxOf(wanted,result.needed)}
                    }
                    if(prefix>=ceiling){Library.metadataMark(t,"DEFERRED");return}
                }
                val limit=minOf(ceiling,maxOf(wanted,prefix+1))
                if(limit<=prefix){Library.metadataMark(t,"DEFERRED");return}
                val owned=ticket
                val acquired=if(owned!=null){
                    if(!Downloads.extendMetadata(owned,t,f,limit){allowed(a)})return
                    owned
                }else Downloads.beginMetadata(t,f,limit){allowed(a)}?:run{
                    if(allowed(a))Library.metadataMark(t,"RETRY",System.currentTimeMillis()+60000)
                    return
                }
                ticket=acquired
                val deadline=SystemClock.elapsedRealtime()+15000L
                while(allowed(a)&&Downloads.ownsMetadata(acquired)){
                    Thread.sleep(400)
                    if(!allowed(a)||!Downloads.ownsMetadata(acquired))return
                    f=Telegram.call(TdApi.GetFile(f.id)){!allowed(a)||!Downloads.ownsMetadata(acquired)} as TdApi.File
                    if(f.remote.uniqueId!=t.unique)throw java.io.IOException("Metadata identity changed")
                    val downloaded=if(f.local.downloadOffset==0L)f.local.downloadedPrefixSize else 0L
                    if(f.local.isDownloadingCompleted||downloaded>=limit)break
                    if(SystemClock.elapsedRealtime()>=deadline)throw java.io.IOException("Metadata range timeout")
                }
                if(!Downloads.ownsMetadata(acquired))return
            }
        }catch(e:Exception){
            if(allowed(a)){Library.metadataMark(t,"RETRY",System.currentTimeMillis()+300000);Diagnostics.event("Metadata index: retry (${e.javaClass.simpleName})")}
        }finally{
            ticket?.let{Downloads.releaseMetadata(it)}
            val now=SystemClock.elapsedRealtime()
            if(refreshPending&&now-lastRefresh>=1000){Indexer.changed();lastRefresh=now;refreshPending=false}
            if(allowed(a)&&++scanned%24==0){
                runCatching{Downloads.trim(Library.prefs().getInt("cacheMiB",512)*1048576L){allowed(a)}}
            }
        }
    }
}

internal object MetadataExtractor {
    fun prefix(t:Track,result:PrefixTags.Result,notify:Boolean=true){
        if(t.account!=Telegram.accountId||Library.track(t.key)?.unique!=t.unique)return
        Library.updateTags(t,result.title,result.artist,result.album,result.duration,null,result.genre)
        result.art?.let{runCatching{ArtCache.store(t,it)}}
        val fresh=Library.track(t.key)
        if(fresh!=null&&fresh.unique==t.unique)Lyrics.acceptEmbedded(fresh,result.lyrics,"prefix")
        Library.metadataMark(t,"READY")
        if(notify)Indexer.changed()
    }
    fun complete(t:Track,path:String):Boolean{
        if(t.account!=Telegram.accountId||Library.track(t.key)?.unique!=t.unique||path.isBlank())return false
        val file=File(path)
        val native=PrefixTags.scan(file,file.length()).takeIf{it.state=="READY"}
        if(native!=null)prefix(t,native,false)
        val r=MediaMetadataRetriever()
        return try{
            r.setDataSource(path)
            fun tag(value:String?,key:Int)=value?.takeIf{it.isNotBlank()}?:r.extractMetadata(key)
            Library.updateTags(t,tag(native?.title,MediaMetadataRetriever.METADATA_KEY_TITLE),tag(native?.artist,MediaMetadataRetriever.METADATA_KEY_ARTIST),tag(native?.album,MediaMetadataRetriever.METADATA_KEY_ALBUM),native?.duration?.takeIf{it>0}?:((r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0)/1000).toInt(),null,tag(native?.genre,MediaMetadataRetriever.METADATA_KEY_GENRE))
            if(native?.art==null)r.embeddedPicture?.let{art->runCatching{ArtCache.store(t,art)}}
            true
        }catch(_:Exception){native!=null}
        finally{
            runCatching{r.release()}
            runCatching{Lyrics.inspect(Library.track(t.key)?.takeIf{it.unique==t.unique}?:t,path)}
        }
    }
}
