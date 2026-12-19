package replay.app

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.drinkless.tdlib.TdApi
import java.io.IOException
import java.util.concurrent.Executors

class ReplayApp : Application() {
    override fun onCreate() { super.onCreate(); Library.init(this); Lyrics.init(this); Diagnostics.init(this); PersonalStore.init(this); PersonalSync.init(this); LiveIndex.init() }
}
data class Source(val chat: Long, val name: String, val checkpoint: Long, val cursor: Long, val high: Long)
data class Track(val account: Long, val chat: Long, val message: Long, val topic: Long, val playlist: String,
                 val title: String, val artist: String, val album: String, val name: String, val duration: Int,
                 val mime: String, val size: Long, val fileId: Int, val unique: String, val lyrics: String = "", val genre:String = "") {
    val key get() = "$account/$chat/$message"
    val formatLabel get() = AudioFormatLabel.of(name,mime)
    fun item(includeArtwork:Boolean=true): MediaItem = MediaItem.Builder().setMediaId(key).setUri("replay://track/$key")
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album).setIsPlayable(true).setIsBrowsable(false).apply { if(includeArtwork)ArtCache.find(this@Track)?.let { setArtworkUri(Uri.fromFile(it)) } }.build()).build()
}
object Library {
    lateinit var app: Context; private set
    private lateinit var helper: SQLiteOpenHelper
    fun init(c: Context) {
        app = c.applicationContext
        helper = object : SQLiteOpenHelper(app,"library.db",null,2) {

            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE sources(account INTEGER, chat INTEGER, name TEXT, checkpoint INTEGER DEFAULT 0, cursor INTEGER DEFAULT 0, high INTEGER DEFAULT 0, PRIMARY KEY(account,chat))")
                db.execSQL("CREATE TABLE tracks(account INTEGER, chat INTEGER, message INTEGER, topic INTEGER, playlist TEXT, title TEXT, artist TEXT, album TEXT, name TEXT, duration INTEGER, mime TEXT, size INTEGER, fileId INTEGER, uniqueId TEXT, lyrics TEXT DEFAULT '', genre TEXT DEFAULT '', PRIMARY KEY(account,chat,message))")
                db.execSQL("CREATE INDEX tracks_playlist ON tracks(account,chat,topic,message)")
                db.execSQL("CREATE INDEX tracks_title ON tracks(account,title COLLATE NOCASE)")
                db.execSQL("CREATE TABLE cache(account INTEGER, fileId INTEGER, uniqueId TEXT, touched INTEGER, PRIMARY KEY(account,fileId))")
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { if(oldVersion<2)db.execSQL("ALTER TABLE tracks ADD COLUMN genre TEXT DEFAULT ''") }
        }
        helper.setWriteAheadLoggingEnabled(true)
    }
    private val db get() = helper.writableDatabase
    fun sources(account: Long): List<Source> = db.rawQuery("SELECT chat,name,checkpoint,cursor,high FROM sources WHERE account=? ORDER BY name",arrayOf(account.toString())).use { c -> buildList { while(c.moveToNext()) add(Source(c.getLong(0),c.getString(1),c.getLong(2),c.getLong(3),c.getLong(4))) } }
    fun select(account: Long, selected: Map<Long,String>) {
        val d=db; d.beginTransaction(); try {
            for(s in sources(account)) if(s.chat !in selected) { d.delete("tracks","account=? AND chat=?",arrayOf("$account","${s.chat}")); d.delete("sources","account=? AND chat=?",arrayOf("$account","${s.chat}")) }
            for((id,name) in selected) { d.execSQL("INSERT OR IGNORE INTO sources(account,chat,name) VALUES(?,?,?)",arrayOf(account,id,name)); d.execSQL("UPDATE sources SET name=? WHERE account=? AND chat=?",arrayOf(name,account,id)) }
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
    }
    fun resetCheckpoints(account:Long){db.execSQL("UPDATE sources SET checkpoint=0,cursor=0,high=0 WHERE account=?",arrayOf(account))}
    fun updateTopics(account:Long,chat:Long,topics:Map<Long,String>) { for((id,name) in topics) db.execSQL("UPDATE tracks SET playlist=? WHERE account=? AND chat=? AND topic=?",arrayOf(name,account,chat,id)) }
    fun isSelected(account: Long, chat: Long) = db.rawQuery("SELECT 1 FROM sources WHERE account=? AND chat=?",arrayOf("$account","$chat")).use { it.moveToFirst() }
    fun tracks(account: Long, query: String = "", playlist: Pair<Long,Long>? = null): List<Track> {
        val args=mutableListOf("$account"); var sql="SELECT * FROM tracks WHERE account=? AND EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat)"
        if(playlist!=null) { sql+=" AND chat=? AND topic=?"; args.add("${playlist.first}"); args.add("${playlist.second}") }
        for(word in query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }) {
            val pattern="%"+word.replace("\\","\\\\").replace("%","\\%").replace("_","\\_")+"%"
            sql+=" AND (title LIKE ? ESCAPE '\\' OR artist LIKE ? ESCAPE '\\' OR album LIKE ? ESCAPE '\\' OR name LIKE ? ESCAPE '\\')"; repeat(4){args.add(pattern)}
        }
        sql+=if(playlist==null) " ORDER BY title COLLATE NOCASE,chat,message" else " ORDER BY message"
        return db.rawQuery(sql,args.toTypedArray()).use { c -> buildList { while(c.moveToNext()) add(Track(c.getLong(0),c.getLong(1),c.getLong(2),c.getLong(3),c.getString(4),c.getString(5),c.getString(6),c.getString(7),c.getString(8),c.getInt(9),c.getString(10),c.getLong(11),c.getInt(12),c.getString(13),c.getString(14),c.getString(15))) } }
    }
    data class Playlist(val chat:Long,val topic:Long,val name:String,val count:Int)
    fun playlists(account:Long)=db.rawQuery("SELECT chat,topic,playlist,count(*) FROM tracks WHERE account=? AND EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat) GROUP BY chat,topic ORDER BY playlist COLLATE NOCASE",arrayOf("$account")).use{c->buildList{while(c.moveToNext())add(Playlist(c.getLong(0),c.getLong(1),c.getString(2),c.getInt(3)))}}
    fun browseCount(account:Long,playlist:Pair<Long,Long>?):Int {
        val sql="SELECT count(*) FROM tracks WHERE account=? AND EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat)"+if(playlist==null)"" else " AND chat=? AND topic=?"
        val args=if(playlist==null)arrayOf("$account") else arrayOf("$account","${playlist.first}","${playlist.second}")
        return db.rawQuery(sql,args).use{c->if(c.moveToFirst())c.getInt(0) else 0}
    }
    fun browse(account:Long,playlist:Pair<Long,Long>?,start:Int,size:Int):List<Track>{
        val args=mutableListOf("$account");var sql="SELECT * FROM tracks WHERE account=? AND EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat)"
        if(playlist!=null){sql+=" AND chat=? AND topic=? ORDER BY message";args.add("${playlist.first}");args.add("${playlist.second}")}else sql+=" ORDER BY title COLLATE NOCASE,chat,message"
        sql+=" LIMIT ? OFFSET ?";args.add("$size");args.add("$start")
        return db.rawQuery(sql,args.toTypedArray()).use{c->buildList{while(c.moveToNext())add(Track(c.getLong(0),c.getLong(1),c.getLong(2),c.getLong(3),c.getString(4),c.getString(5),c.getString(6),c.getString(7),c.getString(8),c.getInt(9),c.getString(10),c.getLong(11),c.getInt(12),c.getString(13),c.getString(14),c.getString(15)))}}
    }
    fun track(key: String): Track? {
        val p=key.split('/').map { it.toLongOrNull() ?: return null }; if(p.size!=3) return null
        if(p[0]!=Telegram.accountId || !isSelected(p[0],p[1])) return null
        return db.rawQuery("SELECT * FROM tracks WHERE account=? AND chat=? AND message=?",p.map{it.toString()}.toTypedArray()).use { c -> if(!c.moveToFirst()) null else Track(c.getLong(0),c.getLong(1),c.getLong(2),c.getLong(3),c.getString(4),c.getString(5),c.getString(6),c.getString(7),c.getString(8),c.getInt(9),c.getString(10),c.getLong(11),c.getInt(12),c.getString(13),c.getString(14),c.getString(15)) }
    }
    fun put(t: Track) {
        if(!isSelected(t.account,t.chat)) return
        db.execSQL("INSERT OR IGNORE INTO tracks(account,chat,message,topic,playlist,title,artist,album,name,duration,mime,size,fileId,uniqueId) SELECT ?,?,?,?,?,?,?,?,?,?,?,?,?,? WHERE EXISTS (SELECT 1 FROM sources WHERE account=? AND chat=?)",arrayOf(t.account,t.chat,t.message,t.topic,t.playlist,t.title,t.artist,t.album,t.name,t.duration,t.mime,t.size,t.fileId,t.unique,t.account,t.chat))
        db.execSQL("UPDATE tracks SET topic=?,playlist=?,title=CASE WHEN uniqueId<>? OR title='' THEN ? ELSE title END,artist=CASE WHEN uniqueId<>? OR artist='' THEN ? ELSE artist END,name=?,duration=CASE WHEN ? > 0 THEN ? ELSE duration END,mime=?,size=?,fileId=?,album=CASE WHEN uniqueId<>? THEN '' ELSE album END,lyrics=CASE WHEN uniqueId<>? THEN '' ELSE lyrics END,genre=CASE WHEN uniqueId<>? THEN '' ELSE genre END,uniqueId=? WHERE account=? AND chat=? AND message=?",arrayOf(t.topic,t.playlist,t.unique,t.title,t.unique,t.artist,t.name,t.duration,t.duration,t.mime,t.size,t.fileId,t.unique,t.unique,t.unique,t.unique,t.account,t.chat,t.message))
    }
    fun remove(account:Long,chat:Long,message:Long) { db.delete("tracks","account=? AND chat=? AND message=?",arrayOf("$account","$chat","$message")) }
    fun page(account:Long,s:Source,rows:List<Track>,cursor:Long,high:Long,finished:Boolean) {
        val d=db; d.beginTransaction(); try { if(isSelected(account,s.chat)) {
            rows.forEach(::put)
            if(finished) d.execSQL("UPDATE sources SET checkpoint=?,cursor=0,high=0 WHERE account=? AND chat=?",arrayOf(maxOf(s.checkpoint,high),account,s.chat))
            else d.execSQL("UPDATE sources SET cursor=?,high=? WHERE account=? AND chat=?",arrayOf(cursor,high,account,s.chat))
        };d.setTransactionSuccessful() } finally { d.endTransaction() }
    }
    fun updateTags(t:Track,title:String?,artist:String?,album:String?,duration:Int,lyrics:String?,genre:String?=null) {
        val v=ContentValues(); if(!title.isNullOrBlank())v.put("title",title); if(!artist.isNullOrBlank())v.put("artist",artist); if(!album.isNullOrBlank())v.put("album",album); if(duration>0)v.put("duration",duration); if(!lyrics.isNullOrBlank())v.put("lyrics",lyrics); if(!genre.isNullOrBlank())v.put("genre",genre)
        if(v.size()>0) db.update("tracks",v,"account=? AND chat=? AND message=? AND uniqueId=?",arrayOf("${t.account}","${t.chat}","${t.message}",t.unique))
    }
    data class Cached(val id:Int,val unique:String,val touched:Long)
    fun touch(account:Long,file:TdApi.File) { db.execSQL("INSERT OR REPLACE INTO cache VALUES(?,?,?,?)",arrayOf(account,file.id,file.remote.uniqueId,System.currentTimeMillis())) }
    fun cached(account:Long) = db.rawQuery("SELECT fileId,uniqueId,touched FROM cache WHERE account=? ORDER BY touched",arrayOf("$account")).use { c -> buildList { while(c.moveToNext())add(Cached(c.getInt(0),c.getString(1),c.getLong(2))) } }
    fun uncache(account:Long,id:Int){db.delete("cache","account=? AND fileId=?",arrayOf("$account","$id"))}
    fun prefs() = app.getSharedPreferences("playback",Context.MODE_PRIVATE)
}
private fun field(o:Any?,name:String):Any? = runCatching { o?.javaClass?.getField(name)?.get(o) }.getOrNull()
private fun topicId(m:TdApi.Message):Long {
    val topic=field(m,"topicId")
    if(topic!=null) return (field(topic,"forumTopicId") as? Number)?.toLong() ?: (field(topic,"messageThreadId") as? Number)?.toLong() ?: 0
    return (field(m,"forumTopicId") as? Number)?.toLong() ?: (field(m,"messageThreadId") as? Number)?.toLong() ?: 0
}
private val extensions=setOf("mp3","flac","m4a","aac","ogg","opus","wav","aiff","aif","alac","mp4","amr","mka","ac3","eac3","ape","wv","wma","dsf","dff")
fun audioFile(m:TdApi.Message):TdApi.File? = when(val c=m.content) {
    is TdApi.MessageAudio -> c.audio.audio
    is TdApi.MessageDocument -> c.document.takeIf { it.mimeType.startsWith("audio/") || it.fileName.substringAfterLast('.',"").lowercase() in extensions && it.fileName.substringAfterLast('.').lowercase()!="mp4" }?.document
    else -> null
}
fun trackFrom(account:Long,m:TdApi.Message,source:Source,topics:Map<Long,String>):Track? {
    val f=audioFile(m) ?: return null; val a=(m.content as? TdApi.MessageAudio)?.audio; val d=(m.content as? TdApi.MessageDocument)?.document
    val name=a?.fileName ?: d?.fileName ?: "Audio ${m.id}"
    val topic=topicId(m); val playlist=if(topic==0L)source.name else topics[topic] ?: "${source.name} / Topic $topic"
    return Track(account,m.chatId,m.id,topic,playlist,a?.title?.takeIf{it.isNotBlank()} ?: name.substringBeforeLast('.'),a?.performer.orEmpty(),"",name,a?.duration?:0,a?.mimeType?:d?.mimeType.orEmpty(),f.size,f.id,f.remote.uniqueId)
}
object Indexer {
    val worker=Executors.newSingleThreadExecutor()
    @Volatile var busy=false; private set
    @Volatile var lastStatus="idle"; private set
    private val changes=java.util.concurrent.CopyOnWriteArrayList<()->Unit>()
    fun observe(listener:()->Unit){changes.add(listener)}
    fun remove(listener:()->Unit){changes.remove(listener)}
    fun changed(){changes.forEach{runCatching{it()}}}
    val names=java.util.concurrent.ConcurrentHashMap<Pair<Long,Long>,Map<Long,String>>()
    @Synchronized fun sync(verify:Boolean,progress:(String)->Unit,done:(Boolean)->Unit):Boolean {
        if(busy||!Telegram.isConnected()||Telegram.accountId==0L)return false
        busy=true;val account=Telegram.accountId
        worker.execute {
            var success=false;val started=android.os.SystemClock.elapsedRealtime();var pages=0;var total=0
            fun checkSession(){if(account!=Telegram.accountId||!Telegram.isReady()||!Telegram.isConnected())throw IOException("Waiting for Telegram connection")}
            fun report(message:String){lastStatus=message;progress(message)}
            try {
                checkSession()
                if(verify)Library.resetCheckpoints(account)
                report(if(verify)"Verifying library…" else "Synchronizing library…")
                for(initial in Library.sources(account)) {
                    checkSession()
                    if(!Library.isSelected(account,initial.chat))continue
                    val topics=runCatching { Telegram.topics(initial.chat).associate { it.id to it.name } }.getOrDefault(names[account to initial.chat].orEmpty())
                    names[account to initial.chat]=topics;Library.updateTopics(account,initial.chat,topics)
                    // Finish any interrupted backfill, then scan from the head for messages added meanwhile.
                    val passes=if(initial.cursor!=0L)2 else 1
                    repeat(passes){
                        val s=Library.sources(account).firstOrNull{it.chat==initial.chat}?:return@repeat
                        var cursor=s.cursor;var high=s.high;var count=0
                        while(Library.isSelected(account,s.chat)){
                            checkSession()
                            var raw=Telegram.history(s.chat,null,cursor);pages++
                            var page=raw.filter{cursor==0L||it.id<cursor}
                            // TDLib may return a short page or a temporarily repeated anchor.
                            if(page.isEmpty()){
                                repeat(2){if(page.isEmpty()){Thread.sleep(250);checkSession();raw=Telegram.history(s.chat,null,cursor);pages++;page=raw.filter{cursor==0L||it.id<cursor}}}
                                checkSession()
                                if(page.isEmpty()){
                                    // A repeated anchor is not proof of end of history. Ask just before it.
                                    if(cursor>0L&&raw.isNotEmpty()){
                                        raw=Telegram.history(s.chat,null,cursor-1);pages++;page=raw.filter{it.id<cursor}
                                        if(page.isEmpty()&&raw.isNotEmpty())throw IOException("History cursor stalled; retrying")
                                    }
                                    if(page.isEmpty()){Library.page(account,s,emptyList(),0,high,true);break}
                                }
                            }
                            checkSession()
                            high=maxOf(high,page.maxOf{it.id});val rows=page.filter{it.id>s.checkpoint}.mapNotNull{trackFrom(account,it,s,topics)}
                            count+=rows.size;total+=rows.size;val next=page.minOf{it.id};val finished=next<=s.checkpoint
                            Library.page(account,s,rows,next,high,finished);if(rows.isNotEmpty())changed()
                            report("${s.name}: $count audio files scanned")
                            if(finished)break;cursor=next
                        }
                    }
                }
                checkSession();success=true;report("Library synchronized")
            }catch(e:Exception){report("Index paused: ${e.message}")}
            finally{Diagnostics.indexFinished(success,pages,total,android.os.SystemClock.elapsedRealtime()-started);busy=false;changed();done(success)}
        };return true
    }
}

