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
    @Volatile private var downloadRequests=0
    @Volatile private var gzipBytes=0L
    @Volatile private var historyCalls=0
    @Volatile private var liveChecks=0
    @Volatile private var lastScanMs=0L
    @Volatile private var totalScanMs=0L
    private val reasons=java.util.concurrent.ConcurrentHashMap<String,Int>()
    private val verifyLock=Any()
    private fun reject(reason:String){
        rejected++
        val count=reasons.merge(reason,1){a,b->a+b}?:1
        // Keep individual diagnostic events bounded even for large catalogs.
        if(count<=2)Diagnostics.event("Catalog rejected: $reason")
    }
    fun requestVerify(a:Long){
        if(a!=0L&&a==Telegram.accountId)synchronized(verifyLock){
            prefs(a).edit().putBoolean("verifyPending",true).apply()
        }
    }
    private fun prepareVerify(a:Long):Unit=synchronized(verifyLock){
        val p=prefs(a)
        if(p.getInt("wireRevision",0)<1||p.getBoolean("verifyPending",false)){
            checkSafe(a)
            Library.catalogVerify(a)
            p.edit().putInt("wireRevision",1).remove("verifyPending").apply()
            received=0;imported=0;rejected=0;skipped=0;downloadRequests=0;gzipBytes=0
            historyCalls=0;liveChecks=0;lastScanMs=0;totalScanMs=0;reasons.clear()
        }
        Unit
    }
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
        if(!enabled(a))return "Catalog: disabled"
        val summary=reasons.entries.sortedBy{it.key}.joinToString(" / "){"${it.key}: ${it.value}"}
        return "Catalog: $status | documents $received | imported $imported | indexed $stored | rejected $rejected | skipped $skipped"+
            "\nCatalog transfers: $downloadRequests download requests | $gzipBytes gzip bytes read | $historyCalls history calls | $liveChecks live audio checks | scan $lastScanMs ms last / $totalScanMs ms total"+
            if(summary.isBlank())"" else "\nCatalog rejects: $summary"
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
        val h=try{CatalogWire.header(caption,doc.fileName)}catch(e:Exception){
            reject(when(e.message){
                "Wrong filename"->"document filename"
                "Invalid caption"->"document caption"
                else->"document header/count"
            });return Result()
        }
        val invalid=when{
            !CatalogWire.serverMessage(m.id)->"document message ID"
            m.chatId!=s.chat||CatalogWire.chatId(h.chat)!=m.chatId->"document chat"
            !s.includes(m.chatId,indexedTopic(m,localTopics))->"document selected scope"
            rawTopic(m,topics,forum)!=h.topic->"document topic"
            doc.document.size !in 1L..CatalogWire.MAX_COMPRESSED.toLong()->"document size"
            else->null
        }
        if(invalid!=null){reject(invalid);return Result()}
        if(!accepted(a,m)){reject("untrusted sender");return Result()}
        if(Library.catalogSeen(a,s,m.id,h.digest)){skipped++;return Result()}
        checkSafe(a)
        downloadRequests++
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
        gzipBytes+=path.length()
        val parsed=try{CatalogDocument.read(path,h)}catch(e:Exception){
            reject(when(e.message){
                "Catalog digest mismatch"->"document SHA-256"
                "Catalog too large"->"document decompressed size"
                "Invalid catalog JSON"->"document JSON syntax"
                "Invalid Replay catalog"->"document schema/fields/artwork"
                else->"document gzip/encoding"
            })
            // Invalid content must never enter the successful-document cache.
            return Result(fileId=f.id)
        }
        received++
        val matches=ArrayList<Library.CatalogMatch>()
        val validatedArt=hashMapOf<String,Boolean>()
        for(e in parsed.entries){
            checkSafe(a)
            if(e.message>=m.id){reject("entry message order");continue}
            val t=Library.track("$a/${s.chat}/${e.message}")
            if(t==null){reject("entry not indexed");continue}
            if(!s.includes(t)){reject("entry selected scope");continue}
            if(t.unique.isBlank()){reject("entry missing identity");continue}
            if(t.size!=e.bytes){reject("entry indexed size");continue}
            if(t.name!=TextRepair.clean(e.file)){reject("entry indexed filename");continue}
            if(Library.catalogRevision(t)>=m.id){skipped++;continue}
            // GetMessage resolves a real live indexed audio message; no synthetic TDLib file ID.
            liveChecks++
            val live=try{Telegram.call(TdApi.GetMessage(s.chat,e.message)){!safe(a)} as TdApi.Message}catch(ex:TdException){
                if(ex.code==404||ex.code==400){reject("entry live message unavailable");continue};throw ex
            }
            val audio=audioFile(live)
            val actualName=when(val c=live.content){is TdApi.MessageAudio->c.audio.fileName;is TdApi.MessageDocument->c.document.fileName;else->""}
            // TDLib does not expose MTProto document.id as a separate field. Never
            // decode its opaque remote ID; compare the live unique identity instead.
            val liveInvalid=when{
                live.chatId!=s.chat||live.id!=e.message->"entry live message identity"
                rawTopic(live,topics,forum)!=h.topic||indexedTopic(live,localTopics)!=t.topic->"entry live topic"
                actualName!=e.file->"entry live filename"
                audio==null->"entry live audio missing"
                audio.size!=e.bytes->"entry live size"
                audio.remote.uniqueId!=t.unique->"entry live file identity"
                else->null
            }
            if(liveInvalid!=null){reject(liveInvalid);continue}
            var artworkOk=true
            if(e.artwork.isNotEmpty()){
                val image=parsed.images.getValue(e.artwork)
                val valid=validatedArt.getOrPut(e.artwork){
                    val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                    android.graphics.BitmapFactory.decodeByteArray(image,0,image.size,bounds)
                    bounds.outMimeType=="image/jpeg"&&bounds.outWidth in 1..600&&bounds.outHeight in 1..600
                }
                artworkOk=valid&&runCatching{ArtCache.store(t,image);ArtCache.hasTrackArtwork(t)}.getOrDefault(false)
                if(!artworkOk)reject("entry artwork decode/cache")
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
        val started=android.os.SystemClock.elapsedRealtime()
        try{
            prepareVerify(a)
        }catch(_:Exception){
            status="Verification deferred"
            return
        }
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
                fun history(cursor:Long):Array<TdApi.Message>{
                    historyCalls++
                    return Telegram.history(key.chat,scope,cursor)
                }
                val initial=Library.catalogScan(a,key)
                repeat(if(initial.cursor!=0L)2 else 1){
                    var scan=Library.catalogScan(a,key)
                    while(Library.hasSource(a,key)){
                        checkSafe(a)
                        val cursor=scan.cursor
                        var raw=history(cursor)
                        var page=raw.filter{cursor==0L||it.id<cursor}.sortedByDescending{it.id}
                        if(page.isEmpty()){
                            repeat(2){if(page.isEmpty()){checkSafe(a);Thread.sleep(150);raw=history(cursor);page=raw.filter{cursor==0L||it.id<cursor}.sortedByDescending{it.id}}}
                            if(page.isEmpty()&&cursor>0&&raw.isNotEmpty()){
                                raw=history(cursor-1)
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
            }catch(e:Exception){
                status=if(safe(a))"Deferred source; retry on next sync" else "Waiting for idle playback / allowed network"
                Diagnostics.event("Catalog: source deferred (${e.javaClass.simpleName})")
                continue
            }
        }
        if(a==Telegram.accountId)stored=Library.catalogCount(a)
        if(status=="Scanning selected sources")status="Idle"
        lastScanMs=android.os.SystemClock.elapsedRealtime()-started
        totalScanMs+=lastScanMs
        Diagnostics.event("Catalog: $received documents / $imported records / $rejected rejected; scan $lastScanMs ms")
    }
}
