package replay.app

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Local-first state replication to Saved Messages. One JSON document per installation.
 * No Telegram session information, API credentials, paths, TDLib file IDs or audio data. */
object PersonalSync {
    private const val MARKER="ReplayPersonalV1"
    private const val MAX_BYTES=16*1024*1024
    private const val MAX_RECORDS=150000
    private val worker=Executors.newSingleThreadExecutor()
    private val running=AtomicBoolean(false)
    private val again=AtomicBoolean(false)
    private lateinit var app:Context
    @Volatile var status="Not synchronized";private set
    @Volatile private var lastRequest=0L
    private data class Option(val group:String,val key:String,val default:Any,val valid:(Any)->Boolean)
    private val options=listOf(
        Option("session","uiTheme","system"){it is String&&it in listOf("system","light","dark","amoled")},
        Option("session","uiDynamic",false){it is Boolean},
        Option("playback","complete",false){it is Boolean},
        Option("playback","eventWait",true){it is Boolean},
        Option("playback","prefetch",900){it is Int&&it in 0..3600},
        Option("playback","cacheMiB",512){it is Int&&it in 64..8192},
        Option("playback","shuffle",false){it is Boolean},
        Option("playback","repeat",0){it is Int&&it in 0..2},
        Option("playback","songSort",0){it is Int&&it in 0..3},
        Option("updates","automatic",true){it is Boolean},
        Option("updates","stable",false){it is Boolean},
        Option("diagnostics","enabled",false){it is Boolean}
    )
    private val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    private fun prefs(group:String)=app.getSharedPreferences(group,Context.MODE_PRIVATE)
    private fun settingKey(o:Option)="setting:${o.group}/${o.key}"
    private fun value(o:Option):Any=prefs(o.group).all[o.key]?.takeIf(o.valid)?:o.default
    fun init(c:Context){
        app=c.applicationContext
        for((group,opts) in options.groupBy{it.group}){
            val listener=SharedPreferences.OnSharedPreferenceChangeListener{_,key->
                val a=Telegram.accountId
                val o=opts.firstOrNull{it.key==key}
                if(a!=0L&&o!=null){
                    val v=value(o)
                    PersonalStore.worker.execute{if(a==Telegram.accountId)PersonalStore.put(a,settingKey(o),JSONObject().put("value",v))}
                }
            }
            listeners.add(listener);prefs(group).registerOnSharedPreferenceChangeListener(listener)
        }
    }
    private fun local(a:Long)=prefs("personal-sync-$a")
    fun enabled()=Telegram.accountId.let{it!=0L&&local(it).getBoolean("enabled",false)}
    fun enable(on:Boolean){
        val a=Telegram.accountId;if(a==0L)return
        local(a).edit().putBoolean("enabled",on).apply()
        status=if(on)"Waiting to synchronize" else "Disabled"
        if(on)request(true)
    }
    fun sourceRecord(a:Long,selected:Map<Long,String>){
        val entries=JSONArray()
        selected.toSortedMap().forEach{(id,name)->entries.put(JSONObject().put("chat",id).put("name",name.take(512)))}
        PersonalStore.put(a,"sources",JSONObject().put("items",entries))
    }
    private fun sources(v:JSONObject):Map<Long,String>{
        val a=v.getJSONArray("items");require(a.length()<=10000)
        return (0 until a.length()).associate{i->val o=a.getJSONObject(i);val id=o.getLong("chat");val name=o.getString("name");require(id!=0L&&name.length<=512);id to name}
    }
    private fun validate(a:Long,r:PersonalRecord){
        require(r.updated in 1..(System.currentTimeMillis()+86400000L)&&PersonalStore.validDevice(r.device))
        val k=r.key;val v=r.value;val suffix=k.substringAfter(':')
        when(k.substringBefore(':')){
            "setting"->{val o=options.firstOrNull{settingKey(it)==k}?:error("Unknown setting");require(o.valid(v.get("value")))}
            "sources"->{require(k=="sources");sources(v)}
            "favorite","podcast"->{require(PersonalStore.validTrack(a,suffix));require(v.get("on") is Boolean)}
            "position"->{require(PersonalStore.validTrack(a,suffix));require(v.getLong("ms") in 0..604800000L)}
            "playlist"->{require(PersonalStore.validDevice(suffix));require(v.getString("name").length<=120);require(v.get("deleted") is Boolean);val keys=v.getJSONArray("tracks");require(keys.length()<=50000);require(PersonalStore.strings(keys).all{PersonalStore.validTrack(a,it)})}
            "play"->{require(PersonalStore.validDevice(suffix)&&PersonalStore.validTrack(a,v.getString("track")));require(v.getLong("started") in 1..r.updated);require(v.getLong("listened") in 0..604800000L);require(v.getString("title").length<=512&&v.getString("artist").length<=512)}
            else->error("Unknown personal record")
        }
    }
    private fun encode(a:Long,id:String,records:List<PersonalRecord>):String{
        require(records.size<=MAX_RECORDS){"Personal library too large for one snapshot"}
        val list=JSONArray();records.forEach{r->list.put(JSONObject().put("key",r.key).put("updated",r.updated).put("device",r.device).put("value",r.value))}
        return JSONObject().put("version",1).put("account",a.toString()).put("device",id).put("records",list).toString().also{require(it.toByteArray(Charsets.UTF_8).size<=MAX_BYTES){"Personal snapshot exceeds 16 MiB"}}
    }
    private fun decode(a:Long,owner:String,text:String):List<PersonalRecord>{
        require(text.toByteArray(Charsets.UTF_8).size<=MAX_BYTES)
        val root=JSONObject(text);require(root.getInt("version")==1&&root.getString("account")==a.toString()&&root.getString("device")==owner)
        val arr=root.getJSONArray("records");require(arr.length()<=MAX_RECORDS)
        return (0 until arr.length()).map{i->
            val o=arr.getJSONObject(i);PersonalRecord(o.getString("key"),o.getLong("updated"),o.getString("device"),o.getJSONObject("value")).also{validate(a,it)}
        }
    }
    private fun checkAccount(a:Long){check(Telegram.accountId==a&&Telegram.isReady()&&Telegram.isConnected()&&enabled()){"Account changed, offline or sync disabled"}}
    fun request(force:Boolean=false){
        val a=Telegram.accountId;if(a==0L||!enabled()||!Telegram.isConnected())return
        val now=SystemClock.elapsedRealtime()
        if(!force&&lastRequest!=0L&&now-lastRequest<300000L)return
        if(!running.compareAndSet(false,true)){if(force)again.set(true);return}
        lastRequest=now;status="Synchronizing…"
        worker.execute{
            try{status=sync(a)}
            catch(e:Exception){status="Pending: ${e.message?.take(160)?:e.javaClass.simpleName}"}
            finally{running.set(false);if(again.getAndSet(false))request(true)}
        }
    }
    private fun sync(a:Long):String{
        checkAccount(a)
        val chat=(Telegram.call(TdApi.CreatePrivateChat(a,false)) as TdApi.Chat).id
        val id=PersonalStore.device();val snapshots=linkedMapOf<String,TdApi.Message>();var from=0L
        // Search only the user's Saved Messages and only Replay's exact protocol marker.
        for(pageIndex in 0 until 10){
            checkAccount(a)
            val q=TdApi.SearchChatMessages().apply{chatId=chat;query=MARKER;fromMessageId=from;offset=0;limit=100;filter=TdApi.SearchMessagesFilterDocument()}
            val page=Telegram.call(q) as TdApi.FoundChatMessages
            for(m in page.messages){
                val doc=m.content as? TdApi.MessageDocument?:continue
                val caption=doc.caption.text;val owner=caption.removePrefix("$MARKER ")
                if(caption!="$MARKER $owner"||!PersonalStore.validDevice(owner)||doc.document.fileName!="replay-personal-$owner.json"||
                    doc.document.document.size !in 1L..MAX_BYTES.toLong()||m.sendingState!=null)continue
                if(snapshots.size<64||owner==id)snapshots.putIfAbsent(owner,m)
            }
            val next=page.nextFromMessageId;if(next==0L||next==from)break;from=next
        }
        val p=local(a)
        val incoming=linkedMapOf<String,PersonalRecord>()
        var ownRemoteDigest:String?=null
        for((owner,m) in snapshots){
            checkAccount(a)
            val doc=(m.content as TdApi.MessageDocument).document.document
            val file=Telegram.call(TdApi.DownloadFile(doc.id,4,0,0,true)){Telegram.accountId!=a||!enabled()} as TdApi.File
            check(file.local.isDownloadingCompleted){"Snapshot download incomplete"}
            val f=File(file.local.path);require(f.length() in 1L..MAX_BYTES.toLong())
            val raw=f.readText(Charsets.UTF_8)
            // Fail closed on an invalid snapshot; never replace it with an empty state.
            val records=decode(a,owner,raw)
            for(r in records){val old=incoming[r.key];if(old==null||r.updated>old.updated||(r.updated==old.updated&&r.device>old.device))incoming[r.key]=r}
            require(incoming.size<=MAX_RECORDS){"Combined personal library too large"}
            if(owner==id)ownRemoteDigest=digest(raw)
        }
        val json=PersonalStore.worker.submit<String>{
            checkAccount(a)
            PersonalStore.merge(a,incoming.values.toList())
            // Existing remote settings win over never-edited installation defaults; every explicit
            // preference change is versioned independently. Do not copy entire preference files.
            for(o in options){
                val r=PersonalStore.record(a,settingKey(o))
                if(r==null)PersonalStore.put(a,settingKey(o),JSONObject().put("value",value(o)))
                else {
                    val v=r.value.get("value")
                    if(v!=value(o)){
                        val editor=prefs(o.group).edit()
                        when(v){is Boolean->editor.putBoolean(o.key,v);is Int->editor.putInt(o.key,v);is String->editor.putString(o.key,v)}
                        editor.apply()
                    }
                }
            }
            val selected=Library.sources(a).associate{it.chat to it.name}
            val selection=PersonalStore.record(a,"sources")
            if(selection==null)sourceRecord(a,selected)
            else {val desired=sources(selection.value);if(desired!=selected)Library.select(a,desired)}
            PersonalStore.reload(a);PersonalStore.changed();Indexer.changed();PlaybackService.applyPersonalSettings(a,Library.sources(a).mapTo(hashSetOf()){it.chat})
            val records=PersonalStore.records(a)
            encode(a,id,records)
        }.get()
        val hash=digest(json)
        if(ownRemoteDigest==hash){
            p.edit().remove("pending").remove("pendingAt").apply()
            File(app.cacheDir,"replay-personal-out/$a/$id").deleteRecursively()
            return "Synchronized"
        }
        // A send may be accepted locally before Telegram confirms it. Never enqueue duplicates
        // while the first document is still pending or waiting to appear in search.
        val pending=p.getLong("pending",0L)
        if(pending!=0L&&snapshots[id]==null){
            val state=runCatching{(Telegram.call(TdApi.GetMessage(chat,pending)) as TdApi.Message).sendingState}.getOrNull()
            if(state is TdApi.MessageSendingStatePending||
                (state !is TdApi.MessageSendingStateFailed&&System.currentTimeMillis()-p.getLong("pendingAt",0)<120000L))return "Waiting for Telegram upload"
        }
        checkAccount(a)
        val dir=File(app.cacheDir,"replay-personal-out/$a/$id/$hash").apply{mkdirs()}
        val out=File(dir,"replay-personal-$id.json");out.writeText(json,Charsets.UTF_8)
        val content=TdApi.InputMessageDocument().apply{
            document=TdApi.InputDocument().apply{document=TdApi.InputFileLocal(out.absolutePath);thumbnail=null;disableContentTypeDetection=true}
            caption=TdApi.FormattedText("$MARKER $id",emptyArray())
        }
        val previous=snapshots[id]
        if(previous!=null){
            val edited=Telegram.call(TdApi.EditMessageMedia(chat,previous.id,null,content)) as TdApi.Message
            check(edited.sendingState==null)
        }else{
            val sent=Telegram.call(TdApi.SendMessage().apply{chatId=chat;inputMessageContent=content}) as TdApi.Message
            if(sent.sendingState!=null){
                p.edit().putLong("pending",sent.id).putLong("pendingAt",System.currentTimeMillis()).commit()
                return "Waiting for Telegram upload"
            }
        }
        checkAccount(a)
        p.edit().remove("pending").remove("pendingAt").apply()
        File(app.cacheDir,"replay-personal-out/$a/$id").deleteRecursively()
        return "Synchronized"
    }
    private fun digest(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
}
