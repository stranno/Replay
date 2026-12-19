package replay.app

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Local-first state replication to Saved Messages. Immutable compressed, coalesced batches; migrate legacy JSON snapshots.
 * No Telegram session information, API credentials, paths, TDLib file IDs or audio data. */
object PersonalSync {
    private const val LEGACY="ReplayPersonalV1"
    private const val MARKER="ReplayPersonalV2"
    private const val MAX_COMPRESSED=8*1024*1024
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
        Option("playback","qualityMode",0){it is Int&&it in 0..1},
        Option("playback","gainMode",0){it is Int&&it in 0..3},
        Option("playback","musicSpeed",100){it is Int&&it in 50..300},
        Option("playback","podcastSpeed",100){it is Int&&it in 50..300},
        Option("playback","musicSilence",false){it is Boolean},
        Option("playback","podcastSilence",false){it is Boolean},
        Option("playback","seekBack",15){it is Int&&it in 5..120},
        Option("playback","seekForward",30){it is Int&&it in 5..120},
        Option("playback","smartShuffle",false){it is Boolean},
        Option("playback","fadePause",false){it is Boolean},
        Option("playback","prefetch",900){it is Int&&it in 0..3600},
        Option("playback","cacheMiB",512){it is Int&&it in 64..8192},
        Option("playback","shuffle",false){it is Boolean},
        Option("playback","repeat",0){it is Int&&it in 0..2},
        Option("playback","songSort",0){it is Int&&it in 0..3},
        Option("playback","lyricsMode",0){it is Int&&it in 0..3},
        Option("playback","lyricsLyrically",false){it is Boolean},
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
            "bookmark"->{require(PersonalStore.validTrack(a,suffix));val positions=v.getJSONArray("positions");require(positions.length()<=100);for(i in 0 until positions.length())require(positions.getLong(i) in 0..604800000L)}
            "playlist"->{require(PersonalStore.validDevice(suffix));require(v.getString("name").length<=120);require(v.get("deleted") is Boolean);val keys=v.getJSONArray("tracks");require(keys.length()<=50000);require(PersonalStore.strings(keys).all{PersonalStore.validTrack(a,it)})}
            "play"->{require(PersonalStore.validDevice(suffix)&&PersonalStore.validTrack(a,v.getString("track")));require(v.getLong("started") in 1..r.updated);require(v.getLong("listened") in 0..604800000L);require(v.getString("title").length<=512&&v.getString("artist").length<=512)}
            else->error("Unknown personal record")
        }
    }
    private fun encode(a:Long,id:String,records:List<PersonalRecord>):String{
        require(records.size<=MAX_RECORDS){"Personal library too large for one snapshot"}
        val list=JSONArray();records.forEach{r->list.put(JSONObject().put("key",r.key).put("updated",r.updated).put("device",r.device).put("value",r.value))}
        return JSONObject().put("version",2).put("account",a.toString()).put("device",id).put("records",list).toString().also{require(it.toByteArray(Charsets.UTF_8).size<=MAX_BYTES){"Personal snapshot exceeds 16 MiB"}}
    }
    private fun decode(a:Long,owner:String,text:String,version:Int):List<PersonalRecord>{
        require(text.toByteArray(Charsets.UTF_8).size<=MAX_BYTES)
        val root=JSONObject(text);require(root.getInt("version")==version&&root.getString("account")==a.toString()&&root.getString("device")==owner)
        val arr=root.getJSONArray("records");require(arr.length()<=MAX_RECORDS)
        return (0 until arr.length()).map{i->
            val o=arr.getJSONObject(i);PersonalRecord(o.getString("key"),o.getLong("updated"),o.getString("device"),o.getJSONObject("value")).also{validate(a,it)}
        }
    }
    private fun checkAccount(a:Long){check(Telegram.accountId==a&&Telegram.isReady()&&Telegram.isConnected()&&enabled()){"Account changed, offline or sync disabled"}}
    fun detail():String{
        val a=Telegram.accountId;if(a==0L||!enabled())return "Disabled"
        val confirmed=local(a).getLong("lastConfirmed",0)
        val time=if(confirmed==0L)"No confirmed synchronization yet"else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(confirmed))
        val sent=local(a).getLong("lastUpload",0)
        val upload=if(sent==0L)"No upload confirmed on this device"else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(sent))
        return "${if(!Telegram.isConnected())"Waiting for Telegram connection" else status}\nLast sync: $time\nLast upload: $upload"
    }
    fun request(force:Boolean=false){
        val a=Telegram.accountId;if(a==0L||!enabled())return
        if(!Telegram.isConnected()){status="Waiting for Telegram connection";return}
        val now=SystemClock.elapsedRealtime()
        if(!force&&lastRequest!=0L&&now-lastRequest<300000L)return
        if(!running.compareAndSet(false,true)){if(force)again.set(true);return}
        lastRequest=now;status="Synchronizing…"
        worker.execute{
            try{
                status=sync(a)
                if(status=="Synchronized"){
                    local(a).edit().putLong("lastConfirmed",System.currentTimeMillis()).apply()
                }
                // Independent outboxes: an unconfirmed personal history upload must not
                // indefinitely prevent the separately enabled lyrics cache from flushing.
                if(LyricsCloud.enabled())try{
                    LyricsCloud.publish(a,local(a).getLong("savedChat",0),PersonalStore.device())
                }catch(e:Exception){LyricsCloud.failure(e)}
            }
            catch(e:Exception){status="Pending: ${e.message?.take(160)?:e.javaClass.simpleName}";PersonalStore.worker.execute{if(a==Telegram.accountId)runCatching{PersonalStore.reload(a);PersonalStore.changed()}}}
            finally{running.set(false);if(again.getAndSet(false))request(true)}
        }
    }
    fun sendError(m:TdApi.Message):String{
        val state=m.sendingState?:return "Unknown send error"
        fun value(o:Any,name:String)=runCatching{o.javaClass.getField(name).get(o)}.getOrNull()
        val error=value(state,"error") as? TdApi.Error
        return if(error!=null)"TDLib ${error.code}: ${error.message.take(100)}"
        else "TDLib ${value(state,"errorCode")?:"—"}: ${value(state,"errorMessage")?.toString()?.take(100)?:state.javaClass.simpleName}"
    }
    fun failed(m:TdApi.Message){
        val content=m.content as? TdApi.MessageDocument?:return
        val a=Telegram.accountId;if(a==0L)return
        worker.execute{
            if(a!=Telegram.accountId)return@execute
            if(LyricsCloud.matches(m))LyricsCloud.failed(a,m)
            else if(m.chatId==local(a).getLong("savedChat",0)&&content.caption.text.startsWith("$MARKER ")){
                status="Telegram rejected account upload: ${sendError(m)}"
                Diagnostics.event("Account sync: $status")
            }
        }
    }
    fun sent(m:TdApi.Message){
        val content=m.content as? TdApi.MessageDocument?:return
        val a=Telegram.accountId
        if(a==0L)return
        if(LyricsCloud.matches(m)){
            worker.execute{runCatching{LyricsCloud.confirm(a,m)}.onFailure{if(it is Exception)LyricsCloud.failure(it)}}
        }else if(content.caption.text.startsWith("$MARKER ")){
            // On confirmed sends, acknowledge the exact staged batch directly instead of
            // relying on Telegram's asynchronous text-search indexing.
            worker.execute{
                runCatching{confirmSent(a,m)}
                if(a==Telegram.accountId)request(true)
            }
        }
    }
    private fun confirmSent(a:Long,m:TdApi.Message){
        checkAccount(a)
        val p=local(a)
        if(m.chatId!=p.getLong("savedChat",0)||m.sendingState!=null)return
        val content=m.content as? TdApi.MessageDocument?:return
        val id=PersonalStore.device();val parts=content.caption.text.split(' ')
        if(parts.size!=3||parts[0]!=MARKER||parts[1]!=id||parts[2]!=p.getString("pendingV2Hash",null)||!parts[2].matches(Regex("[0-9a-f]{64}")))return
        val hash=parts[2]
        if(content.document.fileName!="replay-personal-$id-$hash.json.gz")return
        val persistent=File(app.filesDir,"replay-personal-v2-out/$a/$id/$hash")
        val dir=if(File(persistent,content.document.fileName).isFile)persistent else File(app.cacheDir,"replay-personal-v2-out/$a/$id/$hash")
        val file=File(dir,content.document.fileName)
        if(!file.isFile||file.length() !in 1L..MAX_COMPRESSED.toLong())return
        val raw=PersonalWire.read(file,MAX_BYTES);require(PersonalWire.digest(raw)==hash)
        val records=decode(a,id,raw,2)
        PersonalStore.worker.submit<Unit>{checkAccount(a);PersonalStore.receive(a,"v2:$hash",records,true)}.get()
        p.edit().remove("pendingV2").remove("pendingV2Hash").remove("pendingV2At").putLong("lastConfirmed",System.currentTimeMillis()).putLong("lastUpload",System.currentTimeMillis()).commit()
        dir.deleteRecursively()
        status="Upload confirmed · ${PersonalStore.pendingCount(a)} records pending"
    }
    private fun scan(a:Long,chat:Long,marker:String,cutoff:Long,accept:(TdApi.Message)->Unit){
        var from=0L
        while(true){
            checkAccount(a)
            val q=TdApi.SearchChatMessages().apply{chatId=chat;query=marker;fromMessageId=from;offset=0;limit=100;filter=TdApi.SearchMessagesFilterDocument()}
            val page=Telegram.call(q) as TdApi.FoundChatMessages
            for(m in page.messages)if(m.date.toLong()>=cutoff&&m.sendingState==null)accept(m)
            val next=page.nextFromMessageId
            if(next==0L||next==from||page.messages.any{it.date.toLong()<cutoff})break
            from=next
        }
    }
    private fun sync(a:Long):String{
        checkAccount(a)
        val chat=(Telegram.call(TdApi.CreatePrivateChat(a,false)) as TdApi.Chat).id
        val id=PersonalStore.device();val p=local(a)
        p.edit().putLong("savedChat",chat).apply()
        status="Checking Saved Messages…"
        val now=System.currentTimeMillis()/1000
        val full=now-p.getLong("v2FullAt",0)>86400L||p.getLong("v2ScanAt",0)>now
        val cutoff=if(full)0L else (p.getLong("v2ScanAt",0)-172800L).coerceAtLeast(0)
        PersonalStore.worker.submit<Unit>{checkAccount(a);PersonalStore.seedOutbox(a)}.get()
        var imported=false
        fun ingest(m:TdApi.Message,owner:String,token:String,hash:String?,version:Int){
            if(PersonalStore.seen(a,token))return
            checkAccount(a)
            val doc=(m.content as TdApi.MessageDocument).document.document
            val file=Telegram.call(TdApi.DownloadFile(doc.id,4,0,0,true)){Telegram.accountId!=a||!enabled()} as TdApi.File
            check(file.local.isDownloadingCompleted){"Personal document download incomplete"}
            val f=File(file.local.path)
            require(f.length() in 1L..(if(version==2)MAX_COMPRESSED else MAX_BYTES).toLong())
            val raw=if(version==2)PersonalWire.read(f,MAX_BYTES)else f.readText(Charsets.UTF_8)
            if(hash!=null)require(PersonalWire.digest(raw)==hash){"Personal batch digest mismatch"}
            val records=decode(a,owner,raw,version)
            PersonalStore.worker.submit<Unit>{checkAccount(a);PersonalStore.receive(a,token,records,version==2&&owner==id)}.get()
            if(version==2&&owner==id)p.edit().putLong("lastUpload",System.currentTimeMillis()).apply()
            imported=true
        }
        // Read V1 snapshots without editing or deleting them, including later updates from old clients.
        val legacy=linkedMapOf<String,TdApi.Message>()
        scan(a,chat,LEGACY,0){m->
            val content=m.content as? TdApi.MessageDocument
            if(content!=null){
                val owner=content.caption.text.removePrefix("$LEGACY ")
                if(content.caption.text=="$LEGACY $owner"&&PersonalStore.validDevice(owner)&&content.document.fileName=="replay-personal-$owner.json"&&content.document.document.size in 1L..MAX_BYTES.toLong())legacy.putIfAbsent(owner,m)
            }
        }
        for((owner,m) in legacy){
            val file=(m.content as TdApi.MessageDocument).document.document
            val identity=file.remote.uniqueId.ifBlank{file.id.toString()}
            ingest(m,owner,"v1:$owner:${m.id}:${m.editDate}:$identity",null,1)
        }
        // Search only Saved Messages, with a two-day overlap and a daily full reconciliation.
        scan(a,chat,MARKER,cutoff){m->
            val content=m.content as? TdApi.MessageDocument
            if(content!=null){
                val parts=content.caption.text.split(' ')
                if(parts.size==3&&parts[0]==MARKER&&PersonalStore.validDevice(parts[1])&&parts[2].matches(Regex("[0-9a-f]{64}"))&&content.document.fileName=="replay-personal-${parts[1]}-${parts[2]}.json.gz"&&content.document.document.size in 1L..MAX_COMPRESSED.toLong()){
                    ingest(m,parts[1],"v2:${parts[2]}",parts[2],2)
                }
            }
        }
        checkAccount(a)
        p.edit().putLong("v2ScanAt",now).apply{if(full)putLong("v2FullAt",now)}.apply()
        PersonalStore.worker.submit<Unit>{
            checkAccount(a)
            var changed=imported
            for(o in options){
                val r=PersonalStore.record(a,settingKey(o))
                if(r==null)PersonalStore.put(a,settingKey(o),JSONObject().put("value",value(o)))
                else {
                    val v=r.value.get("value")
                    if(v!=value(o)){
                        val editor=prefs(o.group).edit()
                        when(v){is Boolean->editor.putBoolean(o.key,v);is Int->editor.putInt(o.key,v);is String->editor.putString(o.key,v)}
                        editor.apply();changed=true
                    }
                }
            }
            val selected=Library.sources(a).associate{it.chat to it.name}
            val selection=PersonalStore.record(a,"sources")
            if(selection==null)sourceRecord(a,selected)
            else {val desired=sources(selection.value);if(desired!=selected){Library.select(a,desired);changed=true}}
            if(changed){
                PersonalStore.reload(a);PersonalStore.changed();Indexer.changed()
                PlaybackService.applyPersonalSettings(a,Library.sources(a).mapTo(hashSetOf()){it.chat})
                Lyrics.settingsChanged()
            }
        }.get()
        val pendingHash=p.getString("pendingV2Hash",null)
        val pending=p.getLong("pendingV2",0L)
        val output=File(app.filesDir,"replay-personal-v2-out/$a/$id")
        if(pendingHash!=null&&!PersonalStore.seen(a,"v2:$pendingHash")){
            val pendingMessage=if(pending!=0L)runCatching{Telegram.call(TdApi.GetMessage(chat,pending)) as TdApi.Message}.getOrNull()else null
            if(pendingMessage!=null&&pendingMessage.sendingState==null)confirmSent(a,pendingMessage)
            if(!PersonalStore.seen(a,"v2:$pendingHash")){
                val state=pendingMessage?.sendingState
                val age=(System.currentTimeMillis()-p.getLong("pendingV2At",0)).coerceAtLeast(0)
                if(state is TdApi.MessageSendingStatePending||
                    (state !is TdApi.MessageSendingStateFailed&&age<600000L))return "Waiting for Telegram upload (${age/1000}s)"
                if(state is TdApi.MessageSendingStateFailed&&pendingMessage!=null)Diagnostics.event("Account upload failed: ${sendError(pendingMessage)}")
            }
        }
        p.edit().remove("pendingV2").remove("pendingV2Hash").remove("pendingV2At").apply()
        output.deleteRecursively()
        // Upload no more than four bounded batches per pass. Older unconfirmed records are
        // coalesced by key, and exact-version acknowledgement preserves edits made during upload.
        for(batch in 0 until 4){
            checkAccount(a)
            val records=PersonalStore.pending(a)
            if(records.isEmpty())return "Synchronized"
            val json=encode(a,id,records)
            val hash=PersonalWire.digest(json)
            val dir=File(output,hash).apply{mkdirs()}
            val out=File(dir,"replay-personal-$id-$hash.json.gz")
            PersonalWire.write(out,json)
            require(out.length() in 1L..MAX_COMPRESSED.toLong()){"Compressed personal batch exceeds limit"}
            val content=TdApi.InputMessageDocument().apply{
                document=TdApi.InputDocument().apply{document=TdApi.InputFileLocal(out.absolutePath);thumbnail=null;disableContentTypeDetection=true}
                caption=TdApi.FormattedText("$MARKER $id $hash",emptyArray())
            }
            status="Uploading ${records.size} personal records…"
            // Persist identity before SendMessage; a success event may be delivered immediately.
            p.edit().putString("pendingV2Hash",hash).putLong("pendingV2At",System.currentTimeMillis()).remove("pendingV2").commit()
            checkAccount(a)
            val sent=Telegram.call(TdApi.SendMessage().apply{chatId=chat;inputMessageContent=content}) as TdApi.Message
            if(sent.sendingState!=null){
                p.edit().putLong("pendingV2",sent.id).putString("pendingV2Hash",hash).putLong("pendingV2At",System.currentTimeMillis()).commit()
                return "Waiting for Telegram upload (${records.size} records)"
            }
            checkAccount(a)
            PersonalStore.worker.submit<Unit>{checkAccount(a);PersonalStore.receive(a,"v2:$hash",records,true)}.get()
            p.edit().remove("pendingV2").remove("pendingV2Hash").remove("pendingV2At").putLong("lastConfirmed",System.currentTimeMillis()).putLong("lastUpload",System.currentTimeMillis()).commit()
            dir.deleteRecursively()
        }
        val remaining=PersonalStore.pendingCount(a)
        return if(remaining==0)"Synchronized" else "$remaining records pending"
    }
}
