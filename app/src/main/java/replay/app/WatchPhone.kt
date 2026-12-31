package replay.app

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONArray
import org.json.JSONObject
import replay.wire.WatchWire
import java.io.ByteArrayOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** GMS Data Layer authenticates the identical package and certificate on both devices.
 * The service uses the exact message path; never expose an HTTP endpoint or a new media browser. */
class WatchMessageService : WearableListenerService() {
    override fun onMessageReceived(event:MessageEvent) {
        if(event.path==WatchWire.REQUEST && event.data.size in 1..WatchWire.MAX_REQUEST)
            WatchPhone.receive(event.sourceNodeId,event.data)
    }
}

@UnstableApi
internal object WatchPhone {
    private lateinit var context:Context
    private val main=Handler(Looper.getMainLooper())
    private val worker=ThreadPoolExecutor(1,1,15L,TimeUnit.SECONDS,ArrayBlockingQueue(16)).apply{allowCoreThreadTimeOut(true)}
    private val revision=AtomicLong()
    private data class Lease(val token:String,var seen:Long,val order:WatchWire.CommandOrder=WatchWire.CommandOrder(),var art:String="")
    private val leases=LinkedHashMap<String,Lease>()
    @Volatile private var interested=false
    private var sequence=0L
    private var surfaceNodes=emptySet<String>()
    private var surfaceFingerprint=""
    private var surfaceArt=""
    private var surfaceLastAt=0L
    private var surfacePosition=0L
    private var surfaceAdvancing=false
    private var surfaceSpeed=1f
    private var surfaceDuration=0L
    private var recentMarker=""
    private var recentLoading=false
    private var surfaceRecent=emptyList<JSONObject>()
    private var surfaceRecentAccount=0L
    private val surfaceListener=CapabilityClient.OnCapabilityChangedListener{info->main.post{surfaceCapability(info)}}
    private val epoch=java.util.UUID.randomUUID().toString()
    private var restoreAt=-60000L
    private var detail:Detail?=null
    private var loadingDetail=""
    private var loadGeneration=0L
    private var staleDetail=false
    private var lastDetailAttempt=0L
    // Accessed only by the serial worker; reuse quality grouping between browse requests.
    private data class Projection(val account:Long,val revision:Long,val saver:Boolean,val catalog:RecordingCatalog)
    private var projection:Projection?=null
    private data class Detail(val key:String,val format:String,val favorite:Boolean,val image:String,val imageKey:String,val favoriteAliases:Set<String>)
    private val publishTask=Runnable{publish()}
    private val leaseExpiry:Runnable=Runnable{prune();scheduleExpiry()}

    fun init(c:Context) {
        context=c.applicationContext
        runCatching{
            val capability=Wearable.getCapabilityClient(context)
            capability.addListener(surfaceListener,WatchWire.WATCH)
            capability.getCapability(WatchWire.WATCH,CapabilityClient.FILTER_REACHABLE).addOnSuccessListener{surfaceCapability(it)}
        }
        Indexer.observe{
            revision.incrementAndGet()
            if(interested)main.post{
                // Only revisit missing artwork, and not for every indexed song.
                if((detail==null||detail?.imageKey.isNullOrEmpty())&&now()-lastDetailAttempt>=10000L){
                    staleDetail=true;playerChanged()
                }
            }
        }
        Telegram.observe{if(interested)main.post{staleDetail=true;playerChanged()}}
        PersonalStore.observe{
            if(interested)main.post{
                if(surfaceNodes.isNotEmpty()&&recentSignature()!=recentMarker)playerChanged()
                val d=detail
                if(d!=null&&d.favorite!=d.favoriteAliases.any{it in PersonalStore.current(Telegram.accountId).favorites}){
                    detail=d.copy(favorite=!d.favorite);playerChanged()
                }
            }
        }
    }