object LiveIndex {
    fun init() {}
    fun accept(update:TdApi.Object) {
        // TDLib callbacks must return immediately; serial executor keeps writes ordered with index pages.
        when(update) {
            is TdApi.UpdateNewMessage -> { val a=Telegram.accountId; if(a==0L)return; Indexer.worker.execute { if(a==Telegram.accountId) runCatching { val m=update.message; val s=Library.sources(a).firstOrNull{it.chat==m.chatId}?:return@runCatching; val topics=Indexer.names[a to s.chat].orEmpty(); trackFrom(a,m,s,topics)?.let{Library.put(it);Indexer.changed()} } } }
            is TdApi.UpdateMessageContent -> { val a=Telegram.accountId; if(a==0L)return; Indexer.worker.execute { if(a==Telegram.accountId) runCatching { val s=Library.sources(a).firstOrNull{it.chat==update.chatId}?:return@runCatching; val m=Telegram.call(TdApi.GetMessage(update.chatId,update.messageId)) as TdApi.Message; val t=trackFrom(a,m,s,Indexer.names[a to s.chat].orEmpty()); if(t!=null)Library.put(t) else Library.remove(a,s.chat,update.messageId);Indexer.changed() } } }
            is TdApi.UpdateDeleteMessages -> { if(!update.isPermanent)return; val a=Telegram.accountId; if(a==0L)return; Indexer.worker.execute { if(a==Telegram.accountId&&Library.isSelected(a,update.chatId)){update.messageIds.forEach { Library.remove(a,update.chatId,it) };Indexer.changed()} } }
        }
    }
}

