package replay.app

import android.content.Context
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Independent opt-in lyrics cache. V2 stores a fixed-size probabilistic index
 * in each caption. A local catalogue of captions avoids a second remote index document
 * or downloading the entire collection; exact records and payload digests are verified. */
internal object LyricsCloud {
    private const val LEGACY="ReplayLyricsV1"
    private const val MARKER="ReplayLyricsV2"
    private const val MAX_BATCH=256
    private const val TARGET_ZIP=1024*1024
    private const val MAX_RAW=4*1024*1024
    private const val MAX_ZIP=2*1024*1024
    private val digestPattern=Regex("[0-9a-f]{64}")
    private val tokenPattern=Regex("[0-9a-f]{24}")
    private val providers=setOf("Better Lyrics","LRCLIB","Lyrically")
    @Volatile private var message="Waiting for account sync"
    @Volatile private var flushAccount=0L
    private data class Catalogue(val account:Long,val expires:Long,val headers:List<Header>)
    @Volatile private var catalogue:Catalogue?=null
    fun flush(){flushAccount=Telegram.accountId}
    private fun index(records:List<CloudLyric>)=LyricBatchIndex().apply{records.forEach{add(it.fingerprint)}}
    private fun prefs(a:Long)=Library.app.getSharedPreferences("lyrics-cloud-$a",Context.MODE_PRIVATE)
    fun configured():Boolean=Telegram.accountId.let{it!=0L&&prefs(it).getBoolean("enabled",false)}
    fun enabled()=configured()&&PersonalSync.enabled()
    fun debug()=if(enabled())message else "Disabled"
    fun enable(on:Boolean){
        val a=Telegram.accountId;if(a==0L)return
        prefs(a).edit().putBoolean("enabled",on).apply()
        message=if(on)"Waiting for account sync" else "Disabled"
        Lyrics.cloudChanged()
        if(on){PersonalSync.request(true)}
    }
    private fun valid(a:Long)=a!=0L&&a==Telegram.accountId&&enabled()&&Telegram.isConnected()
    private fun ensure(a:Long){check(valid(a)){"Lyrics cache sync unavailable"}}
    private fun savedChat(a:Long):Long{
        ensure(a)
        val p=prefs(a);val cached=p.getLong("chat",0)
        if(cached!=0L)return cached
        return (Telegram.call(TdApi.CreatePrivateChat(a,false)) as TdApi.Chat).id.also{p.edit().putLong("chat",it).apply()}
    }
    private fun stage(a:Long,hash:String)=File(File(Library.app.filesDir,"replay-lyrics-out/$a"),"replay-lyrics-$hash.json.gz")
    private fun existingStage(a:Long,hash:String)=stage(a,hash).takeIf{it.isFile}?:File(File(Library.app.cacheDir,"replay-lyrics-out/$a"),"replay-lyrics-$hash.json.gz")
    private fun encode(a:Long,id:String,records:List<CloudLyric>):String {
        val arr=JSONArray()
        for(x in records){val r=x.record;arr.put(JSONObject().put("fingerprint",x.fingerprint).put("provider",r.source).put("lyrics",r.raw).put("precision",r.quality).put("obtained",r.obtained))}
        return JSONObject().put("version",2).put("account",a.toString()).put("device",id).put("records",arr).toString().also{require(it.toByteArray(Charsets.UTF_8).size<=MAX_RAW)}
    }
    private fun decode(a:Long,owner:String,text:String,version:Int):List<CloudLyric>{
        val root=JSONObject(text)
        require(root.getInt("version")==version&&root.getString("account")==a.toString()&&root.getString("device")==owner)
        val arr=root.getJSONArray("records");require(arr.length() in 1..(if(version==1)16 else MAX_BATCH))
        val records=(0 until arr.length()).map{i->
            val o=arr.getJSONObject(i);val fp=o.getString("fingerprint");val source=o.getString("provider");val raw=o.getString("lyrics");val quality=o.getInt("precision");val obtained=o.getLong("obtained")
            require(digestPattern.matches(fp)&&source in providers&&raw.isNotBlank()&&raw.length<=LyricText.MAX_CHARS&&obtained in 1L..(System.currentTimeMillis()+86400000L))
            val parsed=LyricText.parse(raw);require(parsed.lines.isNotEmpty()&&parsed.precision==quality&&quality in 0..2)
            CloudLyric(fp,LyricRecord("FOUND",source,raw,quality,Long.MAX_VALUE,obtained))
        }
        require(records.map{it.fingerprint}.distinct().size==records.size)
        return records
    }
    private data class Header(val owner:String,val hash:String,val tokens:Set<String>,val filter:LyricBatchIndex?,val file:TdApi.File){
        val version get()=if(filter==null)1 else 2
        fun mightContain(fp:String)=filter?.mightContain(fp)?: (fp.take(24) in tokens)
    }
    private fun header(m:TdApi.Message):Header?{
        if(m.sendingState!=null)return null
        val content=m.content as? TdApi.MessageDocument?:return null
        val parts=content.caption.text.split(' ')
        if(parts.size<4||!PersonalStore.validDevice(parts[1])||!digestPattern.matches(parts[2]))return null
        if(!PersonalDocumentNames.lyrics(content.document.fileName,parts[2])||content.document.document.size !in 1L..MAX_ZIP.toLong())return null
        if(parts[0]==MARKER&&parts.size==4){
            val filter=runCatching{LyricBatchIndex.decode(parts[3])}.getOrNull()?:return null
            return Header(parts[1],parts[2],emptySet(),filter,content.document.document)
        }
        if(parts[0]!=LEGACY||parts.size !in 4..19)return null
        val tokens=parts.drop(3)
        if(tokens.any{!tokenPattern.matches(it)}||tokens.distinct().size!=tokens.size)return null
        return Header(parts[1],parts[2],tokens.toSet(),null,content.document.document)
    }
    private fun read(a:Long,h:Header,f:File):List<CloudLyric>{
        require(f.length() in 1L..(if(h.version==2)TARGET_ZIP else MAX_ZIP).toLong())
        val raw=PersonalWire.read(f,MAX_RAW)
        require(PersonalWire.digest(raw)==h.hash){"Lyrics cache digest mismatch"}
        val records=decode(a,h.owner,raw,h.version)
        if(h.version==2)require(index(records).encode()==h.filter?.encode())
        else require(records.map{it.fingerprint.take(24)}.toSet()==h.tokens)
        return records
    }
    private fun search(a:Long,chat:Long,term:String,still:()->Boolean,maxPages:Int=5,visit:(TdApi.Message)->Boolean):Boolean{
        var from=0L
        repeat(maxPages){
            if(!valid(a)||!still())return false
            val q=TdApi.SearchChatMessages().apply{chatId=chat;query=term;fromMessageId=from;offset=0;limit=50;filter=TdApi.SearchMessagesFilterDocument()}
            val page=Telegram.call(q){!valid(a)||!still()} as TdApi.FoundChatMessages
            for(m in page.messages){if(!valid(a)||!still()||!visit(m))return false}
            val next=page.nextFromMessageId;if(next==0L||next==from)return true;from=next
        }
        return false
    }
    private fun catalogue(a:Long,chat:Long,still:()->Boolean):List<Header>{
        val now=android.os.SystemClock.elapsedRealtime()
        catalogue?.takeIf{it.account==a&&it.expires>now}?.let{return it.headers}
        val indexed=linkedMapOf<String,Header>()
        val complete=search(a,chat,MARKER,still,40){m->header(m)?.takeIf{it.version==2}?.let{indexed.putIfAbsent(it.hash,it)};true}
        if(valid(a)&&still()&&(complete||indexed.isNotEmpty()))catalogue=Catalogue(a,now+if(complete)300000 else 60000,indexed.values.toList())
        return indexed.values.toList()
    }
    fun lookup(a:Long,fp:String,still:()->Boolean){
        ensure(a);if(!still())return
        val prior=LyricStore.remote(a,fp)
        val chat=savedChat(a);val token=fp.take(24);val visited=hashSetOf<String>()
        var searched=0
        fun fetch(h:Header):Boolean{
            if(!valid(a)||!still()||searched>=8||(LyricStore.remote(a,fp)?.quality?:-1)>=2)return false
            if(!h.mightContain(fp)||!visited.add(h.hash))return true
            searched++
            try{
                val file=Telegram.call(TdApi.DownloadFile(h.file.id,2,0,0,true)){!valid(a)||!still()} as TdApi.File
                if(file.local.isDownloadingCompleted&&valid(a)&&still()){
                    val records=read(a,h,File(file.local.path))
                    for(x in records)if(valid(a))LyricStore.putRemote(a,x.fingerprint,x.record,true)
                    Lyrics.cloudChanged()
                }
            }catch(e:Exception){
                if(!valid(a)||!still())runCatching{if(Telegram.accountId==a)Telegram.send(TdApi.CancelDownloadFile(h.file.id,false))}
                else Diagnostics.event("Lyrics: personal document read failed (${e.javaClass.simpleName})")
            }
            return searched<8&&(LyricStore.remote(a,fp)?.quality?:-1)<2
        }
        for(h in catalogue(a,chat,still))if(!fetch(h))break
        // Previously uploaded V1 documents remain readable by their exact token.
        if(valid(a)&&still()&&(LyricStore.remote(a,fp)?.quality?:-1)<2)
            search(a,chat,token,still){m->val h=header(m);h==null||h.version!=1||fetch(h)}
        val result=LyricStore.remote(a,fp)
        if(result?.status=="FOUND"&&(prior?.status!="FOUND"||prior?.raw!=result.raw||prior?.source!=result.source)){
            message="Restored from personal cache"
            Diagnostics.event("Lyrics: personal cache hit")
        }
    }
    // Called on PersonalSync's existing serialized worker, never on a playback or TDLib thread.
    fun publish(a:Long,chat:Long,id:String){
        if(!valid(a)||chat==0L)return
        if(!Lyrics.cloudUploadSafe()||!PlaybackService.accountSyncIdle()||Downloads.isClearing){message="Waiting for idle playback";return}
        val p=prefs(a);p.edit().putLong("chat",chat).apply()
        val pending=p.getString("pendingHash",null)
        if(pending!=null){
            val mid=p.getLong("pendingId",0)
            val pendingMessage=if(mid!=0L)runCatching{Telegram.call(TdApi.GetMessage(chat,mid)) as TdApi.Message}.getOrNull()else null
            var unrecognized=false
            fun inspect(m:TdApi.Message):Boolean{
                if(m.chatId!=chat||m.sendingState!=null)return false
                val caption=(m.content as? TdApi.MessageDocument)?.caption?.text?:return false
                if(!caption.startsWith("$MARKER $id $pending "))return false
                val h=header(m)
                if(h==null||h.hash!=pending||h.owner!=id){unrecognized=true;return false}
                confirm(a,m)
                return p.getString("pendingHash",null)==null
            }
            if(pendingMessage!=null&&inspect(pendingMessage))return
            val recent=Telegram.call(TdApi.GetChatHistory(chat,0,0,100,false)) as TdApi.Messages
            for(m in recent.messages)if(inspect(m))return
            search(a,chat,pending,{true}){m->!inspect(m)}
            if(p.getString("pendingHash",null)==null)return
            if(unrecognized){message="Telegram message found · unrecognized lyric document; upload not repeated";return}
            val state=pendingMessage?.sendingState
            if(state is TdApi.MessageSendingStatePending||
               (state !is TdApi.MessageSendingStateFailed&&System.currentTimeMillis()-p.getLong("pendingAt",0)<600000L)){
                message="Waiting for Telegram upload (${(System.currentTimeMillis()-p.getLong("pendingAt",0))/1000}s)";return
            }
            clearPending(a,pending)
        }
        ensure(a)
        var records=LyricStore.pending(a)
        if(records.isEmpty()){message="No pending lyrics";if(flushAccount==a)flushAccount=0;return}
        if(LyricStore.pendingCount(a)<MAX_BATCH&&flushAccount!=a&&System.currentTimeMillis()-records.first().record.obtained<86400000L){
            message="Collecting lyrics (${LyricStore.pendingCount(a)} pending; Sync now to upload)";return
        }
        var hash=""
        lateinit var file:File
        while(true){
            val json=encode(a,id,records);hash=PersonalWire.digest(json)
            file=stage(a,hash);file.parentFile?.mkdirs();PersonalWire.write(file,json)
            if(file.length() in 1L..TARGET_ZIP.toLong())break
            file.delete();require(records.size>1){"Single lyric exceeds upload limit"};records=records.take(records.size/2)
        }
        val filter=index(records).encode()
        val captionText="$MARKER $id $hash $filter"
        require(captionText.length<=1024){"Lyric index caption exceeds limit"}
        if(flushAccount==a)flushAccount=0
        val content=TdApi.InputMessageDocument().apply{
            document=TdApi.InputDocument().apply{document=TdApi.InputFileLocal(file.absolutePath);thumbnail=null;disableContentTypeDetection=true}
            this.caption=TdApi.FormattedText(captionText,emptyArray())
        }
        if(!PlaybackService.accountSyncIdle()||Downloads.isClearing)return
        // Persist the hash before submitting; the sending callback can arrive very quickly.
        p.edit().putString("pendingHash",hash).putLong("pendingAt",System.currentTimeMillis()).remove("pendingId").commit()
        ensure(a)
        val sent=Telegram.call(TdApi.SendMessage().apply{chatId=chat;inputMessageContent=content}) as TdApi.Message
        if(sent.sendingState!=null){
            p.edit().putLong("pendingId",sent.id).commit()
            message="Waiting for Telegram upload (${records.size} lyrics)"
        }else confirm(a,sent)
    }
    fun matches(m:TdApi.Message)=(m.content as? TdApi.MessageDocument)?.caption?.text?.let{it.startsWith("$MARKER ")||it.startsWith("$LEGACY ")}==true
    fun failed(a:Long,m:TdApi.Message){
        if(a!=Telegram.accountId||m.chatId!=prefs(a).getLong("chat",0)||!matches(m))return
        message="Telegram rejected lyrics upload: ${PersonalSync.sendError(m)}"
        Diagnostics.event("Lyrics cache: $message")
    }
    fun confirm(a:Long,m:TdApi.Message){
        if(!valid(a)||m.chatId!=prefs(a).getLong("chat",0))return
        val h=header(m)?:return
        if(h.owner!=PersonalStore.device()||h.hash!=prefs(a).getString("pendingHash",null))return
        val file=existingStage(a,h.hash)
        val records=if(file.isFile)read(a,h,file) else {
            if(!PlaybackService.accountSyncIdle()||Downloads.isClearing)return
            val remote=try{
                Telegram.call(TdApi.DownloadFile(h.file.id,2,0,0,true)){!valid(a)||!PlaybackService.accountSyncIdle()||Downloads.isClearing} as TdApi.File
            }catch(e:Exception){
                if(a==Telegram.accountId)runCatching{Telegram.send(TdApi.CancelDownloadFile(h.file.id,false))}
                throw e
            }
            if(!remote.local.isDownloadingCompleted||!valid(a))return
            read(a,h,File(remote.local.path))
        }
        LyricStore.acknowledge(a,records)
        clearPending(a,h.hash)
        catalogue=null
        message="${records.size} lyrics confirmed; ${LyricStore.pendingCount(a)} pending"
        Diagnostics.event("Lyrics: personal cache batch confirmed (${records.size})")
    }
    private fun clearPending(a:Long,hash:String){
        prefs(a).edit().remove("pendingHash").remove("pendingAt").remove("pendingId").commit()
        existingStage(a,hash).delete()
        stage(a,hash).delete()
    }
    fun failure(e:Exception){message="Pending: ${e.message?.take(100)?:e.javaClass.simpleName}"}
}
