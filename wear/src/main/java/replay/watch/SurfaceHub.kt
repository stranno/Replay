package replay.watch

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import android.content.ComponentName
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject
import replay.wire.WatchWire

/** Persisted Data Layer snapshots are informational only. Commands always use live messages. */
class WatchApp:Application(){override fun onCreate(){super.onCreate();SurfaceHub.init(this)}}
class WatchSurfaceListener:WearableListenerService(){
    override fun onDataChanged(events:DataEventBuffer){
        for(e in events){
            val item=e.dataItem
            if(item.uri.path!=WatchWire.SURFACE&&item.uri.path!=WatchWire.SURFACE_ART)continue
            val node=item.uri.host?:continue
            if(e.type==DataEvent.TYPE_DELETED){SurfaceHub.deleted(node,item.uri.path.orEmpty());continue}
            if(e.type!=DataEvent.TYPE_CHANGED)continue
            val bytes=item.data?:continue
            if(bytes.size in 1..WatchWire.MAX_BYTES)SurfaceHub.receive(node,item.uri.path.orEmpty(),bytes.copyOf())
        }
    }
    override fun onCapabilityChanged(info:CapabilityInfo){if(info.name==WatchWire.PHONE)SurfaceHub.capabilities(info)}
}
internal data class SurfaceAction(val node:String,val op:String,val args:String="{}"){
    fun encode():String=JSONObject().put("node",node).put("op",op).put("args",JSONObject(args)).toString()
    companion object{
        fun decode(value:String):SurfaceAction?=runCatching{
            require(value.length<=1500)
            val q=JSONObject(value);val op=q.optString("op");val node=q.optString("node");val args=q.optJSONObject("args")?:JSONObject()
            require(node.length in 1..128&&op in listOf("play","pause","next","previous","favorite","jump","resume","playGroup"))
            SurfaceAction(node,op,args.toString())
        }.getOrNull()
    }
}
internal data class SurfaceSnapshot(val node:String="",val epoch:String="",val seq:Long=0,val sentAt:Long=0,
    val key:String="",val title:String="",val artist:String="",val format:String="",val artKey:String="",
    val ready:Boolean=false,val playing:Boolean=false,val previous:Boolean=false,val next:Boolean=false,
    val favorite:Boolean=false,val favoriteKnown:Boolean=false,val volume:Int=0,val maxVolume:Int=0,
    val position:Long=0,val duration:Long=0,val speed:Float=1f,val queue:List<RemoteRow> = emptyList(),val recent:List<RemoteRow> = emptyList()){
    fun fresh()=node.isNotEmpty()&&WatchWire.freshSurface(System.currentTimeMillis()-sentAt,position,duration,speed,playing)
    fun transport(op:String):SurfaceAction?{
        if(!fresh()||key.isBlank())return null
        if(op=="next"&&!next||op=="previous"&&!previous||op=="favorite"&&!favoriteKnown)return null
        val q=JSONObject().put("expectedKey",key)
        if(op=="favorite")q.put("key",key).put("on",!favorite)
        return SurfaceAction(node,op,q.toString())
    }
    fun group(group:String,key:String="",shuffle:Boolean=false):SurfaceAction?=if(!fresh()||!ready)null else SurfaceAction(node,"playGroup",JSONObject().put("group",group).put("key",key).put("shuffle",shuffle).toString())
    fun resume():SurfaceAction?=if(!fresh()||!ready)null else SurfaceAction(node,"resume")
    fun jump(row:RemoteRow):SurfaceAction?=if(!fresh()||!ready)null else SurfaceAction(node,"jump",JSONObject().put("key",row.key).put("index",row.index).put("expectedKey",key).toString())
}
internal object WatchSettings {
    private fun prefs(c:Context)=c.getSharedPreferences("watch_ui",Context.MODE_PRIVATE)
    fun ambient(c:Context)=prefs(c).getInt("ambient",1).coerceIn(0,2)
    fun setAmbient(c:Context,v:Int){prefs(c).edit().putInt("ambient",v.coerceIn(0,2)).apply()}
    const val ART_BLACK=0
    const val ART_BLURRED=1
    const val ART_CLEAR=2
    fun artwork(c:Context):Int{
        val p=prefs(c)
        // Preserve the choice made in 0.7.1 (boolean artwork preference).
        return p.getInt("artwork_mode",if(p.getBoolean("artwork",true))ART_BLURRED else ART_BLACK).coerceIn(ART_BLACK,ART_CLEAR)
    }
    fun setArtwork(c:Context,v:Int){prefs(c).edit().putInt("artwork_mode",v.coerceIn(ART_BLACK,ART_CLEAR)).apply()}
    fun ongoing(c:Context)=prefs(c).getBoolean("ongoing",true)
    fun setOngoing(c:Context,v:Boolean){prefs(c).edit().putBoolean("ongoing",v).apply();SurfaceHub.refreshNotification()}
}
internal object SurfaceHub {
    private lateinit var app:Context
    private val main=Handler(Looper.getMainLooper())
    private var selected=""
    private var initialized=false
    private var refreshGeneration=0
    private val pending=LinkedHashMap<String,Pair<String,ByteArray>>()
    private val listener=CapabilityClient.OnCapabilityChangedListener{capabilities(it)}
    @Volatile private var live=SurfaceSnapshot()
    var display by mutableStateOf(SurfaceSnapshot());private set
    @Volatile private var art:Pair<String,Bitmap>?=null
    @Volatile private var jpeg:Pair<String,ByteArray>?=null
    private var notificationFingerprint=""
    private var snapshots=0
    private val lastKeys=HashMap<String,String>()
    fun debugLine()="Surfaces: $snapshots · "+if(notificationFingerprint.isNotEmpty())"ongoing" else "no icon"
    private const val CHANNEL="replay_ongoing"
    private const val NOTIFICATION=701
    private val expire=Runnable{if(!live.fresh()){live=SurfaceSnapshot();art=null;jpeg=null;notifySurfaces()}}
    private val update=Runnable{refreshNotification();updateTiles();updateComplications()}
    private val notificationManager get()=app.getSystemService(NotificationManager::class.java)
    fun init(c:Context){
        if(initialized)return
        initialized=true;app=c.applicationContext
        notificationManager?.createNotificationChannel(NotificationChannel(CHANNEL,"Replay playback",NotificationManager.IMPORTANCE_LOW).apply{setShowBadge(false)})
        runCatching{Wearable.getCapabilityClient(app).addListener(listener,WatchWire.PHONE)}
        refresh()
    }
    fun snapshot()=live.takeIf{it.fresh()}?:SurfaceSnapshot()
    fun artwork(hash:String):Bitmap?=art?.takeIf{hash.isNotEmpty()&&it.first==hash}?.second
    fun imageBytes(hash:String):ByteArray?=jpeg?.takeIf{hash.isNotEmpty()&&it.first==hash}?.second
    fun refresh(){
        if(!initialized)return
        val gen=++refreshGeneration
        runCatching{Wearable.getCapabilityClient(app).getCapability(WatchWire.PHONE,CapabilityClient.FILTER_REACHABLE)
            .addOnSuccessListener{if(gen==refreshGeneration)select(it,true)}.addOnFailureListener{if(gen==refreshGeneration)disconnect()}}
    }
    fun capabilities(info:CapabilityInfo){main.post{refreshGeneration++;select(info,true)}}
    private fun select(info:CapabilityInfo,fetch:Boolean){
        val nearby=info.nodes.filter{it.isNearby}.sortedBy{it.id}
        val next=(nearby.firstOrNull{it.id==selected}?:nearby.firstOrNull())?.id.orEmpty()
        if(next.isBlank()){disconnect();return}
        if(next!=selected){selected=next;live=SurfaceSnapshot();art=null;jpeg=null;notificationFingerprint="";notifySurfaces()}
        pending.values.toList().forEach{(nodeAndPath,bytes)->
            val split=nodeAndPath.indexOf('|');if(split>0&&nodeAndPath.substring(0,split)==selected)accept(selected,nodeAndPath.substring(split+1),bytes)
        };pending.clear()
        if(fetch){
            val node=selected
            Wearable.getDataClient(app).dataItems.addOnSuccessListener{buffer->
                try{if(node==selected)for(item in buffer){
                    val path=item.uri.path;val bytes=item.data
                    if(item.uri.host==node&&bytes!=null&&bytes.size in 1..WatchWire.MAX_BYTES&&(path==WatchWire.SURFACE||path==WatchWire.SURFACE_ART))accept(node,path!!,bytes)
                }}finally{buffer.release()}
            }
        }
    }
    private fun disconnect(){
        selected="";pending.clear();live=SurfaceSnapshot();art=null;jpeg=null;main.removeCallbacks(expire);notifySurfaces()
    }
    fun deleted(node:String,path:String){main.post{if(node==selected){if(path==WatchWire.SURFACE)disconnect()else{art=null;jpeg=null;notifySurfaces()}}}}
    fun receive(node:String,path:String,bytes:ByteArray){main.post{
        if(node==selected)accept(node,path,bytes)
        else{
            val k="$node|$path";pending[k]=k to bytes
            while(pending.size>8)pending.remove(pending.keys.first())
            refresh()
        }
    }}
    private fun rows(q:JSONObject,name:String):List<RemoteRow>{val a=q.optJSONArray(name)?:return emptyList();return(0 until minOf(3,a.length())).mapNotNull{i->a.optJSONObject(i)?.let{RemoteRow(it.optString("key").take(100),it.optString("title").take(128),it.optString("sub").take(96),false,it.optInt("index",-1))}}}
    private fun accept(node:String,path:String,bytes:ByteArray){
        val q=runCatching{JSONObject(String(bytes,Charsets.UTF_8))}.getOrNull()?:return
        if(q.optInt("v")!=WatchWire.VERSION)return
        if(path==WatchWire.SURFACE_ART){
            val hash=q.optString("artKey");val encoded=q.optString("image")
            if(hash.isBlank()){art=null;jpeg=null;notifySurfaces();return}
            if(hash.length!=64||encoded.length>32000||art?.first==hash)return
            val raw=runCatching{Base64.decode(encoded,Base64.NO_WRAP)}.getOrNull()?:return
            val bmp=runCatching{
                val b=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeByteArray(raw,0,raw.size,b)
                require(b.outWidth in 1..256&&b.outHeight in 1..256);BitmapFactory.decodeByteArray(raw,0,raw.size)
            }.getOrNull()?:return
            art=hash to bmp;jpeg=hash to raw;notifySurfaces();return
        }
        val epoch=q.optString("epoch");val seq=q.optLong("seq");val sent=q.optLong("sentAt")
        if(!WatchWire.validSession(epoch)||!WatchWire.validSeq(seq))return
        val old=live
        if(old.node==node&&(if(old.epoch==epoch)seq<=old.seq else sent<old.sentAt))return
        val next=SurfaceSnapshot(node,epoch,seq,sent,q.optString("key").take(100),q.optString("title").take(240),q.optString("artist").take(160),q.optString("format").take(16),q.optString("artKey"),
            q.optBoolean("ready"),q.optBoolean("playing"),q.optBoolean("previous"),q.optBoolean("next"),q.optBoolean("favorite"),q.optBoolean("favoriteKnown"),q.optInt("volume"),q.optInt("maxVolume"),
            q.optLong("position").coerceAtLeast(0),q.optLong("duration").coerceAtLeast(0),q.optDouble("speed",1.0).toFloat().coerceIn(0.1f,4f),rows(q,"upNext"),rows(q,"recent"))
        if(!next.fresh())return
        live=next;snapshots++
        main.removeCallbacks(expire)
        val lifetime=if(next.playing)WatchWire.surfaceLifetime(next.position,next.duration,next.speed)else 86400000L
        main.postDelayed(expire,(lifetime-(System.currentTimeMillis()-sent)).coerceAtLeast(1L)+100)
        notifySurfaces()
    }
    private fun notifySurfaces(){display=snapshot();main.removeCallbacks(update);main.postDelayed(update,150)}
    fun refreshNotification(){
        if(!initialized)return
        val s=snapshot()
        if(!WatchSettings.ongoing(app)||!s.playing||s.key.isBlank()||Build.VERSION.SDK_INT>=33&&app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            notificationFingerprint="";notificationManager?.cancel(NOTIFICATION);return
        }
        val fingerprint="${s.node}|${s.epoch}|${s.key}|${s.title}|${s.artist}|${s.sentAt}"
        if(fingerprint==notificationFingerprint)return
        val open=PendingIntent.getActivity(app,701,Intent(app,WatchActivity::class.java).putExtra("screen","now").addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val remaining=(WatchWire.surfaceLifetime(s.position,s.duration,s.speed)-(System.currentTimeMillis()-s.sentAt)).coerceAtLeast(1000L)
        val b=NotificationCompat.Builder(app,CHANNEL).setSmallIcon(R.drawable.complication).setContentTitle(s.title.ifBlank{"Replay Watch"})
            .setContentText(s.artist).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setTimeoutAfter(remaining)
        runCatching{
            OngoingActivity.Builder(app,NOTIFICATION,b).setStaticIcon(R.drawable.complication).setTouchIntent(open).setTitle("Replay Watch").build().apply(app)
            notificationManager?.notify(NOTIFICATION,b.build());notificationFingerprint=fingerprint
        }
    }
    private fun changed(key:String,value:String)=lastKeys.put(key,value)!=value
    private fun updateTiles(){
        val s=snapshot();val artReady=imageBytes(s.artKey)!=null
        val states=listOf(
            ReplayTile::class.java to "${s.node}|${s.ready}|${s.key}|${s.title}|${s.artist}|${s.playing}|${s.previous}|${s.next}|${s.favoriteKnown}|${s.favorite}|${s.artKey}|$artReady",
            ReplayQuickTile::class.java to "${s.node}|${s.ready}",
            ReplayQueueTile::class.java to "${s.node}|${s.key}|${s.queue}",
            ReplayRecentTile::class.java to "${s.node}|${s.ready}|${s.recent}")
        for((c,v) in states)if(changed(c.name,v))runCatching{TileService.getUpdater(app).requestUpdate(c)}
    }
    private fun updateComplications(){
        val s=snapshot();val base="${s.node}|${s.key}"
        val states=listOf(ReplayPlayComplication::class.java to "$base|${s.playing}",ReplayNextComplication::class.java to "$base|${s.next}",
            ReplayPreviousComplication::class.java to "$base|${s.previous}",ReplayFavoriteComplication::class.java to "$base|${s.favoriteKnown}|${s.favorite}",
            ReplayNowComplication::class.java to "$base|${s.title}|${s.artist}|${s.artKey}|${imageBytes(s.artKey)!=null}",ReplayVolumeComplication::class.java to "$base|${s.volume}|${s.maxVolume}")
        for((c,v) in states)if(changed(c.name,v))runCatching{ComplicationDataSourceUpdateRequester.create(app,ComponentName(app,c)).requestUpdateAll()}
    }
    fun execute(action:SurfaceAction,done:(Boolean)->Unit){main.post{
        // A nearby phone is checked again by the foreground/one-shot message client.
        fun run(){WatchRemote.get(app).performSurface(action){ok->done(ok);notifySurfaces()}}
        if(action.node==selected&&snapshot().fresh())run()
        else {
            var waiting=true
            val timeout=Runnable{if(waiting){waiting=false;done(false)}}
            main.postDelayed(timeout,1200)
            Wearable.getCapabilityClient(app).getCapability(WatchWire.PHONE,CapabilityClient.FILTER_REACHABLE)
                .addOnSuccessListener{info->if(waiting){waiting=false;main.removeCallbacks(timeout);if(info.nodes.any{it.isNearby&&it.id==action.node})run()else done(false)}}
                .addOnFailureListener{if(waiting){waiting=false;main.removeCallbacks(timeout);done(false)}}
        }
    }}
}
/** Taps dispatch an explicit immutable internal PendingIntent. The receiver cannot be called by another app. */
class WatchSurfaceActionReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        val action=SurfaceAction.decode(intent.getStringExtra("action").orEmpty())?:return
        val pending=goAsync()
        SurfaceHub.execute(action){pending.finish()}
    }
}