    private fun now()=SystemClock.elapsedRealtime()
    private fun surfaceCapability(info:CapabilityInfo){
        val nodes=info.nodes.filter{it.isNearby}.map{it.id}.toSet()
        if(nodes==surfaceNodes)return
        surfaceNodes=nodes;surfaceFingerprint="";surfaceArt="";recentMarker="";surfaceRecent=emptyList()
        prune()
        if(nodes.isNotEmpty())playerChanged()
    }
    private fun prune(){
        val was=interested
        leases.entries.removeAll{!WatchWire.live(now()-it.value.seen)}
        interested=leases.isNotEmpty()||surfaceNodes.isNotEmpty()
        if(was&&!interested){
            detail=null;loadingDetail="";loadGeneration++
            main.removeCallbacks(publishTask)
            runCatching{worker.execute{projection=null}}
        }
    }
    private fun scheduleExpiry(){
        main.removeCallbacks(leaseExpiry)
        if(leases.isNotEmpty())main.postDelayed(leaseExpiry,(leases.values.minOf{it.seen}+WatchWire.LEASE_MS-now()).coerceAtLeast(1L))
    }
    private fun current(node:String,token:String)=leases[node]?.takeIf{it.token==token&&WatchWire.live(now()-it.seen)}
    private fun response(node:String,lease:Lease,type:String,request:Long=0,body:JSONObject=JSONObject()){
        if(current(node,lease.token)!==lease)return
        body.put("v",WatchWire.VERSION).put("session",lease.token).put("type",type).put("request",request).put("epoch",epoch)
        val data=body.toString().toByteArray(Charsets.UTF_8)
        if(data.size<=WatchWire.MAX_BYTES)Wearable.getMessageClient(context).sendMessage(node,WatchWire.RESPONSE,data)
            .addOnFailureListener{if(Diagnostics.enabled)Diagnostics.event("Watch: send failed")}
    }
    private fun error(node:String,lease:Lease,request:Long,message:String)=response(node,lease,"error",request,JSONObject().put("message",message))
    fun receive(node:String,data:ByteArray){
        if(!::context.isInitialized||node.isBlank()||node.length>128)return
        val packet=runCatching{JSONObject(String(data,Charsets.UTF_8))}.getOrNull()?:return
        val token=packet.optString("session");val id=packet.optLong("id");val op=packet.optString("op")
        if(packet.optInt("v")!=WatchWire.VERSION||!WatchWire.validSession(token)||!WatchWire.validSeq(id)||!WatchWire.validOp(op))return
        main.post{dispatch(node,token,id,op,packet)}
    }
    private fun dispatch(node:String,token:String,id:Long,op:String,q:JSONObject){
        prune()
        if(op=="subscribe"){
            val previous=leases[node]
            if(previous==null&&leases.size>=4)leases.remove(leases.keys.first())
            val lease=if(previous!=null&&previous.token==token)previous else Lease(token,now())
            if(!lease.order.accept(id,op))return
            lease.seen=now()
            if(q.optString("artKey")!=lease.art)lease.art=""
            leases[node]=lease;interested=true;scheduleExpiry()
            if(!Telegram.hasClient()&&now()-restoreAt>30000){
                restoreAt=now()
                runCatching{worker.execute{runCatching{Telegram.restoreStored(context)};main.post{playerChanged()}}}
            }
            if(q.optBoolean("surfaces")&&surfaceNodes.isEmpty())runCatching{
                Wearable.getCapabilityClient(context).getCapability(WatchWire.WATCH,CapabilityClient.FILTER_REACHABLE).addOnSuccessListener{surfaceCapability(it)}
            }
            publish(node,id)
            return
        }
        val lease=current(node,token)?:return
        if(!lease.order.accept(id,op))return
        lease.seen=now();scheduleExpiry()
        if(op=="unsubscribe"){leases.remove(node);prune();scheduleExpiry();return}
        Diagnostics.event("Watch: "+op)
        if(op=="browse"){browse(node,lease,id,q);return}
        if(op=="playGroup"||op=="resume"){playGroup(node,lease,id,q,op=="resume");return}
        if(op=="queue"){queue(node,lease,id,q.optInt("page",-1));return}
        if(op=="volume"){
            val delta=q.optInt("delta",0)
            if(delta !in -3..3||delta==0){error(node,lease,id,"Invalid volume");return}
            runCatching{val audio=context.getSystemService(AudioManager::class.java);repeat(kotlin.math.abs(delta)){audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC,if(delta>0)AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,0)}}
            publish(node,id);return
        }
        if(Downloads.isClearing){error(node,lease,id,"Cache cleanup in progress");return}
        val p=PlaybackService.watchPlayer()
        if(p==null||p.currentMediaItem==null||!validKey(p.currentMediaItem?.mediaId.orEmpty())){
            error(node,lease,id,"No active track. Open Library to play.");return
        }
        val key=p.currentMediaItem!!.mediaId
        if(q.has("expectedKey")&&q.optString("expectedKey")!=key){error(node,lease,id,"Track changed; try again");return}
        when(op){
            "play","pause"->{
                val play=op=="play"
                if(play&&p.playbackState==Player.STATE_ENDED){p.seekTo(0);p.play()}
                else if(play&&p.playbackState==Player.STATE_IDLE){p.prepare();p.play()}
                else if(play!=p.playWhenReady){
                    if(PlaybackService.advanced()?.toggleFade()!=true){if(play)p.play()else p.pause()}
                }
            }
            "previous"->if(p.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))p.seekToPreviousMediaItem()
            "next"->if(p.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))p.seekToNextMediaItem()
            "seek"->{
                val pos=q.optLong("position",-1)
                if(q.optString("key")!=key||pos<0||p.duration<=0||!p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)){error(node,lease,id,"Track changed or seek unavailable");return}
                p.seekTo(pos.coerceAtMost(p.duration))
            }
            "jump"->{
                val index=q.optInt("index",-1)
                if(index !in 0 until p.mediaItemCount||!WatchWire.matches(q.optString("key"),p.getMediaItemAt(index).mediaId,index,p.mediaItemCount)||!validKey(q.optString("key"))){error(node,lease,id,"Queue changed; refresh it");return}
                p.seekToDefaultPosition(index);p.play()
            }
            "favorite"->{
                if(q.optString("key")!=key){error(node,lease,id,"Track changed");return}
                favorite(node,lease,id,key,q.optBoolean("on"));return
            }
            "shuffle"->p.shuffleModeEnabled=q.optBoolean("on")
            "repeat"->{val mode=q.optInt("mode",-1);if(mode in 0..2)p.repeatMode=mode else {error(node,lease,id,"Invalid repeat mode");return}}
            else->{error(node,lease,id,"Unsupported action");return}
        }
        publish(node,id)
    }
    private fun validKey(key:String)=Telegram.accountId!=0L&&Telegram.isReady()&&PersonalStore.validTrack(Telegram.accountId,key)
    fun playerChanged(){
        if(!interested)return
        main.removeCallbacks(publishTask)
        main.postDelayed(publishTask,90L)
    }
    private fun publish(only:String?=null,request:Long=0){
        prune();if(!interested)return
        val p=PlaybackService.watchPlayer()
        val key=p?.currentMediaItem?.mediaId?.takeIf(::validKey).orEmpty()
        val active=p?.takeIf{key.isNotEmpty()}
        if(detail?.key!=key){detail=null;staleDetail=true}
        if(key.isNotBlank()&&(detail==null||staleDetail)&&loadingDetail!=key)loadDetail(key)
        val d=detail?.takeIf{it.key==key}
        val audio=context.getSystemService(AudioManager::class.java)
        val seq=++sequence
        val state=JSONObject().put("seq",seq).put("ready",Telegram.isReady()&&Telegram.accountId!=0L)
                .put("key",key).put("title",active?.mediaMetadata?.title?.toString()?.take(240).orEmpty())
                .put("artist",active?.mediaMetadata?.artist?.toString()?.take(160).orEmpty())
                .put("format",d?.format.orEmpty()).put("favorite",d?.favorite?:false).put("favoriteKnown",d!=null)
                .put("position",active?.currentPosition?.coerceAtLeast(0L)?:0L).put("duration",active?.duration?.coerceAtLeast(0L)?:0L)
                .put("playing",active!=null&&active.playWhenReady&&active.playerError==null&&active.playbackState in listOf(Player.STATE_READY,Player.STATE_BUFFERING))
                .put("advancing",active?.isPlaying==true).put("buffering",active?.playbackState==Player.STATE_BUFFERING)
                .put("speed",active?.playbackParameters?.speed?.toDouble()?:1.0)
                .put("previous",active?.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)==true)
                .put("next",active?.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)==true)
                .put("seek",active?.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)==true)
                .put("index",active?.currentMediaItemIndex?:-1).put("queueSize",active?.mediaItemCount?:0)
                .put("shuffle",active?.shuffleModeEnabled?:false).put("repeat",active?.repeatMode?:0)
                .put("volume",runCatching{audio?.getStreamVolume(AudioManager.STREAM_MUSIC)?:0}.getOrDefault(0))
                .put("maxVolume",runCatching{audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?:0}.getOrDefault(0))
                .put("error",active?.playerError?.errorCodeName.orEmpty()).put("artKey",d?.imageKey.orEmpty())
        if(surfaceNodes.isNotEmpty())publishSurface(state,active,d)
        for((node,lease) in leases.toMap()){
            if(only!=null&&node!=only)continue
            response(node,lease,"state",request,JSONObject(state.toString()))
            if(d!=null&&d.imageKey.isNotEmpty()&&lease.art!=d.imageKey){
                // Artwork is separate from the small state packet, at most once per lease/image.
                lease.art=d.imageKey
                response(node,lease,"art",0,JSONObject().put("key",key).put("artKey",d.imageKey).put("image",d.image))
            }
        }
    }
    /** One bounded, replace-in-place snapshot; no position timer or queued mutations. */
    private fun publishSurface(state:JSONObject,p:Player?,d:Detail?){
        val key=state.optString("key")
        val queue=mutableListOf<JSONObject>()
        if(p!=null){
            val timeline=p.currentTimeline;val seen=mutableSetOf(p.currentMediaItemIndex);var i=p.currentMediaItemIndex
            repeat(3){
                if(i in 0 until timeline.windowCount){
                    i=timeline.getNextWindowIndex(i,p.repeatMode,p.shuffleModeEnabled)
                    if(i in 0 until p.mediaItemCount&&seen.add(i)){
                        val m=p.getMediaItemAt(i)
                        if(validKey(m.mediaId))queue.add(row(m.mediaId,m.mediaMetadata.title?.toString().orEmpty(),m.mediaMetadata.artist?.toString().orEmpty(),index=i))
                    }
                }
            }
        }
        if(surfaceRecentAccount!=Telegram.accountId){surfaceRecent=emptyList();recentMarker="";surfaceRecentAccount=Telegram.accountId}
        if(!state.optBoolean("ready")){surfaceRecent=emptyList();recentMarker=""}else loadSurfaceRecent()
        val data=JSONObject(state.toString()).put("v",WatchWire.VERSION).put("epoch",epoch)
            .put("recent",JSONArray(surfaceRecent)).put("upNext",JSONArray(queue))
        val pos=state.optLong("position");val duration=state.optLong("duration")
        val marker=JSONObject(data.toString()).apply{remove("seq");remove("position")}.toString()
        val elapsed=now()-surfaceLastAt
        val predicted=surfacePosition+if(surfaceAdvancing)(elapsed.coerceAtLeast(0)*surfaceSpeed).toLong()else 0L
        val seek=kotlin.math.abs(pos-predicted.coerceAtMost(if(surfaceDuration>0)surfaceDuration else Long.MAX_VALUE))>2500
        if(marker!=surfaceFingerprint||seek){
            data.put("sentAt",System.currentTimeMillis())
            val bytes=data.toString().toByteArray(Charsets.UTF_8)
            if(bytes.size<=WatchWire.MAX_BYTES){
                surfaceFingerprint=marker;surfaceLastAt=now();surfacePosition=pos;surfaceDuration=duration
                surfaceAdvancing=state.optBoolean("advancing");surfaceSpeed=state.optDouble("speed",1.0).toFloat()
                Wearable.getDataClient(context).putDataItem(PutDataRequest.create(WatchWire.SURFACE).setData(bytes).setUrgent())
                    .addOnFailureListener{main.post{surfaceFingerprint=""}}
            }
        }
        val art=d?.imageKey.orEmpty()
        if(art!=surfaceArt){
            surfaceArt=art
            val payload=JSONObject().put("v",WatchWire.VERSION).put("key",key).put("artKey",art).put("image",d?.image.orEmpty())
            Wearable.getDataClient(context).putDataItem(PutDataRequest.create(WatchWire.SURFACE_ART).setData(payload.toString().toByteArray(Charsets.UTF_8)).setUrgent())
                .addOnFailureListener{main.post{surfaceArt=""}}
        }
    }
    private fun recentSignature():String{
        val account=Telegram.accountId;val view=PersonalStore.current(account)
        return "$account|${RecordingCatalog.saver()}|${view.history.firstOrNull()?.id.orEmpty()}"
    }
    /** Resolve at most three history entries on the existing serial library worker, only on changes. */
    private fun loadSurfaceRecent(){
        val stamp=recentSignature();if(recentLoading||stamp==recentMarker)return
        val account=Telegram.accountId;if(account==0L)return
        recentLoading=true
        try{worker.execute{
            val result=runCatching{
                val catalog=model(account);val view=catalog.project(PersonalStore.ensure(account))
                groupTracks("recent",catalog,view).orEmpty().take(3).map{row(it.key,it.title,it.artist)}
            }.getOrNull()
            main.post{
                recentLoading=false
                if(account==Telegram.accountId&&surfaceNodes.isNotEmpty()&&result!=null){
                    recentMarker=stamp;surfaceRecent=result;playerChanged()
                }
            }
        }}catch(_:Exception){recentLoading=false}
    }
    private fun model(account:Long):RecordingCatalog{
        val rev=revision.get();val saver=RecordingCatalog.saver()
        val old=projection
        if(old!=null&&old.account==account&&old.revision==rev&&old.saver==saver)return old.catalog
        return RecordingCatalog(Library.tracks(account),saver).also{projection=Projection(account,rev,saver,it)}
    }
    private fun image(t:Track):Pair<String,String>{
        val file=ArtCache.find(t)?:return "" to ""
        return runCatching{
            val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeFile(file.path,options)
            if(options.outWidth<=0||options.outHeight<=0)return "" to ""
            var sample=1
            while(maxOf(options.outWidth,options.outHeight)/sample>384)sample*=2
            val bmp=BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inSampleSize=sample})?:return "" to ""
            // Prefer a small but recognizable image. Keep even the worst-case payload below 12 KiB.
            val bytes=try{
                var result:ByteArray?=null
                for((limit,quality) in listOf(WatchWire.ART_TARGET to 78,WatchWire.ART_TARGET to 66,128 to 72,96 to 68)){
                    val edge=minOf(limit,bmp.width,bmp.height)
                    val scaled=Bitmap.createScaledBitmap(bmp,edge,edge,true)
                    val encoded=try{
                        ByteArrayOutputStream().use{out->
                            if(scaled.compress(Bitmap.CompressFormat.JPEG,quality,out))out.toByteArray()else ByteArray(0)
                        }
                    }finally{if(scaled!==bmp)scaled.recycle()}
                    if(encoded.size in 1..WatchWire.ART_BUDGET){result=encoded;break}
                }
                result
            }finally{bmp.recycle()}?:return "" to ""
            val hash=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){ "%02x".format(it.toInt() and 255) }
            hash to Base64.encodeToString(bytes,Base64.NO_WRAP)
        }.getOrDefault("" to "")
    }
    private fun loadDetail(key:String){
        val account=Telegram.accountId;val generation=++loadGeneration
        loadingDetail=key;staleDetail=false;lastDetailAttempt=now()
        try{worker.execute{
            val result=runCatching{
                val track=Library.track(key)?:return@runCatching null
                val catalog=model(account)
                val aliases=catalog.aliases(key).toSet()
                val personal=PersonalStore.ensure(account)
                val fav=personal.favorites.any{it in aliases}
                val (hash,encoded)=image(track)
                Detail(key,track.formatLabel,fav,encoded,hash,aliases)
            }.getOrNull()
            main.post{
                if(generation!=loadGeneration)return@post
                loadingDetail=""
                if(interested&&account==Telegram.accountId&&PlaybackService.watchPlayer()?.currentMediaItem?.mediaId==key){
                    detail=result
                    // A missing physical row is not a reason to loop on the main thread.
                    if(result!=null)playerChanged()
                }
            }
        }}catch(_:Exception){loadingDetail=""}
    }
    private fun favorite(node:String,lease:Lease,id:Long,key:String,on:Boolean){
        val account=Telegram.accountId
        try{worker.execute{
            val result=runCatching{
                val catalog=model(account)
                require(Library.track(key)!=null)
                catalog.canonical(key) to catalog.aliases(key)
            }.getOrNull()
            main.post{
                if(current(node,lease.token)!==lease||account!=Telegram.accountId||PlaybackService.watchPlayer()?.currentMediaItem?.mediaId!=key)return@post
                if(result==null){error(node,lease,id,"Track unavailable");return@post}
                PersonalStore.change(account){
                    if(on)PersonalStore.favorite(account,result.first,true)
                    else result.second.forEach{PersonalStore.favorite(account,it,false)}
                }
                // Acknowledge the request; persisted state arrives from the personal-store observer.
                publish(node,id)
            }
        }}catch(_:Exception){error(node,lease,id,"Phone busy")}
    }
    private fun row(key:String,title:String,sub:String="",folder:Boolean=false,index:Int=-1)=JSONObject()
        .put("key",key).put("title",title.take(128)).put("sub",sub.take(96)).put("folder",folder).put("index",index)
    private fun sendPage(node:String,lease:Lease,id:Long,type:String,group:String,page:Int,total:Int,rows:List<JSONObject>){
        response(node,lease,type,id,JSONObject().put("group",group).put("page",page).put("total",total).put("rows",JSONArray(rows)))
    }
    private fun queue(node:String,lease:Lease,id:Long,page:Int){
        if(!WatchWire.validPage(page)){error(node,lease,id,"Invalid page");return}
        val p=PlaybackService.watchPlayer()
        val count=p?.mediaItemCount?:0
        val start=(page*WatchWire.PAGE).coerceAtMost(count)
        val rows=if(p==null)emptyList()else (start until minOf(start+WatchWire.PAGE,count)).mapNotNull{i->
            val m=p.getMediaItemAt(i)
            if(validKey(m.mediaId))row(m.mediaId,m.mediaMetadata.title?.toString().orEmpty(),m.mediaMetadata.artist?.toString().orEmpty(),false,i)else null
        }
        sendPage(node,lease,id,"queue","queue",page,count,rows)
    }
    private fun groupTracks(group:String,catalog:RecordingCatalog,view:PersonalView):List<Track>?{
        val tracks=catalog.tracks;val keys=tracks.associateBy{it.key}
        return when{
            group=="favorites"->tracks.filter{it.key in view.favorites}
            group=="recent"->view.stats.entries.sortedByDescending{it.value.lastPlayed}.mapNotNull{keys[it.key]}
            group=="all"->tracks
            group.startsWith("playlist/")->view.playlists.firstOrNull{it.id==group.removePrefix("playlist/")}?.keys?.mapNotNull{keys[it]}
            group.startsWith("topic/")->{
                val parts=group.split('/');val chat=parts.getOrNull(1)?.toLongOrNull();val topic=parts.getOrNull(2)?.toLongOrNull()
                if(parts.size!=3||chat==null||topic==null)null else tracks.filter{it.chat==chat&&it.topic==topic}
            }
            group.startsWith("source/")->{
                val chat=group.removePrefix("source/").toLongOrNull()
                if(chat==null)null else tracks.filter{it.chat==chat}
            }
            else->null
        }
    }
    private fun browse(node:String,lease:Lease,id:Long,q:JSONObject){
        val account=Telegram.accountId
        val group=q.optString("group","root");val n=q.optInt("page",-1)
        if(group.length>160||!WatchWire.validPage(n)){error(node,lease,id,"Invalid page");return}
        if(!Telegram.isReady()||account==0L){error(node,lease,id,"Open Replay on the phone and sign in first");return}
        try{worker.execute{
            val result=runCatching{
                val catalog=model(account);val view=catalog.project(PersonalStore.ensure(account))
                fun <T> slice(all:List<T>,convert:(T)->JSONObject):Pair<Int,List<JSONObject>>{
                    val start=(n*WatchWire.PAGE).coerceAtMost(all.size)
                    return all.size to all.subList(start,minOf(start+WatchWire.PAGE,all.size)).map(convert)
                }
                when(group){
                    "root"->slice(listOf("favorites" to "Favorites","recent" to "Recently played","playlists" to "Playlists","sources" to "Sources","all" to "All songs")){row(it.first,it.second,folder=true)}
                    "playlists"->slice(view.playlists){row("playlist/"+it.id,it.name,folder=true)}
                    "sources"->slice(Library.sources(account)){row(if(it.topic==WHOLE_CHAT)"source/${it.chat}" else "topic/${it.chat}/${it.topic}",it.name,folder=true)}
                    else->slice(groupTracks(group,catalog,view)?:error("Unknown group")){row(it.key,it.title,it.artist)}
                }
            }
            main.post{
                if(current(node,lease.token)!==lease||Telegram.accountId!=account)return@post
                result.onSuccess{sendPage(node,lease,id,"browse",group,n,it.first,it.second)}
                    .onFailure{error(node,lease,id,"Library unavailable")}
            }
        }}catch(_:Exception){error(node,lease,id,"Phone busy")}
    }
    private data class PlayPlan(val items:List<MediaItem>,val index:Int,val position:Long,val preferredKey:String,val sources:Set<SourceKey>,val saver:Boolean)
    private fun playGroup(node:String,lease:Lease,id:Long,q:JSONObject,resume:Boolean){
        val account=Telegram.accountId;val group=if(resume)"recent" else q.optString("group");val key=q.optString("key")
        if(Downloads.isClearing||!Telegram.isReady()||account==0L||group.length>160||key.length>100){error(node,lease,id,"Library not ready");return}
        try{worker.execute{
            val result=runCatching{
                val catalog=model(account);val view=catalog.project(PersonalStore.ensure(account))
                val rows=groupTracks(group,catalog,view)?:error("Group missing")
                val selected=if(key.isBlank())if(q.optBoolean("shuffle")&&rows.isNotEmpty())rows.indices.random() else 0 else rows.indexOfFirst{it.key==key}
                require(selected in rows.indices)
                // Bound explicit remote queue construction. No phone-side network fetch.
                val start=(selected-250).coerceAtLeast(0);val end=(start+500).coerceAtMost(rows.size)
                val chosen=rows[selected]
                val pos=if(view.podcast(chosen))view.positions[chosen.key]?.takeIf{it>=5000&&(chosen.duration<=0||it<chosen.duration*1000L-5000L)}?:0L else 0L
                PlayPlan(rows.subList(start,end).map{it.item()},selected-start,pos,chosen.key,Library.sources(account).map{it.key}.toSet(),catalog.saver)
            }
            main.post{
                if(current(node,lease.token)!==lease||account!=Telegram.accountId||!lease.order.current(id))return@post
                val plan=result.getOrNull()
                if(plan==null){error(node,lease,id,"No available tracks");return@post}
                withPlayer(node,lease,id){p->
                    if(account!=Telegram.accountId||Downloads.isClearing||!validKey(plan.preferredKey)||plan.saver!=RecordingCatalog.saver()||plan.sources!=Library.sources(account).map{it.key}.toSet()){error(node,lease,id,"Library changed");return@withPlayer}
                    p.shuffleModeEnabled=q.optBoolean("shuffle")
                    p.setMediaItems(plan.items,plan.index,plan.position);p.prepare();p.play()
                    publish(node,id)
                }
            }
        }}catch(_:Exception){error(node,lease,id,"Phone busy")}
    }
    private fun withPlayer(node:String,lease:Lease,id:Long,action:(Player)->Unit){
        PlaybackService.watchPlayer()?.let{action(it);return}
        // Bind only after an explicit play action, not merely when opening a watch screen.
        val f=MediaController.Builder(context,SessionToken(context,ComponentName(context,PlaybackService::class.java))).buildAsync()
        var timedOut=false
        val expire=Runnable{if(!f.isDone){timedOut=true;MediaController.releaseFuture(f);error(node,lease,id,"Playback connection timed out")}}
        main.postDelayed(expire,6000)
        f.addListener({
            main.removeCallbacks(expire)
            if(timedOut)return@addListener
            val controller=runCatching{f.get()}.getOrNull()
            if(current(node,lease.token)===lease&&lease.order.current(id)){
                val p=PlaybackService.watchPlayer()
                if(controller!=null&&p!=null)runCatching{action(p)}.onFailure{error(node,lease,id,"Unable to start playback")}
                else error(node,lease,id,"Unable to start playback")
            }
            // Let Media3 handle the normal foreground transition before releasing this short-lived binding.
            main.postDelayed({MediaController.releaseFuture(f)},1500)
        },context.mainExecutorCompat())
    }
}
