package replay.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.widget.ScrollView
import android.widget.TextView
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.DecoderReuseEvaluation
import org.drinkless.tdlib.TdApi
import java.util.ArrayDeque
import java.util.Locale

/** Opt-in, bounded in-memory telemetry. Reports the original audio filename (not its local path); never records credentials or URLs. */
@UnstableApi
object Diagnostics {
    @Volatile var enabled=false; private set
    private val lock=Any()
    private val events=ArrayDeque<String>()
    private val samples=mutableMapOf<String,ArrayDeque<Long>>()
    private val files=mutableMapOf<Int,FileState>()
    private var planned=emptySet<Int>()
    private var currentId=-1
    private var currentSize=0L
    private var cacheBytes:Long?=null
    private var cacheCount:Int?=null
    private var plannedCurrent=-1;private var completeOpens=0;private var partialOpens=0;private var coldOpens=0
    private var searchMs:Long?=null;private var searchCount:Int?=null
    private var trackStart=0L;private var seekStart=0L;private var bufferStart=0L
    private var hadOutput=false;private var rebuffer=0;private var underruns=0
    private var lastPlayerError="—"
    private var decoder="—";private var format="—";private var network="—";private var playerState="—"
    private var reads=0L;private var bytes=0L;private var waits=0L;private var waitMs=0L;private var seekReads=0L
    private var firstByte:Long?=null;private var requestMs:Long?=null;private var resolveMs:Long?=null
    private var openMs:Long?=null;private var cacheKind="—";private var lastReady:Long?=null;private var lastOutput:Long?=null;private var lastSeek:Long?=null
    private var lastCpuAt=0L;private var lastCpu=0L
    private var originalName="—";private var originalFormat="—";private var sourceKey=""
    private var sourceDetail="—"
    private var resolvedCache="—";private var initialCache="—";private var initialFirst:Long?=null;private var openingCount=0
    private var diskReads=0L;private var diskBytes=0L;private var diskSeeks=0L
    private var indexSummary="—"
    private var waitMode="—";private var waitQueries=0L;private var eventWakes=0L;private var fallbackWakes=0L;private var pollWakes=0L;private var waitSafetyQueries=0L;private var waitEventsUsed=0L;private var waitEventsRejected=0L
    private var prefetchGate="—";private var prefetchBufferMs=0L;private var prefetchTarget=0
    private var prefetchStarts=0;private var prefetchSuspends=0;private var prefetchCancelFailures=0
    private data class FileState(val size:Long,val downloaded:Long,val prefix:Long,val offset:Long,val complete:Boolean,val at:Long,val speed:Double)
    fun now()=SystemClock.elapsedRealtime()
    fun init(context:Context){enabled=context.getSharedPreferences("diagnostics",Context.MODE_PRIVATE).getBoolean("enabled",false);if(enabled)synchronized(lock){lastCpuAt=now();lastCpu=Process.getElapsedCpuTime()}}
    fun toggle(context:Context,on:Boolean){synchronized(lock){resetLocked();enabled=on};context.getSharedPreferences("diagnostics",Context.MODE_PRIVATE).edit().putBoolean("enabled",on).apply()}
    fun reset(){synchronized(lock){resetLocked()};Lyrics.resetDiagnostics();MetadataIndexer.resetDiagnostics();PlaybackService.resetAudioDiagnostics()}
    private fun resetLocked(){events.clear();samples.clear();files.clear();planned=emptySet();currentId=-1;currentSize=0;cacheBytes=null;cacheCount=null;plannedCurrent=-1;completeOpens=0;partialOpens=0;coldOpens=0;searchMs=null;searchCount=null;trackStart=0;seekStart=0;bufferStart=0;hadOutput=false;rebuffer=0;underruns=0;lastPlayerError="—";decoder="—";format="—";network="—";playerState="—";reads=0;bytes=0;waits=0;waitMs=0;seekReads=0;firstByte=null;requestMs=null;resolveMs=null;openMs=null;cacheKind="—";lastReady=null;lastOutput=null;lastSeek=null;lastCpuAt=now();lastCpu=Process.getElapsedCpuTime();originalName="—";originalFormat="—";sourceDetail="—";sourceKey="";resolvedCache="—";initialCache="—";initialFirst=null;openingCount=0;diskReads=0;diskBytes=0;diskSeeks=0;indexSummary="—";waitMode="—";waitQueries=0;eventWakes=0;fallbackWakes=0;pollWakes=0;waitSafetyQueries=0;waitEventsUsed=0;waitEventsRejected=0;prefetchGate="—";prefetchBufferMs=0;prefetchTarget=0;prefetchStarts=0;prefetchSuspends=0;prefetchCancelFailures=0}
    private fun eventLocked(message:String){if(events.size>=300)events.removeFirst();events.addLast("${now()} ms | $message")}
    fun event(message:String){if(enabled)synchronized(lock){if(enabled)eventLocked(message)}}
    private fun sampleLocked(name:String,ms:Long){if(ms<0)return;val q=samples.getOrPut(name){ArrayDeque()};if(q.size>=256)q.removeFirst();q.addLast(ms)}
    fun timing(name:String,ms:Long){if(enabled)synchronized(lock){if(enabled){sampleLocked(name,ms);eventLocked("$name: $ms ms")}}}
    fun track(key:String){if(enabled)synchronized(lock){if(!enabled)return;trackStart=now();seekStart=0;bufferStart=0;hadOutput=false;decoder="—";format="—";lastReady=null;lastOutput=null;lastSeek=null;if(sourceKey!=key){sourceKey=key;originalName="—";originalFormat="—";sourceDetail="—";initialCache="—";initialFirst=null;openingCount=0};eventLocked("Media item transition")}}
    fun sourceBegin(t:Track){if(enabled)synchronized(lock){if(enabled){if(sourceKey!=t.key){sourceKey=t.key;initialCache="—";initialFirst=null;openingCount=0};originalName=t.name.substringAfterLast('/').substringAfterLast('\\');originalFormat=t.formatLabel;sourceDetail=mib(t.size)+" / "+(if(t.duration>0&&t.size>0)"~${(t.size*8.0/t.duration/1000).toInt()} kbps (file average)" else "bitrate unknown");resolvedCache="—";requestMs=null;resolveMs=null;openMs=null;firstByte=null;cacheKind="—"}}}
    fun search(ms:Long,count:Int){if(enabled)synchronized(lock){if(enabled){searchMs=ms;searchCount=count;sampleLocked("Library query",ms)}}}
    fun cacheAtResolve(f:TdApi.File){if(enabled)synchronized(lock){if(enabled)resolvedCache=when{f.local.isDownloadingCompleted->"complete";f.local.downloadedSize>0->"partial";else->"cold"}}}
    fun resolved(ms:Long){if(enabled)synchronized(lock){if(enabled){resolveMs=ms;sampleLocked("Resolve",ms);eventLocked("File resolved: $ms ms")}}}
    fun requested(ms:Long){if(enabled)synchronized(lock){if(enabled){requestMs=ms;sampleLocked("TDLib download request",ms);eventLocked("TDLib download request: $ms ms")}}}
    fun opened(f:TdApi.File,ms:Long,position:Long){if(enabled)synchronized(lock){if(!enabled)return;currentId=f.id;currentSize=f.size;openMs=ms;firstByte=null;cacheKind=when{f.local.isDownloadingCompleted->"complete";f.local.downloadedPrefixSize>0->"partial";else->"cold"};openingCount++;if(openingCount==1)initialCache=if(resolvedCache!="—")resolvedCache else cacheKind;when(cacheKind){"complete"->completeOpens++;"partial"->partialOpens++;else->coldOpens++};fileLocked(f);sampleLocked("Source open request total",ms);if(position>0)seekReads++;eventLocked("Source open: $cacheKind, total $ms ms, offset $position")}}
    fun first(id:Int,ms:Long){if(enabled)synchronized(lock){if(enabled){if(id==currentId){firstByte=ms;if(openingCount==1&&initialFirst==null)initialFirst=ms};sampleLocked("Open to first byte",ms);eventLocked("First source byte: $ms ms")}}}
    fun read(n:Int){if(enabled)synchronized(lock){if(enabled){reads++;bytes+=n}}}
    fun physicalRead(n:Int){if(enabled)synchronized(lock){if(enabled){diskReads++;diskBytes+=n}}}
    fun physicalSeek(){if(enabled)synchronized(lock){if(enabled)diskSeeks++}}
    fun indexFinished(ok:Boolean,pages:Int,tracks:Int,ms:Long){if(enabled)synchronized(lock){if(enabled){indexSummary="${if(ok)"complete" else "paused"} / $pages pages / $tracks audio rows / $ms ms";sampleLocked("Library sync",ms);eventLocked("Index $indexSummary")}}}
    fun waitMode(eventDriven:Boolean){if(enabled)synchronized(lock){if(enabled)waitMode=if(eventDriven)"events + fallback" else "polling"}}
    fun waitQuery(reason:String){if(enabled)synchronized(lock){if(enabled){waitQueries++;if(reason=="safety")waitSafetyQueries++}}}
    fun waitEventUsed(){if(enabled)synchronized(lock){if(enabled)waitEventsUsed++}}
    fun waitEventRejected(){if(enabled)synchronized(lock){if(enabled)waitEventsRejected++}}
    fun waitWake(kind:String){if(enabled)synchronized(lock){if(enabled)when(kind){"event"->eventWakes++;"fallback"->fallbackWakes++;"poll"->pollWakes++;else->Unit}}}
    fun waited(ms:Long){if(enabled)synchronized(lock){if(enabled){waits++;waitMs+=ms;sampleLocked("Data wait",ms);if(ms>=100)eventLocked("Data wait: $ms ms")}}}
    private fun fileLocked(f:TdApi.File){val t=now();val old=files[f.id];val n=f.local.downloadedSize;val dt=if(old==null)0 else t-old.at;val speed=if(old!=null&&dt>=100&&n>=old.downloaded)(n-old.downloaded)*1000.0/dt else old?.speed?:0.0;files[f.id]=FileState(f.size,n,f.local.downloadedPrefixSize,f.local.downloadOffset,f.local.isDownloadingCompleted,t,speed)}
    fun file(f:TdApi.File){if(enabled)synchronized(lock){if(enabled&&(f.id==currentId||f.id in planned))fileLocked(f)}}
    fun plan(ids:Set<Int>,current:Int){if(enabled)synchronized(lock){if(enabled&&(ids!=planned||current!=plannedCurrent)){planned=ids;plannedCurrent=current;files.keys.retainAll(ids+currentId);eventLocked("Prefetch plan: ${ids.size} files including current")}}}
    fun prefetchGate(state:String,bufferedMs:Long,target:Int){if(enabled)synchronized(lock){
        if(!enabled)return
        if(prefetchGate!=state||prefetchTarget!=target)eventLocked("Adaptive prefetch: $state, buffer $bufferedMs ms, target ${target/60} min")
        prefetchGate=state;prefetchBufferMs=bufferedMs;prefetchTarget=target
    }}
    fun prefetchTransfer(action:String){if(enabled)synchronized(lock){
        if(!enabled)return
        when(action){
            "started"->prefetchStarts++
            "suspended"->prefetchSuspends++
            "cancel pending"->prefetchCancelFailures++
        }
        eventLocked("Adaptive prefetch transfer: $action")
    }}
    @Volatile private var layoutSummary="—"
    fun layout(summary:String){if(layoutSummary!=summary){layoutSummary=summary;event("Layout: $summary")}}
    @Volatile private var recordingSummary="—"
    fun recordings(summary:String){recordingSummary=summary}
    fun cache(bytes:Long,count:Int){if(enabled)synchronized(lock){if(enabled){cacheBytes=bytes;cacheCount=count}}}
    fun network(state:String){if(enabled)synchronized(lock){if(enabled&&network!=state){network=state;eventLocked("TDLib connection: $state")}}}
    fun attach(player:ExoPlayer){
        player.addListener(object:Player.Listener{
            override fun onMediaItemTransition(mediaItem:androidx.media3.common.MediaItem?,reason:Int){if(mediaItem!=null)track(mediaItem.mediaId)}
            override fun onPlaybackStateChanged(state:Int){if(!enabled)return;synchronized(lock){if(!enabled)return;playerState=when(state){Player.STATE_IDLE->"IDLE";Player.STATE_BUFFERING->"BUFFERING";Player.STATE_READY->"READY";Player.STATE_ENDED->"ENDED";else->"$state"};eventLocked("Player $playerState");val t=now();if(state==Player.STATE_BUFFERING){if(bufferStart==0L){bufferStart=t;if(hadOutput&&seekStart==0L)rebuffer++}}else if(state==Player.STATE_READY){if(bufferStart!=0L){sampleLocked("Buffering",t-bufferStart);bufferStart=0};if(trackStart!=0L&&lastReady==null){lastReady=t-trackStart;sampleLocked("Transition to ready",lastReady!!)};if(seekStart!=0L){lastSeek=t-seekStart;sampleLocked("Seek to ready",lastSeek!!);eventLocked("Seek ready: $lastSeek ms");seekStart=0}}else bufferStart=0}}
            override fun onPositionDiscontinuity(oldPosition:Player.PositionInfo,newPosition:Player.PositionInfo,reason:Int){if(enabled&&reason==Player.DISCONTINUITY_REASON_SEEK)synchronized(lock){if(enabled){seekStart=now();eventLocked("Seek: ${oldPosition.positionMs} -> ${newPosition.positionMs} ms");if(player.playbackState==Player.STATE_READY){eventLocked("Seek remained ready (output latency not measured)");seekStart=0}}}}
            override fun onPlayerError(error:androidx.media3.common.PlaybackException){
                if(!enabled)return
                synchronized(lock){
                    if(!enabled)return
                    // Bounded exception types and code locations only: do not expose
                    // exception messages, which may contain a private path or URL.
                    val chain=generateSequence<Throwable>(error){it.cause}.take(5).toList()
                    val cause=chain.last()
                    val frames=cause.stackTrace.take(4).joinToString(" <- "){"${it.className}.${it.methodName}:${it.lineNumber}"}
                    lastPlayerError="${error.errorCode} (${error.errorCodeName}) | ${chain.joinToString(" -> "){it.javaClass.simpleName}} | $frames"
                    eventLocked("Player error: $lastPlayerError")
                }
            }
        })
        player.addAnalyticsListener(object:AnalyticsListener{
            override fun onAudioDecoderInitialized(eventTime:AnalyticsListener.EventTime,decoderName:String,initializedTimestampMs:Long,initializationDurationMs:Long){if(enabled)synchronized(lock){if(enabled){decoder=decoderName;sampleLocked("Decoder init",initializationDurationMs);eventLocked("Decoder $decoderName: $initializationDurationMs ms")}}}
            override fun onAudioInputFormatChanged(eventTime:AnalyticsListener.EventTime,format:Format,decoderReuseEvaluation:DecoderReuseEvaluation?){if(enabled)synchronized(lock){if(enabled){Diagnostics.format="${format.sampleMimeType?:"—"} / ${format.sampleRate} Hz / ${format.channelCount} ch / ${if(format.bitrate>0)"${format.bitrate/1000} kbps" else "bitrate unknown"}";eventLocked("Audio format ${Diagnostics.format}")}}}
            override fun onAudioPositionAdvancing(eventTime:AnalyticsListener.EventTime,playoutStartSystemTimeMs:Long){if(enabled)synchronized(lock){if(enabled){if(!hadOutput&&trackStart!=0L){lastOutput=now()-trackStart;sampleLocked("Transition to audio advancing",lastOutput!!)};hadOutput=true;eventLocked("Audio position advancing")}}}
            override fun onAudioUnderrun(eventTime:AnalyticsListener.EventTime,bufferSize:Int,bufferSizeMs:Long,elapsedSinceLastFeedMs:Long){if(enabled)synchronized(lock){if(enabled){underruns++;eventLocked("Audio underrun: buffer ${bufferSizeMs} ms, last feed ${elapsedSinceLastFeedMs} ms")}}}
        })
    }
    private fun mib(n:Long)=String.format(Locale.US,"%.2f MiB",n/1048576.0)
    private fun ms(n:Long?)=n?.let{"$it ms"}?:"—"
    fun snapshot(p:Player?,withEvents:Boolean=false):String {
        val buffered=p?.let{(it.bufferedPosition-it.currentPosition).coerceAtLeast(0)}?:0L
        val mem=Debug.getPss()/1024.0;val cpu=Process.getElapsedCpuTime();val at=now()
        return synchronized(lock){
            val usage=if(lastCpuAt>0&&at>lastCpuAt)100.0*(cpu-lastCpu)/(at-lastCpuAt) else null;lastCpuAt=at;lastCpu=cpu
            val f=files[currentId];val next=planned-plannedCurrent;val ready=next.count{files[it]?.complete==true}
            buildString{
                appendLine("REPLAY ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) | DBG")
                appendLine("Layout: $layoutSummary")
                appendLine(WidgetHub.debug())
                appendLine("Quality: ${RecordingCatalog.label()} | $recordingSummary")
                appendLine(PlaybackService.audioDebug())
                appendLine("Player: $playerState | ${if(p?.isPlaying==true)"playing" else "not playing"}")
                appendLine("Last player error: $lastPlayerError")
                appendLine("File: $originalName [$originalFormat] | $sourceDetail\nFormat: $format\nDecoder: $decoder")
                appendLine("Resolve: ${ms(resolveMs)} | TDLib download call: ${ms(requestMs)}")
                appendLine("Source open/request total: ${ms(openMs)}")
                appendLine("Initial open → first byte: ${ms(initialFirst)} | initial cache: $initialCache")
                appendLine("Latest open → first byte: ${ms(firstByte)} | cache: $cacheKind | track opens: $openingCount")
                appendLine("Transition → ready: ${ms(lastReady)}\nTransition → audio advancing: ${ms(lastOutput)}")
                appendLine("Last seek → ready: ${ms(lastSeek)} | ranged opens: $seekReads")
                appendLine("Buffered: ${String.format(Locale.US,"%.2f",buffered/1000.0)} s | rebuffer: $rebuffer | underruns: $underruns")
                appendLine("TDLib: ${Telegram.debugConnectionState()} | $network")
                appendLine("Last opened source: ${f?.let{mib(it.downloaded)}?:"—"} / ${if(currentSize>0)mib(currentSize) else "—"}")
                appendLine("Prefix: ${f?.let{mib(it.prefix)}?:"—"} | offset: ${f?.offset?:0}")
                appendLine("Recent download sample: ${f?.let{if(at-it.at>3000||it.complete)"—" else mib(it.speed.toLong())+"/s"}?:"—"}")
                appendLine("Source reads: $reads | bytes: ${mib(bytes)} | waits: $waits / $waitMs ms")
                appendLine("Physical reads: $diskReads | bytes: ${mib(diskBytes)} | physical seeks: $diskSeeks")
                appendLine("Data wait: $waitMode | configured: ${if(Library.prefs().getBoolean("eventWait",true))"events" else "polling"}")
                appendLine("Wait GetFile calls: $waitQueries | event wakes: $eventWakes | fallback wakes: $fallbackWakes | poll wakes: $pollWakes")
                appendLine("UpdateFile reused / GetFile avoided: $waitEventsUsed | rejected updates: $waitEventsRejected | safety queries: $waitSafetyQueries")
                appendLine("Source opens: complete $completeOpens / partial $partialOpens / cold $coldOpens")
                appendLine("Prefetch completed (observed): $ready / ${next.size}")
                appendLine("Adaptive prefetch: $prefetchGate | buffer ${prefetchBufferMs} ms | target ${prefetchTarget/60} min | max 1 background download")
                appendLine("Prefetch requests: $prefetchStarts | suspended: $prefetchSuspends | cancel failures: $prefetchCancelFailures")
                appendLine("Cache last scan: ${cacheBytes?.let{mib(it)}?:"—"} / ${Library.prefs().getInt("cacheMiB",512)} MiB | files: ${cacheCount?:"—"}")
                appendLine("PSS: ${String.format(Locale.US,"%.1f",mem)} MiB | process CPU: ${usage?.let{String.format(Locale.US,"%.1f%%",it)}?:"—"} (one core=100%)")
                appendLine("Queue: ${p?.mediaItemCount?:0} | indexer: ${if(Indexer.busy)"active" else "idle"}")
                appendLine("Last index: $indexSummary")
                appendLine(CatalogImporter.debug())
                appendLine("Metadata index: ${MetadataIndexer.debug()}")
                appendLine(MetadataIndexer.transferDebug())
                appendLine(MetadataIndexer.benchmarkDebug())
                appendLine(Lyrics.debug())
                appendLine("Personal lyric cache: ${LyricsCloud.debug()}")
                appendLine("Account sync: ${if(PersonalSync.enabled())PersonalSync.status else "disabled"}")
                appendLine("Last library query: ${ms(searchMs)} / ${searchCount?:"—"} rows")
                appendLine("\nLatency samples (ms): n / P50 / P95 / P99")
                for((name,q) in samples){
                    val s=q.sorted()
                    fun pct(p:Double):Long = s[(kotlin.math.ceil(s.size*p).toInt()-1).coerceIn(0,s.lastIndex)]
                    appendLine("$name: ${s.size} / ${pct(.5)} / ${pct(.95)} / ${pct(.99)}")
                }
                if(withEvents){appendLine("\nEvents (monotonic elapsed ms):");events.forEach{appendLine(it)}}
            }
        }
    }
    fun menu(activity:Activity,player:()->Player?){
        AlertDialog.Builder(activity).setTitle("Diagnostics / DBG").setItems(arrayOf(if(enabled)"Disable DBG" else "Enable DBG","Live diagnostics","Copy report + events","Share report + events","Reset statistics","Clear audio cache + reset statistics","Test platform media browser","Clear metadata cache + reset statistics","Clear audio + metadata cache + reset statistics")){_,i->
            when(i){0->{toggle(activity,!enabled);menu(activity,player)};1->{if(!enabled)toggle(activity,true);show(activity,player)};2->{val clipboard=activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager;clipboard.setPrimaryClip(ClipData.newPlainText("Replay DBG",snapshot(player(),true)))};3->{val send=Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,snapshot(player(),true));activity.startActivity(Intent.createChooser(send,"Replay diagnostics"))};4->{reset();menu(activity,player)};5->confirmCacheClear(activity,true,false);6->{if(!enabled)toggle(activity,true);BrowserProbe.run(activity)};7->confirmCacheClear(activity,false,true);8->confirmCacheClear(activity,true,true)}
        }.setNegativeButton("Close",null).show()
    }
    private fun confirmCacheClear(activity:Activity,audio:Boolean,metadata:Boolean){
        val scope=if(audio&&metadata)"audio + metadata" else if(audio)"audio" else "metadata"
        AlertDialog.Builder(activity).setTitle("Clear $scope cache?")
            .setMessage("Playback stops and the queue is cleared. "+(if(audio)"Tracked audio downloads will be removed through Telegram. " else "Audio downloads are kept. ")+(if(metadata)"Extracted tags, covers and metadata progress will be reset to Telegram's original information (or filename for older entries). " else "Artwork and metadata are kept. ")+"Session, selected sources, playlists, favorites, listening history, lyrics and settings are kept. DBG resets and metadata indexing pauses until you resume it in Sync or restart Replay.")
            .setNegativeButton("Cancel",null).setPositiveButton("Clear"){_,_->
                val progress=AlertDialog.Builder(activity).setTitle("Clearing $scope cache")
                    .setMessage("Stopping readers and resetting selected caches…").setCancelable(false).create()
                progress.show()
                val accepted=PlaybackService.clearCaches(audio,metadata){result->
                    if(!activity.isDestroyed&&!activity.isFinishing){
                        progress.dismiss()
                        val report=result.getOrNull()
                        val title=when{report==null->"Cache cleanup incomplete";report.incomplete->"Cache cleanup partially complete";else->"Cache cleared"}
                        val message=if(report==null)"Cleanup stopped: ${result.exceptionOrNull()?.message ?: "Unknown error"}. Some data may remain. Try again."
                            else report.summary()+". DBG reset. "+(if(audio)"Check initial cache before measuring. " else "")+(if(metadata)"Resume metadata indexing from Sync to benchmark. " else "")+report.audio?.reasons.orEmpty().entries.joinToString("\n"){(reason,count)->"$count × $reason"}
                        AlertDialog.Builder(activity).setTitle(title).setMessage(message).setPositiveButton("OK",null).show()
                    }
                }
                if(!accepted){
                    progress.dismiss()
                    AlertDialog.Builder(activity).setMessage("Telegram or the player is not ready, or another cleanup is running. Try again.").setPositiveButton("OK",null).show()
                }
            }.show()
    }
    private fun show(activity:Activity,player:()->Player?){
        val h=Handler(Looper.getMainLooper());val text=TextView(activity).apply{typeface=Typeface.MONOSPACE;textSize=12f;setTextColor(Color.WHITE);setPadding(16,12,16,12)}
        val scroll=ScrollView(activity).apply{addView(text)}
        val dlg=AlertDialog.Builder(activity).setTitle("Replay / DBG").setView(scroll).setPositiveButton("Close",null).setNegativeButton("Reset statistics",null).setNeutralButton("Copy report"){_,_->(activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Replay DBG",snapshot(player(),true)))}.create()
        val tick=object:Runnable{override fun run(){if(!dlg.isShowing||activity.isDestroyed)return;text.text=snapshot(player());h.postDelayed(this,1500)}}
        dlg.setOnDismissListener{h.removeCallbacks(tick)};dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{reset();text.text=snapshot(player())}
        h.post(tick)
    }
}
