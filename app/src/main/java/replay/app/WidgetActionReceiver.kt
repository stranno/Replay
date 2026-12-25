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
        if(Downloads.isClearing)return
        val actual=Telegram.accountId.takeIf{Telegram.isReady()}?:0L
        if(actual!=0L&&!WidgetPolicy.accountMatches(account,actual))return
        val p=PlaybackService.watchPlayer()
        val serial=++sequence
        val preset=if(command=="preset"&&kind==WidgetPolicy.Kind.QUICK)config.presets.getOrNull(index)?:return else null
        if(command=="preset"&&preset==null)return
        val current=p?.currentMediaItem?.mediaId.orEmpty()
        if(preset?.group=="continue"&&p!=null&&PersonalStore.validTrack(actual,current)&&WidgetPolicy.accountMatches(account,actual)){
            if(!p.playWhenReady||p.playbackState==Player.STATE_ENDED)resume(p)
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
    private fun start(c:Context,group:String,account:Long,serial:Long,id:Int,token:String,expectedKey:String){
        val pending=goAsync()
        val h=Handler(Looper.getMainLooper())
        val f=runCatching{MediaController.Builder(c,SessionToken(c,ComponentName(c,PlaybackService::class.java))).buildAsync()}.getOrElse{pending.finish();return}
        var finished=false
        var started=false
        fun finish(error:Boolean=false){
            if(finished)return
            finished=true
            if(error&&serial==sequence)Toast.makeText(c,"Replay: selection unavailable. Open Replay to check your library.",Toast.LENGTH_SHORT).show()
            try{MediaController.releaseFuture(f)}finally{pending.finish()}
        }
        h.postDelayed({finish(!started)},8500)
        f.addListener({
            if(finished)return@addListener
            if(runCatching{f.get()}.getOrNull()==null){finish(true);return@addListener}
            val p=PlaybackService.watchPlayer()
            if(p==null||serial!=sequence){finish(true);return@addListener}
            val timeline=p.currentTimeline
            val key=p.currentMediaItem?.mediaId
            val playing=p.playWhenReady
            val queue=PlaybackService.widgetQueue(group,account)
            if(queue==null){finish(true);return@addListener}
            queue.addListener({
                if(!finished){
                    val result=runCatching{queue.get()}.getOrNull()
                    val kind=WidgetProviders.kind(c,id)
                    val valid=result!=null&&kind!=null&&WidgetStore.read(c,id,kind).token==token&&serial==sequence&&
                        PlaybackService.watchPlayer()===p&&p.currentTimeline===timeline&&p.currentMediaItem?.mediaId==key&&p.playWhenReady==playing&&
                        Telegram.isReady()&&result.plan.account==Telegram.accountId&&!Downloads.isClearing&&
                        result.saver==RecordingCatalog.saver()&&result.titleOnly==Library.prefs().getBoolean("albumsByTitle",false)&&
                        result.sources==Library.sources(result.plan.account).map{it.key}.toSet()
                    if(valid&&result!=null){
                        val plan=result.plan
                        if(expectedKey.isNotBlank()&&plan.items[plan.index].mediaId!=expectedKey){finish(true);return@addListener}
                        val ok=runCatching{
                            plan.restoredShuffle?.let{p.shuffleModeEnabled=it}
                            if(plan.smart)p.shuffleModeEnabled=false
                            p.setMediaItems(plan.items,plan.index,plan.position);p.prepare();p.play()
                        }.isSuccess
                        started=ok
                        h.postDelayed({finish(!ok)},1000)
                    }else finish(true)
                }
            },c.mainExecutorCompat())
        },c.mainExecutorCompat())
    }
}
