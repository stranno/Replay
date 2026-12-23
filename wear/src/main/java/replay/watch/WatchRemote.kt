package replay.watch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import replay.wire.WatchWire
import java.util.UUID

internal data class RemoteState(
    val key:String="",val title:String="",val artist:String="",val format:String="",val ready:Boolean=false,
    val favorite:Boolean=false,val favoriteKnown:Boolean=false,val position:Long=0,val duration:Long=0,
    val playing:Boolean=false,val advancing:Boolean=false,val buffering:Boolean=false,val speed:Float=1f,
    val previous:Boolean=false,val next:Boolean=false,val seek:Boolean=false,val index:Int=-1,val queueSize:Int=0,
    val shuffle:Boolean=false,val repeat:Int=0,val volume:Int=0,val maxVolume:Int=0,val artKey:String="",val error:String="",
    val received:Long=0
){
    fun at(now:Long)=WatchWire.position(position,now-received,duration,advancing,speed)
}
internal data class RemoteRow(val key:String,val title:String,val sub:String,val folder:Boolean,val index:Int)
internal data class RemotePage(val group:String="",val page:Int=0,val total:Int=0,val rows:List<RemoteRow> = emptyList())
internal data class WatchDebug(val sent:Int=0,val received:Int=0,val failed:Int=0,val lastRtt:Long=-1,val bytesIn:Long=0,val bytesOut:Long=0)
/** One foreground/short-lived command session per process. External actions borrow it. */
internal class WatchRemote private constructor(context:Context):MessageClient.OnMessageReceivedListener,CapabilityClient.OnCapabilityChangedListener{
    companion object {
        @Volatile private var instance:WatchRemote?=null
        fun get(c:Context):WatchRemote=instance?:synchronized(this){instance?:WatchRemote(c.applicationContext).also{instance=it}}
    }
    private var foreground=false
    private data class External(val action:SurfaceAction,val done:(Boolean)->Unit,var id:Long=0)
    private var external:External?=null
    private val externalTimeout=Runnable{finishExternal(false)}
    fun attach(){foreground=true;start()}
    fun detach(){foreground=false;if(external==null)stop()}
    fun performSurface(action:SurfaceAction,done:(Boolean)->Unit){
        if(external!=null){done(false);return}
        external=External(action,done)
        handler.postDelayed(externalTimeout,8000)
        if(!running)start() else if(connected)dispatchExternal() else discover()
    }
    private fun dispatchExternal(){
        val pending=external?:return
        if(pending.id!=0L||!connected)return
        if(pending.action.node!=node){finishExternal(false);return}
        val id=send(pending.action.op,JSONObject(pending.action.args))
        if(id==0L)finishExternal(false)else pending.id=id
    }
    private fun finishExternal(ok:Boolean){
        val pending=external?:return
        external=null;handler.removeCallbacks(externalTimeout)
        try{pending.done(ok)}finally{if(!foreground)stop()}
    }
    private val app=context.applicationContext
    private val handler=Handler(Looper.getMainLooper())
    private val messages=Wearable.getMessageClient(app)
    private val capabilities=Wearable.getCapabilityClient(app)
    private var running=false
    private var activation=0L
    private var token=""
    private var node:String?=null
    private var serial=0L
    private var subscribeId=0L
    private var seq=0L
    private var epoch=""
    private var lastPacket=0L
    private var pendingPage=0L
    private var pendingAt=0L
    private val times=LinkedHashMap<Long,Long>()
    private var loadedArtKey=""
    var state by mutableStateOf(RemoteState());private set
    var image by mutableStateOf<Bitmap?>(null);private set
    var connected by mutableStateOf(false);private set
    var status by mutableStateOf("Connecting to phone…");private set
    var page by mutableStateOf(RemotePage());private set
    var pageLoading by mutableStateOf(false);private set
    var notice by mutableStateOf("");private set
    var debug by mutableStateOf(WatchDebug());private set
    private fun now()=SystemClock.elapsedRealtime()
    private val renew=object:Runnable{override fun run(){
        if(!running)return
        discover()
        handler.postDelayed(this,WatchWire.RENEW_MS)
    }}
    private val timeout=object:Runnable{override fun run(){
        if(!running)return
        if(connected&&now()-lastPacket>WatchWire.STALE_MS){connected=false;status="Phone disconnected";state=state.copy(advancing=false)}
        if(pageLoading&&now()-pendingAt>9000){pageLoading=false;pendingPage=0;notice="Phone did not return this page"}
        handler.postDelayed(this,3000)
    }}

