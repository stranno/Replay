package replay.app

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Local-first state replication to Saved Messages. Immutable compressed, coalesced batches; migrate legacy JSON snapshots.
 * No Telegram session information, API credentials, paths, TDLib file IDs or audio data. */
object PersonalSync {
    private const val LEGACY="ReplayPersonalV1"
    private const val MARKER="ReplayPersonalV2"
    private const val MAX_COMPRESSED=8*1024*1024
    private const val MAX_BYTES=16*1024*1024
    private const val MAX_RECORDS=150000
    private val worker=Executors.newSingleThreadScheduledExecutor()
    private val running=AtomicBoolean(false)
    private val again=AtomicBoolean(false)
    private val recheckScheduled=AtomicBoolean(false)
    @Volatile private var manualAccount=0L
    @Volatile private var lastRequestAccount=0L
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
        if(on)request(true,true) else if(manualAccount==a)manualAccount=0L
    }
    fun sourceRecord(a:Long,selected:Map<SourceKey,String>){
        val entries=JSONArray();val topics=JSONArray()
        normalizeSources(selected).entries.sortedWith(compareBy({it.key.chat},{it.key.topic})).forEach{(key,name)->
            val entry=JSONObject().put("chat",key.chat).put("name",name.take(512))
            // Legacy readers see only whole-chat sources; never turn a selected topic into its entire chat.
            if(key.topic==WHOLE_CHAT)entries.put(entry)else topics.put(entry.put("topic",key.topic))
        }
        PersonalStore.put(a,"sources",JSONObject().put("items",entries).apply{if(topics.length()>0)put("topics",topics)})
    }
    private fun sources(v:JSONObject):Map<SourceKey,String>{
        val whole=v.getJSONArray("items");val topics=if(v.has("topics"))v.getJSONArray("topics")else JSONArray()
        require(whole.length()+topics.length()<=10000)
        val result=linkedMapOf<SourceKey,String>()
        fun read(items:JSONArray,scoped:Boolean){
            for(i in 0 until items.length()){
                val o=items.getJSONObject(i);val id=o.getLong("chat");val name=o.getString("name")
                val topic=if(scoped)o.getLong("topic")else WHOLE_CHAT
                require(id!=0L&&name.length<=512&&(!scoped||topic>=0))
                result[SourceKey(id,topic)]=name
            }
        }
        read(whole,false);read(topics,true)
        return normalizeSources(result)
    }
    private fun validate(a:Long,r:PersonalRecord){
        require(r.updated in 1..(System.currentTimeMillis()+86400000L)&&PersonalStore.validDevice(r.device))
        val k=r.key;val v=r.value;val suffix=k.substringAfter(':')
        when(k.substringBefore(':')){
            "setting"->{val o=options.firstOrNull{settingKey(it)==k}?:error("Unknown setting");require(o.valid(v.get("value")))}
            "sources"->{require(k=="sources");sources(v)}
            "eqprofile"->{EqProfileRecord.validate(k,v.getString("name"),v.getString("text"))}
            "favorite","podcast"->{require(PersonalStore.validTrack(a,suffix));require(v.get("on") is Boolean)}
            "position"->{require(PersonalStore.validTrack(a,suffix));require(v.getLong("ms") in 0..604800000L)}
            "bookmark"->{require(PersonalStore.validTrack(a,suffix));val positions=v.getJSONArray("positions");require(positions.length()<=100);for(i in 0 until positions.length())require(positions.getLong(i) in 0..604800000L)}
            "playlist"->{require(PersonalStore.validDevice(suffix));require(v.getString("name").length<=120);require(v.get("deleted") is Boolean);val keys=v.getJSONArray("tracks");require(keys.length()<=50000);require(PersonalStore.strings(keys).all{PersonalStore.validTrack(a,it)})}
            "play"->{require(PersonalStore.validDevice(suffix)&&PersonalStore.validTrack(a,v.getString("track")));require(v.getLong("started") in 1..r.updated);require(v.getLong("listened") in 0..604800000L);require(v.getString("title").length<=512&&v.getString("artist").length<=512)}
            else->error("Unknown personal record")
        }
    }
    private fun encode(a:Long,id:String,records:List<PersonalRecord>,checkpoint:Boolean=false,covered:Set<String> = emptySet()):String{
        require(records.size<=MAX_RECORDS){"Personal library too large for one snapshot"}
        val list=JSONArray();records.forEach{r->list.put(JSONObject().put("key",r.key).put("updated",r.updated).put("device",r.device).put("value",r.value))}
        return JSONObject().put("version",2).put("account",a.toString()).put("device",id).put("records",list).apply{if(checkpoint){put("checkpoint",true);put("covers",JSONArray(covered.sorted()))}}.toString().also{require(it.toByteArray(Charsets.UTF_8).size<=MAX_BYTES){"Personal snapshot exceeds 16 MiB"}}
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
        val scanned=local(a).getLong("lastScan",0)
        val scanTime=if(scanned==0L)"—" else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(scanned))
        val sent=local(a).getLong("lastUpload",0)
        val upload=if(sent==0L)"No upload confirmed on this device"else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(sent))
        val documentSummary=if(scanned==0L)"" else " · ${local(a).getInt("lastDocuments",0)} docs / ${local(a).getInt("lastBatches",0)} unique"
        return "${if(!Telegram.isConnected())"Waiting for Telegram connection" else status}\nLast scan: $scanTime$documentSummary\nLast sync: $time\nLast upload: $upload\nLast compaction: ${local(a).getInt("lastPruned",0)} documents removed"
    }
    // Network publication/compaction is intentionally idle-only. No competition
    // with an active audio source, seeking, or adaptive prefetch.
    private fun safe()=!Downloads.isClearing&&PlaybackService.accountSyncIdle()
    private fun checkSafe(a:Long){checkAccount(a);check(safe()){"Waiting for idle playback"}}
    private fun recheck(delay:Long=30){
        if(recheckScheduled.compareAndSet(false,true))worker.schedule({
            recheckScheduled.set(false);request(true)
        },delay,TimeUnit.SECONDS)
    }
    fun request(force:Boolean=false,publishNow:Boolean=false){
        val a=Telegram.accountId;if(a==0L||!enabled())return
        if(publishNow)manualAccount=a
        if(!Telegram.isConnected()){status="Waiting for Telegram connection";return}
        if(!safe()){status="Waiting for idle playback";if(manualAccount==a||local(a).contains("pendingV2Hash"))recheck();return}
        val now=SystemClock.elapsedRealtime()
        if(!force&&lastRequestAccount==a&&lastRequest!=0L&&now-lastRequest<300000L)return
        if(!running.compareAndSet(false,true)){if(force)again.set(true);return}
        lastRequestAccount=a;lastRequest=now;status="Synchronizing…"
        worker.execute{
            try{
                status=sync(a)
                if(status=="Synchronized")local(a).edit().putLong("lastConfirmed",System.currentTimeMillis()).apply()
                if(LyricsCloud.enabled()&&safe())try{
                    LyricsCloud.publish(a,local(a).getLong("savedChat",0),PersonalStore.device())
                }catch(e:Exception){LyricsCloud.failure(e)}
                if(local(a).contains("pendingV2Hash"))recheck(15)
            }
            catch(e:Exception){status="Pending: ${e.message?.take(160)?:e.javaClass.simpleName}";PersonalStore.worker.execute{if(a==Telegram.accountId)runCatching{PersonalStore.reload(a);PersonalStore.changed()}};if(a==Telegram.accountId&&(manualAccount==a||local(a).contains("pendingV2Hash")))recheck()}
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
                val confirmed=runCatching{confirmSent(a,m)}.getOrDefault(false)
                if(confirmed&&a==Telegram.accountId)request(true)
            }
        }
    }
    private data class Header(val message:Long,val owner:String,val hash:String)
    private fun header(m:TdApi.Message,chat:Long):Header?{
        if(m.chatId!=chat||m.id<=0||m.sendingState!=null)return null
        val c=m.content as? TdApi.MessageDocument?:return null
        val parts=c.caption.text.split(' ')
        if(parts.size!=3||parts[0]!=MARKER||!PersonalStore.validDevice(parts[1])||!parts[2].matches(Regex("[0-9a-f]{64}")))return null
        if(!PersonalDocumentNames.personal(c.document.fileName,parts[1],parts[2])||c.document.document.size !in 1L..MAX_COMPRESSED.toLong())return null
        return Header(m.id,parts[1],parts[2])
    }
    private fun headerJson(h:Header)=JSONObject().put("id",h.message).put("owner",h.owner).put("hash",h.hash)
    private fun readHeader(o:JSONObject)=Header(o.getLong("id"),o.getString("owner"),o.getString("hash"))
    private fun clearPending(p:SharedPreferences)=p.edit().remove("pendingV2").remove("pendingV2Hash").remove("pendingV2At")
    private fun download(a:Long,doc:TdApi.File):TdApi.File{
        checkSafe(a)
        try{
            val file=Telegram.call(TdApi.DownloadFile(doc.id,2,0,0,true)){a!=Telegram.accountId||!safe()||!enabled()} as TdApi.File
            checkSafe(a)
            check(file.local.isDownloadingCompleted){"Personal document download incomplete"}
            return file
        }catch(e:Exception){
            if(a==Telegram.accountId)runCatching{Telegram.send(TdApi.CancelDownloadFile(doc.id,false))}
            throw e
        }
    }
    private fun remotePayload(a:Long,m:TdApi.Message,h:Header):String{
        checkSafe(a)
        val doc=(m.content as TdApi.MessageDocument).document.document
        val file=download(a,doc)
        val f=File(file.local.path);require(f.length() in 1L..MAX_COMPRESSED.toLong())
        return PersonalWire.read(f,MAX_BYTES).also{require(PersonalWire.digest(it)==h.hash){"Confirmed document digest mismatch"}}
    }
    private fun confirmSent(a:Long,m:TdApi.Message):Boolean{
        checkAccount(a)
        val p=local(a)
        val h=header(m,p.getLong("savedChat",0))?:return false
        val id=PersonalStore.device()
        if(h.owner!=id||h.hash!=p.getString("pendingV2Hash",null))return false
        val persistent=File(app.filesDir,"replay-personal-v2-out/$a/$id/${h.hash}")
        val name="replay-personal-$id-${h.hash}.json.gz"
        val dir=if(File(persistent,name).isFile)persistent else File(app.cacheDir,"replay-personal-v2-out/$a/$id/${h.hash}")
        val file=File(dir,name)
        val staged=if(file.isFile&&file.length() in 1L..MAX_COMPRESSED.toLong())runCatching{
            PersonalWire.read(file,MAX_BYTES).takeIf{PersonalWire.digest(it)==h.hash}
        }.getOrNull()else null
        val raw=staged?:run{
            if(!safe())return false
            remotePayload(a,m,h)
        }
        require(PersonalWire.digest(raw)==h.hash)
        val records=decode(a,id,raw,2)
        PersonalStore.worker.submit<Unit>{checkAccount(a);PersonalStore.receive(a,"v2:${h.hash}",records,true)}.get()
        val editor=clearPending(p).remove("retryNotBefore").putLong("lastConfirmed",System.currentTimeMillis()).putLong("lastUpload",m.date.toLong()*1000L)
        // The plan was captured before creating this exact snapshot. It is not
        // used until the immutable payload has been acknowledged by TDLib.
        if(JSONObject(raw).optBoolean("checkpoint")){
            val planFile=File(dir,"prune.json")
            if(planFile.isFile&&!p.contains("prunePlan")){
                val plan=JSONObject(planFile.readText()).put("replacement",headerJson(h)).put("confirmedAt",System.currentTimeMillis())
                editor.putString("prunePlan",plan.toString())
            }
            editor.putLong("lastCheckpoint",h.message)
            if(JSONObject(raw).optJSONArray("covers")?.length()?.let{it>0}==true)editor.putBoolean("normalizedNamesScanned",true)
        }
        check(editor.commit())
        dir.deleteRecursively()
        status="Upload confirmed · ${PersonalStore.pendingCount(a)} records pending"
        Diagnostics.event("Account sync: upload confirmed")
        return true
    }
    /** Resolve temporary TDLib message IDs without relying on search indexing.
     * Only inspect a bounded recent history and the exact batch hash. */
    private fun reconcile(a:Long,chat:Long,p:SharedPreferences):String?{
        val hash=p.getString("pendingV2Hash",null)?:return null
        if(!hash.matches(Regex("[0-9a-f]{64}"))){clearPending(p).commit();return null}
        val id=PersonalStore.device()
        val mid=p.getLong("pendingV2",0)
        val sent=if(mid!=0L)runCatching{Telegram.call(TdApi.GetMessage(chat,mid)) as TdApi.Message}.getOrNull()else null
        if(sent!=null&&confirmSent(a,sent))return null
        val started=p.getLong("pendingV2At",0)
        val age=(System.currentTimeMillis()-started).coerceAtLeast(0)
        var from=0L
        var unrecognized=false
        fun inspect(m:TdApi.Message):Boolean{
            if(m.chatId!=chat||m.sendingState!=null)return false
            val caption=(m.content as? TdApi.MessageDocument)?.caption?.text
            if(caption!="$MARKER $id $hash")return false
            if(header(m,chat)==null){unrecognized=true;return false}
            return confirmSent(a,m)
        }
        if(sent!=null&&inspect(sent))return null
        val cutoff=(started/1000-300).coerceAtLeast(0)
        for(page in 0 until 3){
            checkSafe(a)
            val rows=(Telegram.call(TdApi.GetChatHistory(chat,from,0,100,false)) as TdApi.Messages).messages
            for(m in rows)if(inspect(m))return null
            val next=rows.lastOrNull()?.id?:0L
            if(next==0L||next==from||rows.any{it.date.toLong()<cutoff})break
            from=next
        }
        // The staged file may have been lost in an older build. The regular
        // verified reconciliation below can still restore and acknowledge it.
        var found=false
        scan(a,chat,hash,0){m->if(p.contains("pendingV2Hash")&&header(m,chat)?.let{it.owner==id&&it.hash==hash}==true){found=true;inspect(m)}else if(p.contains("pendingV2Hash"))inspect(m)}
        if(!p.contains("pendingV2Hash"))return null
        if(unrecognized)return "Telegram message found · unrecognized document name; upload not repeated"
        if(found)return "Confirmed message found · awaiting verified payload"
        if(sent!=null&&sent.sendingState is TdApi.MessageSendingStateFailed){Diagnostics.event("Account upload failed: ${sendError(sent)}");clearPending(p).putLong("retryNotBefore",System.currentTimeMillis()+120000L).commit();return null}
        if(sent?.sendingState is TdApi.MessageSendingStatePending||age<SyncPolicy.PENDING_RETRY_MS)
            return "Waiting for Telegram upload (${age/1000}s · ${PersonalStore.pendingCount(a)} records pending)"
        // No confirmation after bounded history + exact hash checks. Keep the
        // journal/outbox intact, permit an eventual retry rather than deadlock.
        clearPending(p).putLong("retryNotBefore",System.currentTimeMillis()+120000L).commit()
        Diagnostics.event("Account sync: upload not found; retry pending")
        return null
    }
    private fun prune(a:Long,chat:Long,p:SharedPreferences){
        val raw=p.getString("prunePlan",null)?:return
        checkSafe(a)
        val plan=JSONObject(raw)
        if(plan.getLong("chat")!=chat||plan.getString("account")!=a.toString())return
        val replacement=readHeader(plan.getJSONObject("replacement"))
        val anchor=runCatching{Telegram.call(TdApi.GetMessage(chat,replacement.message)) as TdApi.Message}.getOrNull()
        if(anchor==null||header(anchor,chat)!=replacement||!PersonalStore.seen(a,"v2:${replacement.hash}")){
            // A missing replacement can never authorize deletion. Eventually
            // abandon the plan without touching old documents.
            if(System.currentTimeMillis()-plan.optLong("confirmedAt",System.currentTimeMillis())>86400000L)p.edit().remove("prunePlan").commit()
            return
        }
        // Download/verify the actual confirmed replacement and its manifest,
        // never delete based solely on a local stage or a search result.
        val verified=remotePayload(a,anchor,replacement)
        val checkpoint=JSONObject(verified)
        require(checkpoint.optBoolean("checkpoint"))
        val replacementRecords=decode(a,replacement.owner,verified,2).associateBy{it.key}
        val covered=PersonalStore.strings(checkpoint.getJSONArray("covers")).toSet()
        val backup=plan.optLong("backup",0)
        val entries=plan.getJSONArray("entries");require(entries.length()<=1000)
        val candidates=mutableListOf<Header>()
        for(i in 0 until entries.length()){
            checkSafe(a)
            val old=readHeader(entries.getJSONObject(i))
            if(!SyncPolicy.canPrune(old.message,replacement.message,backup)||old.hash !in covered||!PersonalStore.seen(a,"v2:${old.hash}"))continue
            // Revalidate exact chat/message/hash/name before deleting. Neither
            // legacy snapshots nor lyrics nor other Saved Messages qualify.
            candidates.add(old)
        }
        var removed=0
        val verifiedFiles=mutableMapOf<Pair<Int,String>,Boolean>()
        for(batch in candidates.distinctBy{it.message}.chunked(50)){
            checkSafe(a)
            val requested=batch.associateBy{it.message}
            val live=Telegram.call(TdApi.GetMessages(chat,batch.map{it.message}.toLongArray())) as TdApi.Messages
            val verifiedIds=live.messages.mapNotNull{m->
                if(m==null)return@mapNotNull null
                val h=header(m,chat)?:return@mapNotNull null
                if(requested[h.message]!=h)return@mapNotNull null
                checkSafe(a)
                val file=(m.content as TdApi.MessageDocument).document.document
                val key=file.id to h.hash
                val safeToRemove=verifiedFiles.getOrPut(key){
                    val oldRecords=decode(a,h.owner,remotePayload(a,m,h),2)
                    oldRecords.all{old->
                        val winner=replacementRecords[old.key]
                        winner!=null&&SyncPolicy.dominates(winner.updated,winner.device,winner.value.toString(),old.updated,old.device,old.value.toString())
                    }
                }
                h.message.takeIf{safeToRemove}
            }.distinct()
            if(verifiedIds.isEmpty())continue
            checkSafe(a)
            val current=Telegram.call(TdApi.GetMessage(chat,replacement.message)) as TdApi.Message
            check(header(current,chat)==replacement){"Confirmed checkpoint no longer available"}
            checkSafe(a)
            check(Telegram.call(TdApi.DeleteMessages(chat,verifiedIds.toLongArray(),true)) is TdApi.Ok)
            removed+=verifiedIds.size
        }
        p.edit().remove("prunePlan").putInt("lastPruned",removed).commit()
        Diagnostics.event("Account sync: compacted $removed confirmed documents")
    }
    private fun scan(a:Long,chat:Long,marker:String,cutoff:Long,accept:(TdApi.Message)->Unit){
        var from=0L
        while(true){
            checkSafe(a)
            val q=TdApi.SearchChatMessages().apply{chatId=chat;query=marker;fromMessageId=from;offset=0;limit=100;filter=TdApi.SearchMessagesFilterDocument()}
            val page=Telegram.call(q) as TdApi.FoundChatMessages
            for(m in page.messages)if(m.date.toLong()>=cutoff&&m.sendingState==null)accept(m)
            val next=page.nextFromMessageId
            if(next==0L||next==from||page.messages.any{it.date.toLong()<cutoff})break
            from=next
        }
    }
    private fun scanRecent(a:Long,chat:Long,maxPages:Int,accept:(TdApi.Message)->Unit){
        var from=0L
        repeat(maxPages){
            checkSafe(a)
            val rows=(Telegram.call(TdApi.GetChatHistory(chat,from,0,100,false)) as TdApi.Messages).messages
            for(m in rows)if(m.sendingState==null)accept(m)
            val next=rows.lastOrNull()?.id?:0L
            if(next==0L||next==from)return
            from=next
        }
    }
    private fun sync(a:Long):String{
        checkSafe(a)
        val chat=(Telegram.call(TdApi.CreatePrivateChat(a,false)) as TdApi.Chat).id
        val id=PersonalStore.device();val p=local(a)
        p.edit().putLong("savedChat",chat).apply()
        status="Checking Saved Messages…"
        reconcile(a,chat,p)?.let{return it}
        if(p.contains("prunePlan"))runCatching{prune(a,chat,p)}.onFailure{Diagnostics.event("Account sync: compaction cleanup pending")}
        checkSafe(a)
        val now=System.currentTimeMillis()/1000
        val repair=!p.getBoolean("normalizedNamesScanned",false)
        val full=repair||!p.contains("v2FullAt")||manualAccount==a||now-p.getLong("v2FullAt",0)>86400L||p.getLong("v2ScanAt",0)>now
        val cutoff=if(full)0L else (p.getLong("v2ScanAt",0)-172800L).coerceAtLeast(0)
        PersonalStore.worker.submit<Unit>{checkAccount(a);PersonalStore.seedOutbox(a)}.get()
        var imported=false
        fun ingest(m:TdApi.Message,owner:String,token:String,hash:String?,version:Int){
            if(PersonalStore.seen(a,token))return
            checkSafe(a)
            val doc=(m.content as TdApi.MessageDocument).document.document
            val file=download(a,doc)
            val f=File(file.local.path)
            require(f.length() in 1L..(if(version==2)MAX_COMPRESSED else MAX_BYTES).toLong())
            val raw=if(version==2)PersonalWire.read(f,MAX_BYTES)else f.readText(Charsets.UTF_8)
            if(hash!=null)require(PersonalWire.digest(raw)==hash){"Personal batch digest mismatch"}
            val records=decode(a,owner,raw,version)
            PersonalStore.worker.submit<Unit>{checkAccount(a);PersonalStore.receive(a,token,records,version==2&&owner==id)}.get()
            if(version==2&&owner==id)p.edit().putLong("lastUpload",maxOf(p.getLong("lastUpload",0),m.date.toLong()*1000L)).apply()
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
        val documents=linkedMapOf<Long,Header>()
        fun accept(m:TdApi.Message){
            val h=header(m,chat)?:return
            if(documents.containsKey(h.message))return
            if(h.hash==p.getString("pendingV2Hash",null)&&h.owner==id)confirmSent(a,m)
            ingest(m,h.owner,"v2:${h.hash}",h.hash,2)
            if(PersonalStore.seen(a,"v2:${h.hash}")&&documents.size<1000)documents[h.message]=h
        }
        scanRecent(a,chat,if(full)3 else 1,::accept)
        scan(a,chat,MARKER,cutoff,::accept)
        checkAccount(a)
        p.edit().putLong("v2ScanAt",now).putLong("lastScan",System.currentTimeMillis()).putInt("lastDocuments",documents.size).putInt("lastBatches",documents.values.map{it.hash}.toSet().size).apply{if(full)putLong("v2FullAt",now)}.apply()
        Diagnostics.event("Account sync: scanned ${documents.size} verified documents / ${documents.values.map{it.hash}.toSet().size} unique batches")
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
            if(AudioOptions.mergeProfiles(a)){
                changed=true
                Diagnostics.event("Account sync: EQ profile definitions updated")
            }
            val selected=Library.sources(a).associate{it.key to it.name}
            val selection=PersonalStore.record(a,"sources")
            if(selection==null)sourceRecord(a,selected)
            else {val desired=sources(selection.value);if(desired!=selected){Library.select(a,desired);changed=true}}
            if(changed){
                PersonalStore.reload(a);PersonalStore.changed();Indexer.changed()
                PlaybackService.applyPersonalSettings(a,Library.tracks(a).mapTo(hashSetOf()){it.key})
                Lyrics.settingsChanged()
            }
        }.get()
        checkSafe(a)
        val outstanding=p.getString("pendingV2Hash",null)
        if(outstanding!=null)return "Waiting for Telegram upload (${PersonalStore.pendingCount(a)} pending)"
        val manual=manualAccount==a
        val retryAt=p.getLong("retryNotBefore",0)
        if(!manual&&retryAt>System.currentTimeMillis())return "Upload retry scheduled (${(retryAt-System.currentTimeMillis())/1000}s)"
        val count=PersonalStore.pendingCount(a)
        val lastUpload=p.getLong("lastUpload",0)
        val due=SyncPolicy.publicationDue(System.currentTimeMillis(),lastUpload,manual)||(count>=512&&System.currentTimeMillis()-lastUpload>=300000L)
        val hasCheckpoint=p.contains("lastCheckpoint")
        val checkpoint=SyncPolicy.checkpointDue(documents.size,hasCheckpoint&&!repair,count>0,due,manual)&&!p.contains("prunePlan")
        // A successful post-upgrade scan includes both legacy and normalized
        // filenames. Retry a manageable migration if interrupted before staging.
        if(!repair||documents.size<3||!checkpoint)p.edit().putBoolean("normalizedNamesScanned",true).apply()
        val output=File(app.filesDir,"replay-personal-v2-out/$a/$id")
        var records=emptyList<PersonalRecord>()
        var json:String?=null
        var compact=false
        if(checkpoint){
            // Every candidate is a verified, merged V2 batch. PersonalStore never
            // discards record versions/tombstones: a full snapshot dominates every
            // version of every such batch, including histories from offline devices.
            val snapshot=PersonalStore.worker.submit<List<PersonalRecord>>{checkAccount(a);PersonalStore.records(a)}.get()
            val encoded=runCatching{encode(a,id,snapshot,true,documents.values.map{it.hash}.toSet())}.getOrNull()
            if(snapshot.isNotEmpty()&&encoded!=null&&encoded.toByteArray(Charsets.UTF_8).size<=4*1024*1024&&(encoded.toByteArray(Charsets.UTF_8).size<=SyncPolicy.SMALL_SNAPSHOT_BYTES||documents.size>=SyncPolicy.COMPACT_AT||manual)){
                records=snapshot;json=encoded;compact=true
            }
        }
        if(json==null){
            if(repair)p.edit().putBoolean("normalizedNamesScanned",true).apply()
            if(count==0){if(manualAccount==a)manualAccount=0L;return if(p.contains("prunePlan"))"Upload confirmed · consolidation cleanup pending" else if(documents.size>=SyncPolicy.COMPACT_AT&&!compact)"Synchronized · large journal retained" else "Synchronized"}
            if(!due)return "Local changes saved · $count records queued (uploads every 30 min)"
            records=PersonalStore.pending(a)
            if(records.isEmpty())return "Synchronized"
            json=encode(a,id,records)
        }
        // A single immutable publication per pass; no burst of tiny documents.
        checkSafe(a)
        val payload=checkNotNull(json)
        val hash=PersonalWire.digest(payload)
        output.deleteRecursively()
        val dir=File(output,hash).apply{mkdirs()}
        val out=File(dir,"replay-personal-$id-$hash.json.gz")
        PersonalWire.write(out,payload)
        require(out.length() in 1L..MAX_COMPRESSED.toLong()){"Compressed personal batch exceeds limit"}
        if(compact){
            val previous=p.getLong("lastCheckpoint",0)
            val backup=if(documents.containsKey(previous))previous else documents.keys.maxOrNull()?:0L
            val entries=JSONArray();documents.values.forEach{entries.put(headerJson(it))}
            File(dir,"prune.json").writeText(JSONObject().put("account",a.toString()).put("chat",chat).put("backup",backup).put("entries",entries).toString())
        }
        val content=TdApi.InputMessageDocument().apply{
            document=TdApi.InputDocument().apply{document=TdApi.InputFileLocal(out.absolutePath);thumbnail=null;disableContentTypeDetection=true}
            caption=TdApi.FormattedText("$MARKER $id $hash",emptyArray())
        }
        status=if(compact)"Uploading consolidated personal snapshot…" else "Uploading ${records.size} personal records…"
        checkSafe(a)
        check(p.edit().putString("pendingV2Hash",hash).putLong("pendingV2At",System.currentTimeMillis()).remove("pendingV2").commit())
        val sent=Telegram.call(TdApi.SendMessage().apply{chatId=chat;inputMessageContent=content}) as TdApi.Message
        if(manualAccount==a)manualAccount=0L
        if(sent.sendingState!=null){
            p.edit().putLong("pendingV2",sent.id).commit()
            return "Waiting for Telegram upload (${records.size} records)"
        }
        if(confirmSent(a,sent)){
            if(compact&&safe())runCatching{prune(a,chat,p)}.onFailure{Diagnostics.event("Account sync: compaction cleanup pending")}
            val remaining=PersonalStore.pendingCount(a)
            return if(p.contains("prunePlan"))"Upload confirmed · consolidation cleanup pending" else if(remaining==0)"Synchronized" else "$remaining records pending"
        }
        return "Waiting for Telegram upload confirmation"
    }
}
