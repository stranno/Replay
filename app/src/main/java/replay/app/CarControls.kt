package replay.app

import android.os.Bundle
import android.os.Handler
import android.content.SharedPreferences
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** The car still uses the phone's media session. Only advertise custom transport
 * actions while a verified Android Auto controller is connected. The legacy
 * platform session mirrors this layout, so some other system surfaces may also
 * display these buttons during a car connection. */
@UnstableApi
internal class CarControls(private val browser:CarBrowser,private val player:Player,private val handler:Handler,private val applySpeed:()->Unit){
    companion object {
        const val PREFIX="replay.auto."
        val music=listOf("favorite","shuffle","repeat","back","forward","speed","quality","playlist")
        val podcasts=listOf("back","forward","speed","favorite","shuffle","repeat","quality","playlist")
        val labels=mapOf("favorite" to "Favorite","shuffle" to "Shuffle","repeat" to "Repeat","back" to "Seek backward",
            "forward" to "Seek forward","speed" to "Playback speed","quality" to "Playback quality","playlist" to "Add to chosen playlist")
        fun configured(podcast:Boolean):List<String>{
            val defaults=if(podcast)podcasts.take(4) else music.take(3)
            return Library.prefs().getString(if(podcast)"carPodcastActions" else "carMusicActions",null)
                ?.split(',')?.filter{it in music}?.distinct()?.take(8)?:defaults
        }
        fun sessionCommands(base:SessionCommands):SessionCommands=base.buildUpon().apply{
            for(action in music)add(SessionCommand(PREFIX+action,Bundle.EMPTY))
        }.build()
    }
    private var session:MediaSession?=null
    private val controllers=mutableSetOf<MediaSession.ControllerInfo>()
    private var detail:CarBrowser.Detail?=null
    private var attempted=""
    private var lastLayout=""
    private var generation=0L
    private var closed=false
    @Volatile private var interested=false
    private val refreshTask=Runnable{refresh()}
    private val personal:()->Unit={if(interested)handler.post{changed()};Unit}
    private val prefs=SharedPreferences.OnSharedPreferenceChangeListener{_,key->
        if(interested&&key in setOf("carMusicActions","carPodcastActions","seekBack","seekForward","podcastSpeed","musicSpeed","qualityMode","carPlaylist"))handler.post{changed()}
    }
    init{PersonalStore.observe(personal);Library.prefs().registerOnSharedPreferenceChangeListener(prefs)}
    fun connected(session:MediaSession,controller:MediaSession.ControllerInfo){
        if(!browser.verifiedAuto(controller)||closed)return
        this.session=session
        if(!controllers.add(controller))return
        interested=true
        lastLayout="";changed()
    }
    fun disconnected(controller:MediaSession.ControllerInfo){
        if(!controllers.remove(controller))return
        if(controllers.isEmpty()){
            interested=false;generation++;detail=null;attempted="";lastLayout=""
            handler.removeCallbacks(refreshTask);session?.setCustomLayout(emptyList());session=null;browser.releaseProjection()
        }
    }
    fun changed(){
        if(closed||!interested)return
        handler.removeCallbacks(refreshTask);handler.postDelayed(refreshTask,80)
    }
    private fun load(key:String){
        if(attempted==key)return
        attempted=key;detail=null
        val g=++generation
        val f=browser.detail(key)
        f.addListener({
            if(closed||!interested||generation!=g||player.currentMediaItem?.mediaId!=key)return@addListener
            detail=runCatching{f.get()}.getOrNull()
            changed()
        },{r->handler.post(r)})
    }
    private fun currentDetail():CarBrowser.Detail?=detail?.takeIf{it.key==player.currentMediaItem?.mediaId}
    private fun favorite(d:CarBrowser.Detail)=d.aliases.any{it in PersonalStore.current(Telegram.accountId).favorites}
    private fun button(action:String,label:String,res:Int,enabled:Boolean)=CommandButton.Builder()
        .setDisplayName(label).setIconResId(res).setSessionCommand(SessionCommand(PREFIX+action,Bundle.EMPTY)).setEnabled(enabled).build()
    private fun refresh(){
        val s=session?:return
        val key=player.currentMediaItem?.mediaId.orEmpty()
        if(key.isEmpty()||!CarPolicy.validKey(key)||!key.startsWith("${Telegram.accountId}/")){
            generation++;attempted="";detail=null
            if(lastLayout!="empty"){s.setCustomLayout(emptyList());lastLayout="empty"}
            return
        }
        if(attempted!=key)load(key)
        val d=currentDetail()
        val podcast=d?.podcast?: (player.duration>=1200000)
        val favored=d?.let(::favorite)==true
        val seek=player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)&&player.duration>0
        val shuffle=player.shuffleModeEnabled
        val repeat=player.repeatMode
        val speed=AudioOptions.speed(podcast)
        val saver=RecordingCatalog.saver()
        val target=Library.prefs().getString("carPlaylist","").orEmpty()
        val playlist=PersonalStore.current(Telegram.accountId).playlists.firstOrNull{it.id==target}
        val canAdd=d!=null&&playlist!=null&&d.aliases.none{it in playlist.keys}
        val actions=configured(podcast)
        val back=AudioOptions.seekBack();val forward=AudioOptions.seekForward()
        val signature=listOf(key,actions,podcast,favored,d!=null,seek,shuffle,repeat,speed,saver,back,forward,playlist?.id,canAdd).toString()
        if(lastLayout==signature)return
        lastLayout=signature
        val buttons=actions.mapNotNull{action->when(action){
            "favorite"->button(action,if(favored)"Remove favorite" else "Favorite",if(favored)R.drawable.car_heart else R.drawable.car_heart_off,d!=null)
            "shuffle"->button(action,if(shuffle)"Shuffle on" else "Shuffle off",if(shuffle)R.drawable.car_shuffle else R.drawable.car_shuffle_off,player.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))
            "repeat"->button(action,when(repeat){Player.REPEAT_MODE_ONE->"Repeat one";Player.REPEAT_MODE_ALL->"Repeat all";else->"Repeat off"},if(repeat==Player.REPEAT_MODE_ONE)R.drawable.car_repeat_one else if(repeat==Player.REPEAT_MODE_ALL)R.drawable.car_repeat else R.drawable.car_repeat_off,player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))
            "back"->button(action,"Back ${back}s",R.drawable.car_back,seek)
            "forward"->button(action,"Forward ${forward}s",R.drawable.car_forward,seek)
            "speed"->button(action,"Speed ${speed/100f}×",R.drawable.car_speed,d!=null)
            "quality"->button(action,if(saver)"Data saver" else "High quality",R.drawable.car_quality,true)
            "playlist"->button(action,if(canAdd)"Add to playlist" else "Playlist unavailable / added",R.drawable.car_playlist,canAdd)
            else->null
        }}
        s.setCustomLayout(buttons)
        traceButtons(buttons.size,podcast)
    }
    private fun traceButtons(n:Int,podcast:Boolean)=CarBrowser.trace("Car controls: $n / ${if(podcast)"podcast" else "music"}")
    fun command(controller:MediaSession.ControllerInfo,command:SessionCommand):ListenableFuture<SessionResult>{
        fun result(code:Int)=Futures.immediateFuture(SessionResult(code))
        val s=session
        if(closed||!interested||s==null||(!browser.verifiedAuto(controller)&&!s.isMediaNotificationController(controller))||Downloads.isClearing)
            return result(SessionResult.RESULT_ERROR_PERMISSION_DENIED)
        val key=player.currentMediaItem?.mediaId.orEmpty()
        if(!CarPolicy.validKey(key)||!key.startsWith("${Telegram.accountId}/")||!Telegram.isReady())return result(SessionResult.RESULT_ERROR_BAD_VALUE)
        val action=command.customAction.removePrefix(PREFIX)
        val d=currentDetail()
        val podcast=d?.podcast?: (player.duration>=1200000)
        if(action !in configured(podcast))return result(SessionResult.RESULT_ERROR_BAD_VALUE)
        when(action){
            "favorite"->{
                if(d==null)return result(SessionResult.RESULT_ERROR_BAD_VALUE)
                val a=Telegram.accountId
                val on=!favorite(d)
                PersonalStore.change(a){if(Library.track(key)!=null){
                    if(on)PersonalStore.favorite(a,d.canonical,true)
                    else d.aliases.forEach{PersonalStore.favorite(a,it,false)}
                }}
            }
            "shuffle"->if(player.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))player.shuffleModeEnabled=!player.shuffleModeEnabled else return result(SessionResult.RESULT_ERROR_BAD_VALUE)
            "repeat"->if(player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))player.repeatMode=when(player.repeatMode){
                Player.REPEAT_MODE_OFF->Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL->Player.REPEAT_MODE_ONE
                else->Player.REPEAT_MODE_OFF
            }else return result(SessionResult.RESULT_ERROR_BAD_VALUE)
            "back","forward"->{
                if(!player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)||player.duration<=0)return result(SessionResult.RESULT_ERROR_BAD_VALUE)
                player.seekTo(CarPolicy.seek(player.currentPosition,player.duration,if(action=="back")-AudioOptions.seekBack() else AudioOptions.seekForward()))
            }
            "speed"->{
                if(d==null)return result(SessionResult.RESULT_ERROR_BAD_VALUE)
                val speeds=listOf(75,100,125,150,175,200)
                val current=AudioOptions.speed(podcast)
                val next=speeds.firstOrNull{it>current}?:speeds.first()
                Library.prefs().edit().putInt(if(podcast)"podcastSpeed" else "musicSpeed",next).apply()
                applySpeed()
            }
            "playlist"->{
                if(d==null)return result(SessionResult.RESULT_ERROR_BAD_VALUE)
                val a=Telegram.accountId
                val target=Library.prefs().getString("carPlaylist","").orEmpty()
                if(PersonalStore.current(a).playlists.none{it.id==target})return result(SessionResult.RESULT_ERROR_BAD_VALUE)
                PersonalStore.change(a){
                    val latest=PersonalStore.ensure(a).playlists.firstOrNull{it.id==target}
                    if(latest!=null&&Library.track(key)!=null&&d.aliases.none{it in latest.keys})
                        PersonalStore.playlist(a,latest.id,latest.name,latest.keys+d.canonical)
                }
            }
            "quality"->{
                // Same policy as the phone: the existing physical queue is not rebuilt.
                Library.prefs().edit().putInt("qualityMode",if(RecordingCatalog.saver())0 else 1).apply()
                Indexer.changed()
            }
            else->return result(SessionResult.RESULT_ERROR_BAD_VALUE)
        }
        CarBrowser.trace("Car action: $action");changed()
        return result(SessionResult.RESULT_SUCCESS)
    }
    fun close(){
        closed=true;interested=false;controllers.clear();session=null;generation++
        PersonalStore.remove(personal);Library.prefs().unregisterOnSharedPreferenceChangeListener(prefs)
        handler.removeCallbacks(refreshTask)
    }
}