object ArtCache {
    private fun path(t:Track):java.io.File {
        val dir=java.io.File(Library.app.cacheDir,"art-${t.account}").apply{mkdirs()}
        val key=java.security.MessageDigest.getInstance("SHA-256").digest((t.unique.ifBlank{t.key}).toByteArray()).joinToString(""){"%02x".format(it)}
        return java.io.File(dir,"$key.jpg")
    }
    fun find(t:Track)=path(t).takeIf{it.isFile}
    @Synchronized fun store(t:Track,data:ByteArray){
        val dest=path(t);if(dest.exists())return
        val opt=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
        android.graphics.BitmapFactory.decodeByteArray(data,0,data.size,opt)
        if(opt.outWidth<=0||opt.outHeight<=0)return
        var sample=1;while(maxOf(opt.outWidth,opt.outHeight)/sample>512)sample*=2
        opt.inJustDecodeBounds=false;opt.inSampleSize=sample
        val bmp=android.graphics.BitmapFactory.decodeByteArray(data,0,data.size,opt)?:return
        val tmp=java.io.File(dest.parentFile,dest.name+".tmp")
        try{tmp.outputStream().use{bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG,85,it)};tmp.renameTo(dest)}finally{bmp.recycle();tmp.delete()}
        val files=dest.parentFile?.listFiles()?.filter{it.extension=="jpg"}?.sortedBy{it.lastModified()}.orEmpty();var total=files.sumOf{it.length()}
        for(f in files){if(total<=128*1048576L)break;val length=f.length();if(f.delete())total-=length}
    }
}
