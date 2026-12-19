package replay.app

import android.content.Context
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** An independent, opt-in Saved Messages cache. Captions index short fingerprint tokens;
 * the payload verifies the full fingerprint, account, provider, timing and SHA-256 digest.
 * Read on demand: restoring a device does not download the entire lyric collection. */
internal object LyricsCloud {
    private const val MARKER="ReplayLyricsV1"
    private const val MAX_RAW=4*1024*1024
    private const val MAX_ZIP=2*1024*1024
    private val digestPattern=Regex("[0-9a-f]{64}")
    private val tokenPattern=Regex("[0-9a-f]{24}")
    private val providers=setOf("Better Lyrics","LRCLIB","Lyrically")
    @Volatile private var message="Waiting for account sync"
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
    private fun stage(a:Long,hash:String)=File(File(Library.app.cacheDir,"replay-lyrics-out/$a"),"replay-lyrics-$hash.json.gz")
    private fun encode(a:Long,id:String,records:List<CloudLyric>):String {
        val arr=JSONArray()
        for(x in records){val r=x.record;arr.put(JSONObject().put("fingerprint",x.fingerprint).put("provider",r.source).put("lyrics",r.raw).put("precision",r.quality).put("obtained",r.obtained))}
        return JSONObject().put("version",1).put("account",a.toString()).put("device",id).put("records",arr).toString().also{require(it.toByteArray(Charsets.UTF_8).size<=MAX_RAW)}
    }
    private fun decode(a:Long,owner:String,text:String):List<CloudLyric>{
        val root=JSONObject(text)
        require(root.getInt("version")==1&&root.getString("account")==a.toString()&&root.getString("device")==owner)
        val arr=root.getJSONArray("records");require(arr.length() in 1..16)
        val records=(0 until arr.length()).map{i->
            val o=arr.getJSONObject(i);val fp=o.getString("fingerprint");val source=o.getString("provider");val raw=o.getString("lyrics");val quality=o.getInt("precision");val obtained=o.getLong("obtained")
            require(digestPattern.matches(fp)&&source in providers&&raw.isNotBlank()&&raw.length<=LyricText.MAX_CHARS&&obtained in 1L..(System.currentTimeMillis()+86400000L))
            val parsed=LyricText.parse(raw);require(parsed.lines.isNotEmpty()&&parsed.precision==quality&&quality in 0..2)
            CloudLyric(fp,LyricRecord("FOUND",source,raw,quality,Long.MAX_VALUE,obtained))
        }
        require(records.map{it.fingerprint}.distinct().size==records.size)
        return records
    }
    private data class Header(val owner:String,val hash:String,val tokens:Set<String>,val file:TdApi.File)
    private fun header(m:TdApi.Message):Header?{
        if(m.sendingState!=null)return null
        val content=m.content as? TdApi.MessageDocument?:return null
        val parts=content.caption.text.split(' ')
        if(parts.size !in 4..19||parts[0]!=MARKER||!PersonalStore.validDevice(parts[1])||!digestPattern.matches(parts[2]))return null
        val tokens=parts.drop(3)
        if(tokens.any{!tokenPattern.matches(it)}||tokens.distinct().size!=tokens.size)return null
        if(content.document.fileName!="replay-lyrics-${parts[2]}.json.gz"||content.document.document.size !in 1L..MAX_ZIP.toLong())return null
        return Header(parts[1],parts[2],tokens.toSet(),content.document.document)
    }
    private fun read(a:Long,h:Header,f:File):List<CloudLyric>{
        require(f.length() in 1L..MAX_ZIP.toLong())
        val raw=PersonalWire.read(f,MAX_RAW)
        require(PersonalWire.digest(raw)==h.hash){"Lyrics cache digest mismatch"}
        val records=decode(a,h.owner,raw)
        require(records.map{it.fingerprint.take(24)}.toSet()==h.tokens)
        return records
    }
    private fun search(a:Long,chat:Long,term:String,still:()->Boolean,visit:(TdApi.Message)->Boolean){
        var from=0L
        repeat(5){
            if(!valid(a)||!still())return
            val q=TdApi.SearchChatMessages().apply{chatId=chat;query=term;fromMessageId=from;offset=0;limit=50;filter=TdApi.SearchMessagesFilterDocument()}
            val page=Telegram.call(q){!valid(a)||!still()} as TdApi.FoundChatMessages
            for(m in page.messages){if(!valid(a)||!still()||!visit(m))return}
            val next=page.nextFromMessageId;if(next==0L||next==from)return;from=next
        }
    }
    fun lookup(a:Long,fp:String,still:()->Boolean){
        ensure(a);if(!still())return
        val prior=LyricStore.remote(a,fp)
        val chat=savedChat(a);val token=fp.take(24);val visited=hashSetOf<String>()
        var searched=0
        search(a,chat,token,still){m->
            val h=header(m)
            if(h==null||token !in h.tokens||!visited.add(h.hash))true
            else{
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
                }
                searched<6&&(LyricStore.remote(a,fp)?.quality?:-1)<2
            }
        }
        val result=LyricStore.remote(a,fp)
        if(result?.status=="FOUND"&&(prior?.status!="FOUND"||prior?.raw!=result.raw||prior?.source!=result.source)){
            message="Restored from personal cache"
            Diagnostics.event("Lyrics: personal cache hit")
        }
    }
    // Called on PersonalSync's existing serialized worker, never on a playback or TDLib thread.
    fun publish(a:Long,chat:Long,id:String){
        if(!valid(a)||chat==0L)return
        if(!Lyrics.cloudUploadSafe()){message="Waiting for playback buffer";return}
        val p=prefs(a);p.edit().putLong("chat",chat).apply()
        val pending=p.getString("pendingHash",null)
        if(pending!=null){
            val file=stage(a,pending)
            var found:TdApi.Message?=null
            search(a,chat,pending,{true}){m->
                val h=header(m)
                if(h?.hash==pending&&h.owner==id){found=m;false}else true
            }
            if(found!=null&&file.isFile){confirm(a,found!!);if(p.getString("pendingHash",null)==null)return}
            val mid=p.getLong("pendingId",0)
            val state=if(mid!=0L)runCatching{(Telegram.call(TdApi.GetMessage(chat,mid)) as TdApi.Message).sendingState}.getOrNull()else null
            if(state is TdApi.MessageSendingStatePending||
               (state !is TdApi.MessageSendingStateFailed&&System.currentTimeMillis()-p.getLong("pendingAt",0)<120000L)){
                message="Waiting for Telegram upload";return
            }
            clearPending(a,pending)
        }
        ensure(a)
        val records=LyricStore.pending(a)
        if(records.isEmpty()){message="No pending lyrics";return}
        val json=encode(a,id,records);val hash=PersonalWire.digest(json)
        val file=stage(a,hash);file.parentFile?.mkdirs();PersonalWire.write(file,json)
        require(file.length() in 1L..MAX_ZIP.toLong())
        val tokens=records.map{it.fingerprint.take(24)}.distinct().joinToString(" ")
        val content=TdApi.InputMessageDocument().apply{
            document=TdApi.InputDocument().apply{document=TdApi.InputFileLocal(file.absolutePath);thumbnail=null;disableContentTypeDetection=true}
            caption=TdApi.FormattedText("$MARKER $id $hash $tokens",emptyArray())
        }
        // Persist the hash before submitting; the sending callback can arrive very quickly.
        p.edit().putString("pendingHash",hash).putLong("pendingAt",System.currentTimeMillis()).remove("pendingId").commit()
        ensure(a)
        val sent=Telegram.call(TdApi.SendMessage().apply{chatId=chat;inputMessageContent=content}) as TdApi.Message
        if(sent.sendingState!=null){
            p.edit().putLong("pendingId",sent.id).commit()
            message="Waiting for Telegram upload (${records.size} lyrics)"
        }else confirm(a,sent)
    }
    fun matches(m:TdApi.Message)=(m.content as? TdApi.MessageDocument)?.caption?.text?.startsWith("$MARKER ")==true
    fun confirm(a:Long,m:TdApi.Message){
        if(!valid(a)||m.chatId!=prefs(a).getLong("chat",0))return
        val h=header(m)?:return
        if(h.owner!=PersonalStore.device()||h.hash!=prefs(a).getString("pendingHash",null))return
        val file=stage(a,h.hash);if(!file.isFile)return
        val records=read(a,h,file)
        LyricStore.acknowledge(a,records)
        clearPending(a,h.hash)
        message="${records.size} lyrics confirmed; ${LyricStore.pendingCount(a)} pending"
        Diagnostics.event("Lyrics: personal cache batch confirmed (${records.size})")
    }
    private fun clearPending(a:Long,hash:String){
        prefs(a).edit().remove("pendingHash").remove("pendingAt").remove("pendingId").commit()
        stage(a,hash).delete()
    }
    fun failure(e:Exception){message="Pending: ${e.message?.take(100)?:e.javaClass.simpleName}"}
}
