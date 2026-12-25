package replay.app

import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Passive widgets only observe the already running player. No controller, polling loop or network. */
@UnstableApi
internal object WidgetHub {
    private lateinit var context:Context
    private val main=Handler(Looper.getMainLooper())
    private val worker=ThreadPoolExecutor(1,1,15L,TimeUnit.SECONDS,ArrayBlockingQueue(2)).apply{allowCoreThreadTimeOut(true)}
    @Volatile private var installed=emptyMap<Int,WidgetPolicy.Kind>()
    private data class Spec(val layout:WidgetPolicy.Layout,val width:Int,val height:Int,val settings:WidgetSettings)
    private data class Stamp(val spec:Spec,val snapshot:WidgetSnapshot)
    private val stamps=HashMap<Int,Stamp>()
    private var detail:WidgetDetail?=null
    private var requestedKey=""
    private var detailBusy=false
    private var detailAt=0L
    private var artGeneration=0L
    private var forceProgress=false
    private var lastProgress=0L
    private var fullUpdates=0L
    private var progressUpdates=0L
    private var publishQueued=false
    private val publishTask=Runnable{publishQueued=false;publish()}
    fun init(c:Context){
        context=c.applicationContext
        PersonalStore.observe{playerChanged()}
        Telegram.observe{playerChanged()}
        Indexer.observe{if(installed.isNotEmpty())main.post{
            if(installed.isNotEmpty()&&requestedKey.isNotEmpty()&&(detail?.art==null||artGeneration!=ArtCache.generation)&&SystemClock.elapsedRealtime()-detailAt>=5000){
                requestedKey="";playerChanged()
            }
        }}
        refresh()
    }
    fun refresh(ids:Set<Int> = emptySet()){
        if(!::context.isInitialized)return
        main.post{
            installed=WidgetProviders.installed(context)
            stamps.keys.retainAll(installed.keys)
            ids.forEach{stamps.remove(it)}
            if(installed.isEmpty()){detail=null;requestedKey="";main.removeCallbacks(publishTask);publishQueued=false}
            else publish()
        }
    }
    fun playerChanged(seek:Boolean=false){
        if(!::context.isInitialized||installed.isEmpty())return
        main.post{
            if(installed.isEmpty())return@post
            forceProgress=forceProgress||seek
            if(!publishQueued){publishQueued=true;main.postDelayed(publishTask,80)}
        }
    }
    fun sessionClosed(){
        if(!::context.isInitialized||installed.isEmpty())return
        // closePlayback runs on the player/main looper. Clear the launcher before teardown.
        detail=null;requestedKey="";forceProgress=true
        publish()
    }
    private fun account()=Telegram.accountId.takeIf{Telegram.isReady()}?:0L
    private fun read():WidgetSnapshot{
        val a=account()
        val p=PlaybackService.watchPlayer()
        val key=p?.currentMediaItem?.mediaId.orEmpty()
        if(p==null||!PersonalStore.validTrack(a,key))return WidgetSnapshot(account=a)
        val d=detail?.takeIf{it.key==key&&artGeneration==ArtCache.generation}
        val favorites=PersonalStore.current(a).favorites
        val rows=if(WidgetPolicy.Kind.QUEUE in installed.values)upNext(p,a)else emptyList()
        return WidgetSnapshot(a,key,p.mediaMetadata.title?.toString()?.ifBlank{"Unknown title"}?:"Unknown title",
            p.mediaMetadata.artist?.toString().orEmpty(),p.playWhenReady&&p.playbackState!=Player.STATE_ENDED,p.playbackState==Player.STATE_BUFFERING,
            p.hasPreviousMediaItem(),p.hasNextMediaItem(),p.shuffleModeEnabled,p.repeatMode,d?.aliases?.any{it in favorites}==true||d?.canonical?.let{it in favorites}==true,
            d,p.currentPosition.coerceAtLeast(0),p.duration.coerceAtLeast(0),rows)
    }
    private fun upNext(p:Player,account:Long):List<WidgetRow>{
        val timeline=p.currentTimeline
        if(timeline.isEmpty||p.repeatMode==Player.REPEAT_MODE_ONE)return emptyList()
        val seen=hashSetOf(p.currentMediaItemIndex)
        var index=p.currentMediaItemIndex
        return buildList{
            repeat(WidgetPolicy.MAX_UP_NEXT){
                index=timeline.getNextWindowIndex(index,p.repeatMode,p.shuffleModeEnabled)
                if(index !in 0 until p.mediaItemCount||!seen.add(index))return@buildList
                val item=p.getMediaItemAt(index)
                if(PersonalStore.validTrack(account,item.mediaId))add(WidgetRow(index,item.mediaId,item.mediaMetadata.title?.toString()?:"Unknown title",item.mediaMetadata.artist?.toString().orEmpty()))
            }
        }
    }
    private fun loadDetail(key:String){
        if(key.isBlank()||key==requestedKey||detailBusy)return
        val f=PlaybackService.widgetDetail(key)?:return
        detailBusy=true;requestedKey=key;detailAt=SystemClock.elapsedRealtime()
        val generation=ArtCache.generation
        f.addListener({
            val d=runCatching{f.get()}.getOrNull()
            if(d==null){detailBusy=false;playerChanged();return@addListener}
            try{worker.execute{
                val result=runCatching{
                    val t=Library.track(key)?:return@runCatching null
                    WidgetDetail(key,d.canonical,d.aliases,t.formatLabel,WidgetArtwork.decode(ArtCache.find(t)))
                }.getOrNull()
                main.post{
                    detailBusy=false
                    if(installed.isNotEmpty()&&PlaybackService.watchPlayer()?.currentMediaItem?.mediaId==key&&PersonalStore.validTrack(account(),key)&&generation==ArtCache.generation){
                        detail=result;artGeneration=generation
                    }else if(requestedKey==key)requestedKey=""
                    playerChanged()
                }
            }}catch(_:Exception){detailBusy=false;playerChanged()}
        },context.mainExecutorCompat())
    }
    private fun spec(manager:AppWidgetManager,id:Int,kind:WidgetPolicy.Kind):Spec{
        val b=manager.getAppWidgetOptions(id)
        val w=b.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,if(kind==WidgetPolicy.Kind.MINI||kind==WidgetPolicy.Kind.QUICK)110 else 250).coerceIn(64,1000)
        val h=b.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,when(kind){WidgetPolicy.Kind.COMPACT->55;WidgetPolicy.Kind.QUEUE->190;else->120}).coerceIn(40,1000)
        return Spec(WidgetPolicy.layout(kind,w,h),w,h,WidgetStore.read(context,id,kind))
    }
    private fun publish(){
        if(installed.isEmpty())return
        val manager=AppWidgetManager.getInstance(context)
        val s=read()
        if(s.key.isBlank()){detail=null;requestedKey=""}
        else {
            if(artGeneration!=ArtCache.generation){detail=null;requestedKey="";artGeneration=ArtCache.generation}
            if(installed.any{(id,kind)->kind!=WidgetPolicy.Kind.QUICK&&kind!=WidgetPolicy.Kind.QUEUE||WidgetStore.read(context,id,kind).let{it.background=="blur"||it.scheme=="artwork"}})loadDetail(s.key)
        }
        for((id,kind) in installed){
            val spec=spec(manager,id,kind)
            // Progress is a partial update; Quick Play need not redraw on playback ticks.
            val visual=when(spec.layout){
                WidgetPolicy.Layout.QUICK->WidgetSnapshot(account=s.account,detail=s.detail.takeIf{spec.settings.background=="blur"||spec.settings.scheme=="artwork"})
                WidgetPolicy.Layout.QUEUE->WidgetSnapshot(account=s.account,key=s.key,rows=s.rows,detail=s.detail.takeIf{spec.settings.background=="blur"||spec.settings.scheme=="artwork"})
                else->s.copy(position=0,rows=emptyList())
            }
            val stamp=Stamp(spec,visual)
            if(stamps[id]!=stamp){
                runCatching{manager.updateAppWidget(id,WidgetRenderer.full(context,id,spec.settings,spec.layout,spec.width,spec.height,s));stamps[id]=stamp;fullUpdates++}
            }else if(forceProgress&&WidgetPolicy.progress(spec.layout)){
                runCatching{manager.partiallyUpdateAppWidget(id,WidgetRenderer.progress(context,spec.layout,s));progressUpdates++}
            }
        }
        if(forceProgress)lastProgress=SystemClock.elapsedRealtime()
        forceProgress=false
    }
    fun tick(){
        if(installed.isEmpty()||stamps.values.none{WidgetPolicy.progress(it.spec.layout)})return
        val p=PlaybackService.watchPlayer()?:return
        val now=SystemClock.elapsedRealtime()
        if(!WidgetPolicy.shouldTick(p.isPlaying,context.getSystemService(PowerManager::class.java).isInteractive,now-lastProgress))return
        lastProgress=now
        val s=read();if(s.key.isBlank())return
        val manager=AppWidgetManager.getInstance(context)
        for((id,stamp) in stamps)if(WidgetPolicy.progress(stamp.spec.layout)&&stamp.snapshot.key==s.key){
            runCatching{manager.partiallyUpdateAppWidget(id,WidgetRenderer.progress(context,stamp.spec.layout,s));progressUpdates++}
        }
    }
    @Volatile private var lastAction="—"
    fun actionResult(action:String,result:String){
        lastAction="$action: $result"
        android.util.Log.d("ReplayWidgets",lastAction)
        Diagnostics.event("Widget action: $lastAction")
    }
    fun debug()="Widgets: ${installed.size} placed | full $fullUpdates / progress $progressUpdates | last $lastAction"
    fun currentDetail(key:String)=detail?.takeIf{it.key==key&&artGeneration==ArtCache.generation}
}
// Context.mainExecutor was added in API 28; the app supports API 26.
internal fun Context.mainExecutorCompat()=java.util.concurrent.Executor{Handler(Looper.getMainLooper()).post(it)}
