package replay.app

import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.IOException

/** Consumer of Enricher's advisory metadata. No audio download is issued here.
 * Runs on Indexer's serialized worker, after its normal source-specific index pass.
 */
internal object CatalogImporter {
    @Volatile private var foreground=false
    @Volatile private var status="Waiting for sync"
    @Volatile private var received=0
    @Volatile private var imported=0
    @Volatile private var rejected=0
    @Volatile private var skipped=0
    @Volatile private var stored=0
    private fun prefs(a:Long)=Library.app.getSharedPreferences("catalog-$a",android.content.Context.MODE_PRIVATE)
    fun enabled(a:Long=Telegram.accountId)=a!=0L&&prefs(a).getBoolean("enabled",false)
    fun trusted(a:Long)=prefs(a).getStringSet("senders",emptySet()).orEmpty().toSet()
    fun configure(a:Long,on:Boolean,senders:Set<String>){
        check(a==Telegram.accountId&&a!=0L)
        val old=trusted(a)
        // Do not widen sender trust globally or synchronize this local setting.
        prefs(a).edit().putBoolean("enabled",on).putStringSet("senders",senders).apply()
        if(old!=senders)Indexer.worker.execute{if(a==Telegram.accountId)Library.catalogResetScan(a)}
    }
    fun foreground(on:Boolean){foreground=on}
    fun debug():String{
        val a=Telegram.accountId
        return if(!enabled(a))"Catalog: disabled" else "Catalog: $status | documents $received | imported $imported | indexed $stored | rejected $rejected | skipped $skipped"
    }
    private fun safe(a:Long)=foreground&&a==Telegram.accountId&&enabled(a)&&Telegram.isConnected()&&!Downloads.isClearing&&PlaybackService.accountSyncIdle()&&
        (Telegram.isWifi()||(Telegram.isMobile()&&MetadataIndexer.mobileAllowed()))
    private fun checkSafe(a:Long){if(!safe(a))throw IOException("Catalog paused: waiting for idle playback / allowed network")}
    private fun accepted(a:Long,m:TdApi.Message):Boolean=when(val sender=m.senderId){
        is TdApi.MessageSenderUser->sender.userId==a||sender.userId.toString() in trusted(a)
        is TdApi.MessageSenderChat->sender.chatId.toString() in trusted(a)
        else->false
    }
    private fun rawTopic(m:TdApi.Message,topics:List<Telegram.Topic>,forum:Boolean):Long{
        val actual=topicId(m)
        if(!forum)return 0L // Non-forum reply threads are not catalog topics.
        val match=topics.firstOrNull{it.id==actual}
        if(match!=null){
            val raw=CatalogWire.rawTopic(match.id,match.legacy)
            return if(raw==0L&&match.legacy)1L else raw
        }
        // Some client generations omit the General thread field. Only map it
        // when the real forum topic listing independently identifies General.
        if(actual==0L&&topics.any{CatalogWire.rawTopic(it.id,it.legacy)==1L})return 1
        return -1
    }
    private fun forum(a:Long,chat:Long):Boolean{
        checkSafe(a)
        val c=Telegram.call(TdApi.GetChat(chat)) as TdApi.Chat
        val group=c.type as? TdApi.ChatTypeSupergroup?:throw IllegalArgumentException("Catalogs require a channel or supergroup")
        val info=Telegram.call(TdApi.GetSupergroup(group.supergroupId))
        return runCatching{info.javaClass.getField("isForum").getBoolean(info)}
            .getOrElse{throw IOException("TDLib forum scope unavailable")}
    }
    private data class Result(val digest:String="",val matches:List<Library.CatalogMatch> = emptyList(),val fileId:Int=0)
    private fun process(a:Long,s:SourceKey,m:TdApi.Message,topics:List<Telegram.Topic>,forum:Boolean):Result{
        val content=m.content as? TdApi.MessageDocument?:return Result()
        val localTopics=topics.associate{it.id to it.name}
        val caption=content.caption.text
        if(!caption.startsWith("ReplayCatalogV1 "))return Result()
        val doc=content.document
        val h=runCatching{CatalogWire.header(caption,doc.fileName)}.getOrNull()
        if(h==null||!CatalogWire.serverMessage(m.id)||m.chatId!=s.chat||
            !s.includes(m.chatId,indexedTopic(m,localTopics))||CatalogWire.chatId(h.chat)!=m.chatId||
            rawTopic(m,topics,forum)!=h.topic||doc.document.size !in 1L..CatalogWire.MAX_COMPRESSED.toLong()){
            rejected++;return Result()
        }
        if(!accepted(a,m)){rejected++;status="Untrusted sender (configure trusted IDs)";return Result()}
        if(Library.catalogSeen(a,s,m.id,h.digest)){skipped++;return Result()}
        checkSafe(a)
        val f=try{
            Telegram.call(TdApi.DownloadFile(doc.document.id,2,0,0,true)){!safe(a)||!Library.hasSource(a,s)} as TdApi.File
        }catch(e:Exception){
            if(a==Telegram.accountId)runCatching{Telegram.send(TdApi.CancelDownloadFile(doc.document.id,false))}
            throw e
        }
        checkSafe(a)
        check(f.local.isDownloadingCompleted&&f.remote.uniqueId==doc.document.remote.uniqueId){"Incomplete catalog download"}
        val path=File(f.local.path)
        check(path.isFile&&path.length()==doc.document.size){"Catalog download size mismatch"}
        val parsed=try{CatalogDocument.read(path,h)}catch(_:Exception){rejected++;return Result(h.digest,fileId=f.id)}
        received++
        val matches=ArrayList<Library.CatalogMatch>()
        val validatedArt=hashMapOf<String,Boolean>()
        for(e in parsed.entries){
            checkSafe(a)
            if(e.message>=m.id){rejected++;continue}
            val t=Library.track("$a/${s.chat}/${e.message}")
            if(t==null||!s.includes(t)||t.unique.isBlank()||t.size!=e.bytes||t.name!=TextRepair.clean(e.file)){rejected++;continue}
            if(Library.catalogRevision(t)>=m.id){skipped++;continue}
            // GetMessage resolves a real live indexed audio message; no synthetic TDLib file ID.
            val live=try{Telegram.call(TdApi.GetMessage(s.chat,e.message)){!safe(a)} as TdApi.Message}catch(ex:TdException){
                if(ex.code==404||ex.code==400){rejected++;continue};throw ex
            }
            val audio=audioFile(live)
            val actualName=when(val c=live.content){is TdApi.MessageAudio->c.audio.fileName;is TdApi.MessageDocument->c.document.fileName;else->""}
            // TDLib does not expose MTProto document.id as a separate field. Never
            // decode its opaque remote ID; compare the live unique identity instead.
            if(live.chatId!=s.chat||live.id!=e.message||rawTopic(live,topics,forum)!=h.topic||
                indexedTopic(live,localTopics)!=t.topic||actualName!=e.file||audio==null||audio.size!=e.bytes||audio.remote.uniqueId!=t.unique){
                rejected++;continue
            }
            var artworkOk=true
            if(e.artwork.isNotEmpty()){
                val image=parsed.images.getValue(e.artwork)
                val valid=validatedArt.getOrPut(e.artwork){
                    val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                    android.graphics.BitmapFactory.decodeByteArray(image,0,image.size,bounds)
                    bounds.outMimeType=="image/jpeg"&&bounds.outWidth in 1..600&&bounds.outHeight in 1..600
                }
                artworkOk=valid&&runCatching{ArtCache.store(t,image);ArtCache.hasTrackArtwork(t)}.getOrDefault(false)
                if(!artworkOk)rejected++
            }
            e.tags["lyrics"]?.takeIf{it.isNotBlank()}?.let{Lyrics.acceptEmbedded(t,EmbeddedLyrics.Result("PRESENT",it),"catalog")}
            matches.add(Library.CatalogMatch(t,e,e.complete&&artworkOk))
        }
        checkSafe(a)
        return Result(h.digest,matches,f.id)
    }
    fun scan(a:Long,knownTopics:Map<Long,List<Telegram.Topic>>,report:(String)->Unit){
        if(!safe(a)){status="Waiting for idle playback / allowed network";return}
        status="Scanning selected sources"
        try{MetadataIndexer.waitForIdle()}catch(_:Exception){status="Waiting for metadata readers";return}
        stored=Library.catalogCount(a)
        for(source in Library.sources(a)){
            if(!safe(a))break
            if(source.chat>=-1000000000000L)continue
            val key=source.key
            try{
                val isForum=forum(a,source.chat)
                val available=if(isForum)knownTopics[source.chat]?.takeIf{it.isNotEmpty()}?:Telegram.topics(source.chat) else emptyList()
                if(isForum&&available.isEmpty()){status="Forum topics unavailable";continue}
                val scope=if(key.topic==WHOLE_CHAT)null else available.firstOrNull{it.id==key.topic}
                if(key.topic!=WHOLE_CHAT&&scope==null)continue
                val initial=Library.catalogScan(a,key)
                repeat(if(initial.cursor!=0L)2 else 1){
                    var scan=Library.catalogScan(a,key)
                    while(Library.hasSource(a,key)){
                        checkSafe(a)
                        val cursor=scan.cursor
                        var raw=Telegram.history(key.chat,scope,cursor)
                        var page=raw.filter{cursor==0L||it.id<cursor}.sortedByDescending{it.id}
                        if(page.isEmpty()){
                            repeat(2){if(page.isEmpty()){checkSafe(a);Thread.sleep(150);raw=Telegram.history(key.chat,scope,cursor);page=raw.filter{cursor==0L||it.id<cursor}.sortedByDescending{it.id}}}
                            if(page.isEmpty()&&cursor>0&&raw.isNotEmpty()){
                                raw=Telegram.history(key.chat,scope,cursor-1)
                                page=raw.filter{it.id<cursor}.sortedByDescending{it.id}
                                if(page.isEmpty()&&raw.isNotEmpty())throw IOException("Catalog history cursor stalled")
                            }
                        }
                        val high=maxOf(scan.high,page.maxOfOrNull{it.id}?:0)
                        if(page.isEmpty()){
                            Library.catalogCommit(a,key,Library.CatalogScan(maxOf(scan.checkpoint,high)));break
                        }
                        for(m in page){
                            if(m.id<=scan.checkpoint)break
                            checkSafe(a)
                            if(m.content !is TdApi.MessageDocument||!(m.content as TdApi.MessageDocument).caption.text.startsWith("ReplayCatalogV1 "))continue
                            val result=process(a,key,m,available,isForum)
                            checkSafe(a)
                            val next=Library.CatalogScan(scan.checkpoint,m.id,high)
                            imported+=Library.catalogCommit(a,key,next,if(result.digest.isEmpty())0L else m.id,result.digest,result.matches)
                            scan=next
                            if(result.fileId>0&&a==Telegram.accountId)runCatching{Telegram.send(TdApi.DeleteFile(result.fileId))}
                            if(result.matches.isNotEmpty())Indexer.changed()
                        }
                        val bottom=page.minOf{it.id}
                        val done=bottom<=scan.checkpoint
                        scan=if(done)Library.CatalogScan(maxOf(scan.checkpoint,high))else Library.CatalogScan(scan.checkpoint,bottom,high)
                        Library.catalogCommit(a,key,scan)
                        report("Catalogs: $imported track metadata records imported")
                        if(done)break
                    }
                }
            }catch(_:Exception){
                status=if(safe(a))"Deferred source; retry on next sync" else "Waiting for idle playback / allowed network"
                Diagnostics.event("Catalog: source deferred")
                continue
            }
        }
        if(a==Telegram.accountId)stored=Library.catalogCount(a)
        if(status=="Scanning selected sources")status="Idle"
        Diagnostics.event("Catalog: $received documents / $imported records / $rejected rejected")
    }
}