    fun start(){
        if(running)return
        running=true;token=UUID.randomUUID().toString();serial=0;seq=0;epoch="";subscribeId=0;lastPacket=0;node=null
        pendingPage=0;pageLoading=false;times.clear();connected=false;status="Connecting to phone…";notice=""
        val generation=++activation
        messages.addListener(this).addOnCompleteListener{task->
            if(!running||activation!=generation)return@addOnCompleteListener
            if(task.isSuccessful){
                capabilities.addListener(this,WatchWire.PHONE)
                handler.post(renew)
            }else status="Wear Data Layer unavailable"
        }
        handler.post(timeout)
    }
    fun stop(){
        if(!running)return
        send("unsubscribe",allowDisconnected=true)
        running=false;connected=false;node=null
        handler.removeCallbacksAndMessages(null)
        messages.removeListener(this);capabilities.removeListener(this,WatchWire.PHONE)
        state=state.copy(position=state.at(now()),advancing=false)
    }
    fun retry(){if(running)discover()}
    fun clearNotice(){notice=""}
    private fun discover(){
        val t=token
        capabilities.getCapability(WatchWire.PHONE,CapabilityClient.FILTER_REACHABLE).addOnSuccessListener{info->
            if(running&&token==t)select(info)
        }.addOnFailureListener{if(running&&token==t){connected=false;status="Could not find Replay on phone"}}
    }
    override fun onCapabilityChanged(info:CapabilityInfo){handler.post{if(running)select(info)}}
    private fun select(info:CapabilityInfo){
        val nearby=info.nodes.filter{it.isNearby}.sortedBy{it.id}
        val requested=external?.action?.node
        val chosen=if(requested!=null)nearby.firstOrNull{it.id==requested}else nearby.firstOrNull{it.id==node}?:nearby.firstOrNull()
        if(chosen==null){node=null;connected=false;status="No nearby Replay phone";state=state.copy(position=state.at(now()),advancing=false);finishExternal(false);return}
        if(node==chosen.id&&external?.id?.let{it!=0L}==true)return
        if(node!=chosen.id){
            node=chosen.id;token=UUID.randomUUID().toString();serial=0;seq=0;epoch="";times.clear();connected=false
            status="Connecting…";pendingPage=0;pageLoading=false;state=RemoteState();image=null;loadedArtKey=""
        }
        subscribeId=send("subscribe",JSONObject().put("artKey",loadedArtKey).put("surfaces",true),true)
        val attempt=subscribeId;val t=token
        handler.postDelayed({
            if(running&&token==t&&subscribeId==attempt&&!connected){status="Phone not responding — tap Retry"}
        },7000)
    }

