package replay.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

/** Only an explicit launcher tap may start or resume playback. */
@UnstableApi
class WidgetActionReceiver:BroadcastReceiver(){
    companion object {private var sequence=0L}
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action!="replay.app.widget.ACTION")return
        val id=intent.getIntExtra("id",-1)
        val kind=WidgetProviders.kind(context,id)?:return
        val config=WidgetStore.read(context,id,kind)
        if(config.token!=intent.getStringExtra("token"))return
        val command=intent.getStringExtra("command")?:return
        val account=intent.getLongExtra("account",0)
        val key=intent.getStringExtra("key").orEmpty()
        val index=intent.getIntExtra("index",-1)
        if(Downloads.isClearing){WidgetHub.actionResult(command,"Cache cleanup");return}
        val actual=Telegram.accountId.takeIf{Telegram.isReady()}?:0L
        if(actual!=0L&&!WidgetPolicy.accountMatches(account,actual)){WidgetHub.actionResult(command,"Account changed");return}
        val p=PlaybackService.watchPlayer()
        val serial=++sequence
        val preset=if(command=="preset"&&kind==WidgetPolicy.Kind.QUICK)config.presets.getOrNull(index)?:return else null
        if(command=="preset"&&preset==null)return
        val current=p?.currentMediaItem?.mediaId.orEmpty()
        if(preset?.group=="continue"&&p!=null&&PersonalStore.validTrack(actual,current)&&WidgetPolicy.accountMatches(account,actual)){
            if(!p.playWhenReady||p.playbackState==Player.STATE_ENDED)resume(p)
            WidgetHub.actionResult("continue","Resumed active queue")
            return
        }
        if(preset!=null||command=="play"&&current.isBlank()){
            if(preset==null&&key.isNotBlank()&&account==0L)return
            val group=preset?.group?:"continue"
            val expected=preset?.account?.takeIf{it!=0L}?:account
            start(context,group,expected,serial,id,config.token,if(preset==null)key else "")
            return
        }
        if(p==null||!PersonalStore.validTrack(actual,current)||account!=actual)return
        if(command=="jump"){
            if(kind==WidgetPolicy.Kind.QUEUE&&index in 0 until p.mediaItemCount&&WidgetPolicy.matchesRow(key,p.getMediaItemAt(index).mediaId,index,p.mediaItemCount)){
                p.seekToDefaultPosition(index);p.play()
            }
            return
        }
        if(key!=current||!CarPolicy.validKey(key))return
        when(command){
            "play"->if(!p.playWhenReady||p.playbackState==Player.STATE_ENDED){if(PlaybackService.advanced()?.toggleFade()!=true)resume(p)}
            "pause"->if(p.playWhenReady){if(PlaybackService.advanced()?.toggleFade()!=true)p.pause()}
            "previous"->if(p.hasPreviousMediaItem())p.seekToPreviousMediaItem()
            "next"->if(p.hasNextMediaItem())p.seekToNextMediaItem()
            "shuffle"->p.shuffleModeEnabled=!p.shuffleModeEnabled
            "repeat"->p.repeatMode=when(p.repeatMode){Player.REPEAT_MODE_OFF->Player.REPEAT_MODE_ALL;Player.REPEAT_MODE_ALL->Player.REPEAT_MODE_ONE;else->Player.REPEAT_MODE_OFF}
            "favorite","unfavorite"->{
                val detail=WidgetHub.currentDetail(key)?:return
                val on=command=="favorite"
                PersonalStore.change(actual){
                    if(on)PersonalStore.favorite(actual,detail.canonical,true)
                    else (detail.aliases+detail.canonical).distinct().forEach{PersonalStore.favorite(actual,it,false)}
                }
            }
        }
    }
    private fun resume(p:Player){if(p.playbackState==Player.STATE_ENDED)p.seekTo(0);p.play()}
    // ExoPlayer can replace the Timeline instance when source information
    // becomes available. Compare the actual playlist/selection, not its object identity.
    private data class QueueState(val keys:List<String>,val index:Int,val playing:Boolean,val shuffle:Boolean,val repeat:Int)
    private fun queueState(p:Player)=QueueState(List(p.mediaItemCount){p.getMediaItemAt(it).mediaId},
        p.currentMediaItemIndex,p.playWhenReady,p.shuffleModeEnabled,p.repeatMode)

    private fun start(c:Context,group:String,account:Long,serial:Long,id:Int,token:String,expectedKey:String){
        val pending=goAsync()
        val h=Handler(Looper.getMainLooper())
        var binding:ListenableFuture<MediaController>?=null
        var queue:ListenableFuture<CarBrowser.WidgetQueuePlan>?=null
        var finished=false
        var started=false
        var queued=0
        lateinit var timeout:Runnable
        val label=group.substringBefore('/')
        WidgetHub.actionResult(label,"Resolving selection")
        fun finish(reason:String?=null){
            if(finished)return
            finished=true
            h.removeCallbacks(timeout)
            queue?.cancel(false)
            if(serial==sequence){
                WidgetHub.actionResult(label,reason?:"Playing · $queued tracks")
                if(reason!=null)Toast.makeText(c,"Replay: $reason",Toast.LENGTH_SHORT).show()
            }
            try{binding?.let{MediaController.releaseFuture(it)}}finally{pending.finish()}
        }
        timeout=Runnable{finish(if(started)null else "Playback request timed out")}
        h.postDelayed(timeout,8500)

        fun resolve(p:Player){
            if(finished)return
            if(serial!=sequence||PlaybackService.watchPlayer()!==p){finish("Playback changed");return}
            val before=queueState(p)
            val requested=PlaybackService.widgetQueue(group,account)
            if(requested==null){finish("Playback unavailable");return}
            queue=requested
            requested.addListener({
                if(!finished){
                    val attempt=runCatching{requested.get()}
                    val result=attempt.getOrNull()
                    if(result==null){
                        val cause=attempt.exceptionOrNull()?.let{it.cause?:it}
                        finish(if(cause is CarBrowser.EmptySelection)"No tracks in this collection" else "Library selection unavailable" + (cause?.let{" (${it.javaClass.simpleName})"}?:""))
                    }else{
                        val kind=WidgetProviders.kind(c,id)
                        val reason=when{
                            kind==null||WidgetStore.read(c,id,kind).token!=token->"Widget configuration changed"
                            serial!=sequence||PlaybackService.watchPlayer()!==p||queueState(p)!=before->"Playback changed"
                            !Telegram.isReady()||result.plan.account!=Telegram.accountId->"Account changed"
                            Downloads.isClearing->"Cache cleanup"
                            result.saver!=RecordingCatalog.saver()||result.titleOnly!=Library.prefs().getBoolean("albumsByTitle",false)||
                                result.sources!=Library.sources(result.plan.account).map{it.key}.toSet()->"Library changed"
                            expectedKey.isNotBlank()&&result.plan.items[result.plan.index].mediaId!=expectedKey->"Saved queue changed"
                            else->null
                        }
                        if(reason!=null)finish(reason)
                        else{
                            val plan=result.plan
                            val playback=runCatching{
                                plan.restoredShuffle?.let{p.shuffleModeEnabled=it}
                                if(plan.smart)p.shuffleModeEnabled=false
                                p.setMediaItems(plan.items,plan.index,plan.position);p.prepare();p.play()
                            }
                            if(playback.isSuccess){
                                started=true
                                queued=plan.items.size
                                if(binding==null)finish()else h.postDelayed({finish()},1000)
                            }else{
                                finish("Unable to start playback (${playback.exceptionOrNull()?.javaClass?.simpleName?:"error"})")
                            }
                        }
                    }
                }
            },c.mainExecutorCompat())
        }

        // If Replay already has a player, use it exactly like the Watch
        // client. Do not reconnect to Media3 for every preset tap.
        PlaybackService.watchPlayer()?.let{resolve(it);return}
        val f=runCatching{MediaController.Builder(c,SessionToken(c,ComponentName(c,PlaybackService::class.java))).buildAsync()}
            .getOrElse{finish("Playback connection unavailable");return}
        binding=f
        f.addListener({
            if(!finished){
                val p=PlaybackService.watchPlayer()
                if(runCatching{f.get()}.getOrNull()==null||p==null)finish("Playback connection unavailable")
                else resolve(p)
            }
        },c.mainExecutorCompat())
    }
}
