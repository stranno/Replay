package replay.app

import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.Player
import java.util.UUID

/** Service-side history, including playback initiated by Android Auto and Wear OS.
 * Count an actual listening session, not a click, seek, buffering event or repeated resume. */
internal class PlaybackLedger(private val player:Player, private val handler:Handler){
    private data class Listening(val account:Long,val key:String,val id:String,val title:String,val artist:String,
        val started:Long,var listened:Long=0,var position:Long=0,var duration:Long=0,var saved:Long=0,var lastSavePosition:Long=-1)
    private var current:Listening?=null
    private var lastTick=SystemClock.elapsedRealtime()
    private var wasPlaying=false
    private var loadedAccount=0L
    private fun account()=Telegram.accountId
    fun onTransition(reason:Int){
        save(true)
        val a=account();val item=player.currentMediaItem
        current=if(item!=null&&PersonalStore.validTrack(a,item.mediaId))Listening(a,item.mediaId,UUID.randomUUID().toString(),
            item.mediaMetadata.title?.toString().orEmpty(),item.mediaMetadata.artist?.toString().orEmpty(),System.currentTimeMillis())else null
        lastTick=SystemClock.elapsedRealtime();wasPlaying=false
        val s=current?:return
        // Explicit resume belongs only to podcast-like tracks, never an automatic repeat.
        // Look up asynchronously; never block audio preparation or jump an already playing item.
        if(reason!=Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT&&player.currentPosition<1000L){
            PersonalStore.worker.execute{
                val t=Library.track(s.key)?:return@execute
                val podcast=PersonalStore.record(a,"podcast:${s.key}")?.value?.optBoolean("on") ?: (t.duration>=1200)
                val pos=PersonalStore.record(a,"position:${s.key}")?.value?.optLong("ms")?:0L
                if(podcast&&pos>=5000L)handler.post{
                    if(account()==a&&current===s&&player.currentMediaItem?.mediaId==s.key&&player.currentPosition<1000L&&
                        (player.duration<=0L||pos<player.duration-5000L))player.seekTo(pos)
                }
            }
        }
    }
    fun tick(force:Boolean=false){
        val a=account()
        if(a!=0L&&a!=loadedAccount){
            loadedAccount=a;PersonalStore.worker.execute{PersonalStore.ensure(a)}
        }
        val s=current
        val now=SystemClock.elapsedRealtime()
        if(s!=null&&s.account==a&&player.currentMediaItem?.mediaId==s.key){
            if(wasPlaying)s.listened+=(now-lastTick).coerceIn(0L,1250L)
            s.position=player.currentPosition.coerceAtLeast(0)
            s.duration=player.duration.coerceAtLeast(0)
            if(player.playbackState==Player.STATE_ENDED||(s.duration>0&&s.position>=s.duration-2000))s.position=0
            val stopped=wasPlaying&&!player.isPlaying
            if(force||stopped||(s.listened>=10000&&s.saved<10000)||s.listened-s.saved>=15000)save(force||stopped)
        }
        lastTick=now;wasPlaying=player.isPlaying
    }
    private fun save(force:Boolean){
        val s=current?:return
        if(s.account!=account())return
        val count=s.listened>=minOf(10000L,if(s.duration>0)s.duration/2 else 10000L).coerceAtLeast(1000L)
        val newPlay=count&&s.saved!=s.listened
        val posChanged=s.lastSavePosition!=s.position
        if(!newPlay&&!(force&&posChanged&&s.listened>0))return
        val a=s.account;val key=s.key;val ms=s.position;val listened=s.listened;val duration=s.duration
        s.saved=if(count)listened else s.saved;s.lastSavePosition=ms
        PersonalStore.recordListening(a,s.id,key,s.started,listened,s.title,s.artist,duration,ms,newPlay,posChanged)
    }
    fun close(){tick(true);current=null}
}