    private fun send(op:String,params:JSONObject=JSONObject(),allowDisconnected:Boolean=false):Long{
        val dest=node?:return 0
        if(!running||(!connected&&!allowDisconnected))return 0
        val id=++serial
        params.put("v",WatchWire.VERSION).put("session",token).put("id",id).put("op",op)
        val bytes=params.toString().toByteArray(Charsets.UTF_8)
        if(bytes.size>WatchWire.MAX_REQUEST)return 0
        times[id]=now();while(times.size>32)times.remove(times.keys.first())
        debug=debug.copy(sent=debug.sent+1,bytesOut=debug.bytesOut+bytes.size)
        val t=token
        messages.sendMessage(dest,WatchWire.REQUEST,bytes).addOnFailureListener{
            if(running&&token==t){debug=debug.copy(failed=debug.failed+1);notice="Command not delivered";if(pendingPage==id){pageLoading=false;pendingPage=0};if(external?.id==id)finishExternal(false)}
        }
        return id
    }
    fun command(op:String,params:JSONObject=JSONObject()){if(send(op,params)==0L)notice="Phone disconnected"}
    fun browse(group:String,page:Int=0){
        if(!WatchWire.validPage(page))return
        this.page=RemotePage(group,page)
        pendingPage=send("browse",JSONObject().put("group",group).put("page",page))
        pendingAt=now();pageLoading=pendingPage>0
        if(!pageLoading)notice="Phone disconnected"
    }
    fun queue(page:Int=0){
        if(!WatchWire.validPage(page))return
        this.page=RemotePage("queue",page)
        pendingPage=send("queue",JSONObject().put("page",page))
        pendingAt=now();pageLoading=pendingPage>0
        if(!pageLoading)notice="Phone disconnected"
    }
    override fun onMessageReceived(event:MessageEvent){
        if(event.path!=WatchWire.RESPONSE||event.data.size !in 1..WatchWire.MAX_BYTES)return
        val p=runCatching{JSONObject(String(event.data,Charsets.UTF_8))}.getOrNull()?:return
        handler.post{
            if(!running||event.sourceNodeId!=node||p.optString("session")!=token||p.optInt("v")!=WatchWire.VERSION)return@post
            val type=p.optString("type");val req=p.optLong("request");val time=times.remove(req)
            val nextEpoch=p.optString("epoch")
            if(!WatchWire.validSession(nextEpoch))return@post
            if(epoch!=nextEpoch){
                if(type!="state"||(req!=subscribeId&&epoch.isNotEmpty()))return@post
                epoch=nextEpoch;seq=0
            }
            lastPacket=now()
            debug=debug.copy(received=debug.received+1,bytesIn=debug.bytesIn+event.data.size,lastRtt=time?.let{now()-it}?:debug.lastRtt)
            when(type){
                "state"->{
                    val order=p.optLong("seq")
                    if(order<=seq)return@post
                    seq=order;connected=true;status=""
                    state=RemoteState(key=p.optString("key"),title=p.optString("title"),artist=p.optString("artist"),format=p.optString("format"),
                        ready=p.optBoolean("ready"),favorite=p.optBoolean("favorite"),favoriteKnown=p.optBoolean("favoriteKnown"),
                        position=p.optLong("position").coerceAtLeast(0),duration=p.optLong("duration").coerceAtLeast(0),
                        playing=p.optBoolean("playing"),advancing=p.optBoolean("advancing"),buffering=p.optBoolean("buffering"),
                        speed=p.optDouble("speed",1.0).toFloat().coerceIn(0.1f,4f),
                        previous=p.optBoolean("previous"),next=p.optBoolean("next"),seek=p.optBoolean("seek"),
                        index=p.optInt("index",-1),queueSize=p.optInt("queueSize").coerceAtLeast(0),shuffle=p.optBoolean("shuffle"),
                        repeat=p.optInt("repeat").coerceIn(0,2),volume=p.optInt("volume"),maxVolume=p.optInt("maxVolume"),
                        artKey=p.optString("artKey"),error=p.optString("error"),received=now())
                    if(external?.id==req&&req>0)finishExternal(true) else dispatchExternal()
                }
                "art"->{
                    val hash=p.optString("artKey")
                    val encoded=p.optString("image")
                    if(hash.length!=64||encoded.length>32000)return@post
                    val bitmap=runCatching{
                        val bytes=Base64.decode(encoded,Base64.NO_WRAP)
                        val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                        BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
                        require(opts.outWidth in 1..256&&opts.outHeight in 1..256)
                        BitmapFactory.decodeByteArray(bytes,0,bytes.size)
                    }.getOrNull()?:return@post
                    loadedArtKey=hash;image=bitmap
                }
                "browse","queue"->{
                    if(req!=pendingPage)return@post
                    val items=p.optJSONArray("rows")?:return@post
                    val rows=(0 until minOf(items.length(),WatchWire.PAGE)).mapNotNull{i->
                        items.optJSONObject(i)?.let{RemoteRow(it.optString("key"),it.optString("title"),it.optString("sub"),it.optBoolean("folder"),it.optInt("index",-1))}
                    }
                    page=RemotePage(p.optString("group"),p.optInt("page"),p.optInt("total"),rows)
                    pendingPage=0;pageLoading=false
                }
                "error"->{
                    notice=p.optString("message","Phone rejected request").take(160)
                    if(req==pendingPage){pendingPage=0;pageLoading=false}
                    if(external?.id==req&&req>0)finishExternal(false)
                }
            }
        }
    }
    fun currentArtwork():Bitmap?=image?.takeIf{loadedArtKey==state.artKey&&state.artKey.isNotEmpty()} ?: SurfaceHub.artwork(state.artKey)
}
