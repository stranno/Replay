package replay.app

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Base64
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.IOException
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CopyOnWriteArrayList

/** Adapted from stranno/Relay f4c01051cb7d1b2ecb43da2fdaeaf1d9bb583a73. Replay owns a separate app-private TDLib instance. */
object Telegram {
    @Volatile private var native: Client? = null
    fun hasClient() = native != null
    fun isReady() = native != null && auth is TdApi.AuthorizationStateReady
    @Volatile var accountId:Long=0; private set
    @Volatile var auth:TdApi.AuthorizationState?=null; private set
    @Volatile var authError:String?=null; private set
    @Volatile private var connectionState:TdApi.ConnectionState?=null
    fun isConnected()=isReady()&&connectionState is TdApi.ConnectionStateReady
    fun isWifi()=lastNetwork?.transport=="wifi"
    fun isMobile()=lastNetwork?.transport=="mobile"
    fun debugConnectionState()="${connectionState?.javaClass?.simpleName?:"unknown"} / ${lastNetwork?.transport?:"unknown"}"
    private val listeners=CopyOnWriteArrayList<()->Unit>()
    fun observe(listener:()->Unit){listeners.add(listener)}
    fun remove(listener:()->Unit){listeners.remove(listener)}
    private fun notifyAuth(){listeners.forEach{it()};if(isConnected()&&accountId!=0L)PersonalSync.request()}
    private val gapListeners=CopyOnWriteArrayList<(Long)->Unit>()
    fun observeGap(listener:(Long)->Unit){gapListeners.add(listener)}
    fun removeGap(listener:(Long)->Unit){gapListeners.remove(listener)}
    private fun notifyGap(chat:Long){gapListeners.forEach{it(chat)}}
    private val networkHandler by lazy{Handler(Looper.getMainLooper())}
    private var connectivity:ConnectivityManager?=null
    private var networkCallback:ConnectivityManager.NetworkCallback?=null
    private data class NetworkSnapshot(val network:Network?,val transport:String,val validated:Boolean)
    @Volatile private var lastNetwork:NetworkSnapshot?=null
    private var lastNetworkClient:Client?=null
    private var lastPausedAt=-1L
    private val networkChanged=Runnable{refreshNetwork(false)}
    private fun scheduleNetworkRefresh(){networkHandler.removeCallbacks(networkChanged);networkHandler.postDelayed(networkChanged,250)}
    @Synchronized private fun watchNetwork(context:Context){
        if(networkCallback!=null)return
        val cm=context.getSystemService(ConnectivityManager::class.java)?:return;connectivity=cm
        try{
            val cb=object:ConnectivityManager.NetworkCallback(){
                override fun onAvailable(network:Network)=scheduleNetworkRefresh()
                override fun onLost(network:Network)=scheduleNetworkRefresh()
                override fun onCapabilitiesChanged(network:Network,caps:NetworkCapabilities)=scheduleNetworkRefresh()
            }
            cm.registerDefaultNetworkCallback(cb,networkHandler);networkCallback=cb
        }catch(_:Exception){}
    }
    @Synchronized private fun refreshNetwork(force:Boolean):Boolean{
        val client=native?:return false;if(!isReady())return false
        val cm=connectivity?:return false
        return try{
            val network=cm.activeNetwork;val caps=network?.let{cm.getNetworkCapabilities(it)}
            val transport=when{
                network==null->"none"
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true->"other"
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true->"wifi"
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)==true->"mobile"
                else->"other"
            }
            val snapshot=NetworkSnapshot(network,transport,caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true)
            if(force||client!==lastNetworkClient||snapshot!=lastNetwork){
                val type:TdApi.NetworkType=when(transport){"none"->TdApi.NetworkTypeNone();"wifi"->TdApi.NetworkTypeWiFi();"mobile"->TdApi.NetworkTypeMobile();else->TdApi.NetworkTypeOther()}
                client.send(TdApi.SetNetworkType(type)){r->if(r is TdApi.Error)android.util.Log.w("ReplayNetwork","SetNetworkType failed: ${r.code}")}
                lastNetwork=snapshot;lastNetworkClient=client;MetadataIndexer.gateChanged()
            };network!=null
        }catch(_:Exception){false}
    }
    @Synchronized fun activityPaused(){lastPausedAt=SystemClock.elapsedRealtime()}
    @Synchronized fun activityResumed(){val now=SystemClock.elapsedRealtime();val slept=lastPausedAt>=0&&now-lastPausedAt>=1500;lastPausedAt=-1;refreshNetwork(slept||connectionState !is TdApi.ConnectionStateReady)}
    // A media service can be opened by Android Auto without launching MainActivity.
    // Reopen only an existing private database; never initiate an interactive login here.
    @Synchronized fun restoreStored(context:Context):Boolean {
        if(native!=null)return true
        val prefs=context.applicationContext.getSharedPreferences("session",Context.MODE_PRIVATE)
        if(prefs.getString("dbKey",null).isNullOrBlank())return false
        val id=if(BuildConfig.TELEGRAM_API_ID>0)BuildConfig.TELEGRAM_API_ID else prefs.getInt("apiId",0)
        val hash=if(BuildConfig.TELEGRAM_API_ID>0)BuildConfig.TELEGRAM_API_HASH else prefs.getString("apiHash","").orEmpty()
        if(id<=0||!hash.matches(Regex("[0-9a-fA-F]{32}")))return false
        start(context,id,hash)
        return true
    }
    @Synchronized fun start(context:Context,id:Int,hash:String){
        if(native!=null)return
        require(id>0&&hash.matches(Regex("[0-9a-fA-F]{32}"))){"Valid Telegram API ID and hash required"}
        val app=context.applicationContext;val prefs=app.getSharedPreferences("session",Context.MODE_PRIVATE)
        val key=prefs.getString("dbKey",null)?.let{Base64.decode(it,Base64.NO_WRAP)}?:ByteArray(32).also{SecureRandom().nextBytes(it);check(prefs.edit().putString("dbKey",Base64.encodeToString(it,Base64.NO_WRAP)).commit())}
        val dir=File(app.filesDir,"tdlib").apply{mkdirs()};val files=File(dir,"files").apply{mkdirs()}
        Client.execute(TdApi.SetLogVerbosityLevel(0));auth=null;authError=null;connectionState=null;watchNetwork(app)
        val client=Client.create({obj->
            LiveIndex.accept(obj)
            if(obj is TdApi.UpdateChatLastMessage && obj.lastMessage==null && accountId!=0L) notifyGap(obj.chatId)
            if(obj is TdApi.UpdateConnectionState){val was=isConnected();connectionState=obj.state;if(Diagnostics.enabled)Diagnostics.network(obj.state.javaClass.simpleName);if(was!=isConnected())notifyAuth()}
            if(obj is TdApi.UpdateMessageSendSucceeded)PersonalSync.sent(obj.message)
            if(obj is TdApi.UpdateMessageSendFailed)PersonalSync.failed(obj.message)
            if(obj is TdApi.UpdateFile){audioFileWakeups.signal(obj.file.id,obj.file);Downloads.metadataTransferUpdate(obj.file);Downloads.metadataUpdate(obj.file);if(Diagnostics.enabled)Diagnostics.file(obj.file)}
            if(obj is TdApi.UpdateAuthorizationState){
                auth=obj.authorizationState;authError=null
                if(auth !is TdApi.AuthorizationStateReady)accountId=0
                else{networkHandler.post{refreshNetwork(false)};send(TdApi.GetMe()){me->if(me is TdApi.User&&isReady()){accountId=me.id;notifyAuth()}}}
                if(auth is TdApi.AuthorizationStateClosed)native=null
                notifyAuth()
            }
        },null,null)
        native=client
        // Same initial-state handshake as Relay; never log API credentials or login codes.
        send(TdApi.GetAuthorizationState()){result->
            if(result is TdApi.AuthorizationStateWaitTdlibParameters&&(auth is TdApi.AuthorizationStateWaitTdlibParameters||auth==null)){
                send(TdApi.SetTdlibParameters().apply{
                    databaseDirectory=dir.absolutePath;filesDirectory=files.absolutePath;databaseEncryptionKey=key
                    useFileDatabase=true;useChatInfoDatabase=true;useMessageDatabase=true;useSecretChats=false
                    apiId=id;apiHash=hash;systemLanguageCode="en";deviceModel=Build.MODEL;systemVersion=Build.VERSION.RELEASE;applicationVersion=BuildConfig.VERSION_NAME
                }){r->if(r is TdApi.Error){authError="${r.code}: ${r.message}";notifyAuth()}}
            }else if(auth==null&&result is TdApi.AuthorizationState){auth=result;notifyAuth()}
        }
    }
    fun send(query:TdApi.Function<*>,callback:(TdApi.Object)->Unit={}){val c=native?:throw IllegalStateException("TDLib not started");c.send(query){callback(it)}}
    fun authorize(query:TdApi.Function<*>){authError=null;send(query){if(it is TdApi.Error){authError="${it.code}: ${it.message}";notifyAuth()}}}
    fun call(query:TdApi.Function<*>,cancelled:()->Boolean={false}):TdApi.Object{
        val result=AtomicReference<TdApi.Object>();val done=CountDownLatch(1);send(query){result.set(it);done.countDown()}
        try{val deadline=System.nanoTime()+12_000_000_000L;while(!done.await(100,TimeUnit.MILLISECONDS)){if(cancelled())throw IOException("Request cancelled");if(System.nanoTime()>=deadline)throw TdRequestTimeout()}}
        catch(e:InterruptedException){Thread.currentThread().interrupt();throw IOException("Request interrupted",e)}
        val obj=result.get();if(obj is TdApi.Error)throw TdException(obj.code,obj.message);return obj
    }
    fun chats(limit:Int,archived:Boolean=false):List<TdApi.Chat>{
        val list:TdApi.ChatList=if(archived)TdApi.ChatListArchive() else TdApi.ChatListMain()
        fun knownIds()=(call(TdApi.GetChats(list,limit)) as TdApi.Chats).chatIds
        var ids=knownIds()
        while(ids.size<limit){try{call(TdApi.LoadChats(list,(limit-ids.size).coerceIn(1,100)))}catch(e:TdException){if(e.code==404)break;throw e};val next=knownIds();if(next.size<=ids.size)break;ids=next}
        return ids.map{call(TdApi.GetChat(it)) as TdApi.Chat}
    }
    // Explicit, local chat-title search for the source chooser. No message/history search.
    fun findChats(query:String,limit:Int=100):List<TdApi.Chat>{
        if(query.isBlank())return emptyList()
        return (call(TdApi.SearchChats(query.trim(),null,limit)) as TdApi.Chats).chatIds.map{call(TdApi.GetChat(it)) as TdApi.Chat}
    }
    data class Topic(val id:Long,val name:String,val legacy:Boolean)
    // Compatibility adapter for modern forumTopicId and earlier messageThreadId schemas.
    fun topics(chatId:Long):List<Topic>{
        val result=linkedMapOf<Long,Topic>();var date=0;var message=0L;var topic=0L
        fun get(o:Any,name:String)=runCatching{o.javaClass.getField(name).get(o)}.getOrNull()
        fun setNumber(o:Any,name:String,value:Long){runCatching{val f=o.javaClass.getField(name);if(f.type==Int::class.javaPrimitiveType)f.setInt(o,value.toInt())else f.setLong(o,value)}}
        while(true){
            val q=TdApi.GetForumTopics().apply{this.chatId=chatId;query="";limit=100}
            setNumber(q,"offsetDate",date.toLong());setNumber(q,"offsetMessageId",message);setNumber(q,"offsetForumTopicId",topic);setNumber(q,"offsetMessageThreadId",topic)
            val response=call(q);val items=get(response,"topics") as? Array<*>?:break
            if(items.isEmpty())break
            for(item in items){val info=item?.let{get(it,"info")}?:continue;val name=get(info,"name") as? String?:continue;val modern=(get(info,"forumTopicId") as? Number)?.toLong();val id=modern?:(get(info,"messageThreadId") as? Number)?.toLong()?:continue;result[id]=Topic(id,name,modern==null)}
            val nd=(get(response,"nextOffsetDate") as? Number)?.toInt()?:0;val nm=(get(response,"nextOffsetMessageId") as? Number)?.toLong()?:0L;val nt=((get(response,"nextOffsetForumTopicId")?:get(response,"nextOffsetMessageThreadId")) as? Number)?.toLong()?:0L
            if((nd==0&&nm==0L&&nt==0L)||(nd==date&&nm==message&&nt==topic))break
            date=nd;message=nm;topic=nt
        };return result.values.toList()
    }
    fun history(chat:Long,topic:Topic?,from:Long):Array<TdApi.Message>{
        if(topic==null)return (call(TdApi.GetChatHistory(chat,from,0,100,false)) as TdApi.Messages).messages
        // Match the same TDLib schema used by topics(): never substitute whole-chat history.
        val type=if(topic.legacy)"GetMessageThreadHistory" else "GetForumTopicHistory"
        val q=Class.forName(TdApi::class.java.name+"\$"+type).getDeclaredConstructor().newInstance() as TdApi.Function<*>
        fun number(name:String,value:Long){
            val f=q.javaClass.getField(name)
            if(f.type==Int::class.javaPrimitiveType){require(value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong());f.setInt(q,value.toInt())}
            else f.setLong(q,value)
        }
        number("chatId",chat);number(if(topic.legacy)"messageId" else "forumTopicId",topic.id)
        number("fromMessageId",from);number("offset",0);number("limit",100)
        return (call(q) as TdApi.Messages).messages
    }
}
class TdException(val code:Int,message:String):IOException("TDLib $code: $message")
class TdRequestTimeout:IOException("TDLib request timed out")
