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
    override fun onCreate() { super.onCreate(); Library.init(this); Lyrics.init(this); Diagnostics.init(this); PersonalStore.init(this); PersonalSync.init(this); LiveIndex.init(); MetadataIndexer.init(); WatchPhone.init(this); WidgetHub.init(this) }
    override fun onConfigurationChanged(newConfig:android.content.res.Configuration){super.onConfigurationChanged(newConfig);WidgetHub.refresh(WidgetProviders.installed(this).keys)}
}
// -1 denotes the whole chat; zero remains available for legacy General topics.
const val WHOLE_CHAT = -1L
data class SourceKey(val chat:Long,val topic:Long=WHOLE_CHAT) {
    val id get() = "$chat/$topic"
    fun includes(chat:Long,topic:Long)=this.chat==chat&&(this.topic==WHOLE_CHAT||this.topic==topic)
    fun includes(t:Track)=includes(t.chat,t.topic)
}
data class Source(val chat: Long, val name: String, val checkpoint: Long, val cursor: Long, val high: Long,val topic:Long=WHOLE_CHAT) {
    val key get()=SourceKey(chat,topic)
}
fun normalizeSources(selected:Map<SourceKey,String>):Map<SourceKey,String> =
    selected.filterKeys{it.topic==WHOLE_CHAT||SourceKey(it.chat) !in selected}
data class Track(val account: Long, val chat: Long, val message: Long, val topic: Long, val playlist: String,
                 val title: String, val artist: String, val album: String, val name: String, val duration: Int,
                 val mime: String, val size: Long, val fileId: Int, val unique: String, val lyrics: String = "", val genre:String = "", val recordingId:String="",val recordingDuration:Long=0,val catalogBitrate:Long=0,val albumArtist:String="") {
    val key get() = "$account/$chat/$message"
    val albumCredit get() = AlbumIdentity.artist(artist,albumArtist)
    val albumKey get() = AlbumIdentity.key(album,artist,albumArtist)
    val albumTitleKey get() = AlbumIdentity.titleKey(account,chat,topic,album)
    val formatLabel get() = AudioFormatLabel.of(name,mime)
    fun item(includeArtwork:Boolean=true): MediaItem = MediaItem.Builder().setMediaId(key).setUri("replay://track/$key")
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album).setAlbumArtist(albumArtist.takeIf{it.isNotBlank()}).setIsPlayable(true).setIsBrowsable(false).apply { if(includeArtwork)ArtCache.find(this@Track)?.let { setArtworkUri(Uri.fromFile(it)) } }.build()).build()
}
object Library {
    lateinit var app: Context; private set
    private lateinit var helper: SQLiteOpenHelper
    fun init(c: Context) {
        app = c.applicationContext
        helper = object : SQLiteOpenHelper(app,"library.db",null,8) {

            override fun onCreate(db: SQLiteDatabase) {
                createSources(db)
                db.execSQL("CREATE TABLE tracks(account INTEGER, chat INTEGER, message INTEGER, topic INTEGER, playlist TEXT, title TEXT, artist TEXT, album TEXT, name TEXT, duration INTEGER, mime TEXT, size INTEGER, fileId INTEGER, uniqueId TEXT, lyrics TEXT DEFAULT '', genre TEXT DEFAULT '', recordingId TEXT DEFAULT '', recordingDuration INTEGER DEFAULT 0, catalogBitrate INTEGER DEFAULT 0, albumArtist TEXT NOT NULL DEFAULT '', PRIMARY KEY(account,chat,message))")
                db.execSQL("CREATE INDEX tracks_playlist ON tracks(account,chat,topic,message)")
                db.execSQL("CREATE INDEX tracks_title ON tracks(account,title COLLATE NOCASE)")
                db.execSQL("CREATE TABLE cache(account INTEGER, fileId INTEGER, uniqueId TEXT, touched INTEGER, PRIMARY KEY(account,fileId))")
                createMetadata(db)
                createSourceTags(db)
                createGain(db)
                createCatalog(db)
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
                if(oldVersion<6){
                    db.execSQL("ALTER TABLE sources RENAME TO sources_v5")
                    createSources(db)
                    db.execSQL("INSERT INTO sources(account,chat,topic,name,checkpoint,cursor,high) SELECT account,chat,-1,name,checkpoint,cursor,high FROM sources_v5")
                    db.execSQL("DROP TABLE sources_v5")
                }
                if(oldVersion<4)createSourceTags(db)
                if(oldVersion<2)db.execSQL("ALTER TABLE tracks ADD COLUMN genre TEXT DEFAULT ''")
                if(oldVersion<3){
                    createMetadata(db)
                    // Repair existing rows as well as future Telegram/embedded imports.
                    val columns=arrayOf("title","artist","album","name","genre","playlist")
                    db.rawQuery("SELECT rowid,title,artist,album,name,genre,playlist FROM tracks",null).use{c->
                        while(c.moveToNext()){
                            val values=ContentValues()
                            for(i in columns.indices){val old=c.getString(i+1)?:continue;val fixed=TextRepair.clean(old);if(fixed!=old)values.put(columns[i],fixed)}
                            if(values.size()>0)db.update("tracks",values,"rowid=?",arrayOf(c.getLong(0).toString()))
                        }
                    }
                }
                if(oldVersion<5){
                    createGain(db)
                    // Revisit metadata locally where still cached. Audio, existing tags and artwork are retained.
                    db.execSQL("DELETE FROM metadata_status WHERE EXISTS (SELECT 1 FROM tracks t WHERE t.account=metadata_status.account AND t.chat=metadata_status.chat AND t.message=metadata_status.message AND (lower(t.name) LIKE '%.flac' OR lower(t.name) LIKE '%.mp3' OR lower(t.name) LIKE '%.ogg' OR lower(t.name) LIKE '%.oga' OR lower(t.name) LIKE '%.opus'))")
                }
                if(oldVersion<7){
                    db.execSQL("ALTER TABLE tracks ADD COLUMN recordingId TEXT DEFAULT ''")
                    db.execSQL("ALTER TABLE tracks ADD COLUMN recordingDuration INTEGER DEFAULT 0")
                    db.execSQL("ALTER TABLE tracks ADD COLUMN catalogBitrate INTEGER DEFAULT 0")
                    createCatalog(db)
                }
                if(oldVersion<8){
                    db.execSQL("ALTER TABLE tracks ADD COLUMN albumArtist TEXT NOT NULL DEFAULT ''")
                    // V1 already retained album_artist in verified catalog JSON.
                    // Restore locally without reopening any catalog or downloading audio.
                    db.rawQuery("SELECT t.rowid,c.tags FROM tracks t JOIN catalog_entries c ON c.account=t.account AND c.chat=t.chat AND c.message=t.message AND c.uniqueId=t.uniqueId",null).use{c->
                        while(c.moveToNext()){
                            val value=runCatching{org.json.JSONObject(c.getString(1)).optString("album_artist")}.getOrDefault("")
                            if(value.isNotBlank())db.update("tracks",ContentValues().apply{put("albumArtist",TextRepair.clean(value))},"rowid=?",arrayOf(c.getLong(0).toString()))
                        }
                    }
                    // Revisit only existing native album-title collisions inside a source,
                    // under the usual idle/network/range limits. Leave catalog rows, other
                    // completed albums, file caches and personal records untouched.
                    db.execSQL("DELETE FROM metadata_status WHERE state='READY' AND EXISTS (SELECT 1 FROM tracks t JOIN (SELECT account,chat,topic,lower(trim(album)) AS albumName FROM tracks WHERE trim(album)<>'' GROUP BY account,chat,topic,lower(trim(album)) HAVING count(DISTINCT lower(trim(artist)))>1) g ON g.account=t.account AND g.chat=t.chat AND g.topic=t.topic AND g.albumName=lower(trim(t.album)) WHERE t.account=metadata_status.account AND t.chat=metadata_status.chat AND t.message=metadata_status.message AND t.uniqueId=metadata_status.uniqueId AND t.albumArtist='' AND NOT EXISTS (SELECT 1 FROM catalog_entries c WHERE c.account=t.account AND c.chat=t.chat AND c.message=t.message AND c.uniqueId=t.uniqueId))")
                }
            }
        }
        helper.setWriteAheadLoggingEnabled(true)
    }
    private fun createSources(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE sources(account INTEGER, chat INTEGER, topic INTEGER NOT NULL DEFAULT -1, name TEXT, checkpoint INTEGER DEFAULT 0, cursor INTEGER DEFAULT 0, high INTEGER DEFAULT 0, PRIMARY KEY(account,chat,topic))")
    }
    private fun createSourceTags(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE source_tags(account INTEGER,chat INTEGER,message INTEGER,uniqueId TEXT,title TEXT,artist TEXT,duration INTEGER,PRIMARY KEY(account,chat,message))")
    }
    private fun createGain(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE audio_gain(account INTEGER,chat INTEGER,message INTEGER,uniqueId TEXT,trackGain REAL,albumGain REAL,trackPeak REAL,albumPeak REAL,PRIMARY KEY(account,chat,message))")
    }
    fun putGain(t:Track,g:AudioDsp.Gain){
        if(!g.present())return
        // Guard current physical identity; never apply another quality variant's peak.
        db.execSQL("INSERT OR REPLACE INTO audio_gain SELECT account,chat,message,uniqueId,?,?,?,? FROM tracks WHERE account=? AND chat=? AND message=? AND uniqueId=?",arrayOf(g.track,g.album,g.trackPeak,g.albumPeak,t.account,t.chat,t.message,t.unique))
    }
    fun gain(t:Track):AudioDsp.Gain?=db.rawQuery("SELECT trackGain,albumGain,trackPeak,albumPeak FROM audio_gain WHERE account=? AND chat=? AND message=? AND uniqueId=?",arrayOf("${t.account}","${t.chat}","${t.message}",t.unique)).use{c->
        if(!c.moveToFirst())null else {
            fun number(i:Int)=if(c.isNull(i))null else c.getDouble(i)
            AudioDsp.Gain(number(0),number(1),number(2),number(3))
        }
    }
    fun clearMetadata(account:Long):Int{
        check(account!=0L&&account==Telegram.accountId)
        val d=db
        d.beginTransaction()
        try{
            // Previous versions did not retain the raw Telegram tags. For those rows,
            // use the filename until re-indexing rather than retaining enriched fields.
            val raw=HashMap<String,Triple<String,String,Int>>()
            d.rawQuery("SELECT chat,message,uniqueId,title,artist,duration FROM source_tags WHERE account=?",arrayOf("$account")).use{c->
                while(c.moveToNext())raw["${c.getLong(0)}/${c.getLong(1)}/${c.getString(2)}"]=Triple(c.getString(3),c.getString(4),c.getInt(5))
            }
            var count=0
            d.rawQuery("SELECT chat,message,uniqueId,name FROM tracks WHERE account=?",arrayOf("$account")).use{c->
                while(c.moveToNext()){
                    val chat=c.getLong(0);val message=c.getLong(1);val unique=c.getString(2)
                    val tags=raw["$chat/$message/$unique"]
                    val v=ContentValues().apply{
                        put("title",tags?.first?.ifBlank{c.getString(3).substringBeforeLast('.')}?:c.getString(3).substringBeforeLast('.'))
                        put("artist",tags?.second.orEmpty());put("duration",tags?.third?:0)
                        put("album","");put("albumArtist","");put("genre","");put("recordingId","");put("recordingDuration",0L);put("catalogBitrate",0L)
                    }
                    count+=d.update("tracks",v,"account=? AND chat=? AND message=? AND uniqueId=?",arrayOf("$account","$chat","$message",unique))
                }
            }
            d.delete("audio_gain","account=?",arrayOf("$account"))
            d.delete("metadata_status","account=?",arrayOf("$account"))
            for(table in listOf("catalog_entries","catalog_scan","catalog_documents"))d.delete(table,"account=?",arrayOf("$account"))
            d.setTransactionSuccessful()
            return count
        }finally{d.endTransaction()}
    }
    private fun createMetadata(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE metadata_status(account INTEGER,chat INTEGER,message INTEGER,uniqueId TEXT,state TEXT,retry INTEGER,PRIMARY KEY(account,chat,message))")
    }
    private val db get() = helper.writableDatabase
    private fun readTrack(c:android.database.Cursor)=Track(c.getLong(0),c.getLong(1),c.getLong(2),c.getLong(3),c.getString(4),c.getString(5),c.getString(6),c.getString(7),c.getString(8),c.getInt(9),c.getString(10),c.getLong(11),c.getInt(12),c.getString(13),c.getString(14),c.getString(15),c.getString(16),c.getLong(17),c.getLong(18),c.getString(19))
    data class MetadataCandidate(val track:Track,val finishing:Boolean)
    fun metadataCandidates(account:Long,excluded:Set<String>,limit:Int):List<MetadataCandidate>{
        val args=mutableListOf("$account","${System.currentTimeMillis()}")
        val exclusion=if(excluded.isEmpty())"" else " AND t.uniqueId NOT IN ("+excluded.joinToString(","){"?"}+")"
        args.addAll(excluded);args.add("$limit")
        val sql="SELECT t.*,COALESCE(m.state,'PENDING') FROM tracks t LEFT JOIN metadata_status m ON m.account=t.account AND m.chat=t.chat AND m.message=t.message AND m.uniqueId=t.uniqueId WHERE t.account=? AND t.uniqueId<>'' AND EXISTS (SELECT 1 FROM sources s WHERE s.account=t.account AND s.chat=t.chat AND (s.topic=-1 OR s.topic=t.topic)) AND (m.state IS NULL OR (m.state IN ('PARTIAL','RETRY') AND m.retry<=?))"+exclusion+" ORDER BY CASE WHEN m.state='PARTIAL' THEN 1 ELSE 0 END,COALESCE(m.retry,0),t.chat,t.message LIMIT ?"
        return db.rawQuery(sql,args.toTypedArray()).use{c->buildList{while(c.moveToNext())add(MetadataCandidate(readTrack(c),c.getString(20)=="PARTIAL"))}}
    }
    fun metadataMark(t:Track,state:String,retry:Long=0){
        db.execSQL("INSERT OR REPLACE INTO metadata_status SELECT account,chat,message,uniqueId,?,? FROM tracks WHERE account=? AND chat=? AND message=? AND uniqueId=? AND (?='READY' OR NOT EXISTS (SELECT 1 FROM metadata_status m WHERE m.account=tracks.account AND m.chat=tracks.chat AND m.message=tracks.message AND m.uniqueId=tracks.uniqueId AND m.state='READY'))",arrayOf(state,retry,t.account,t.chat,t.message,t.unique,state))
    }
    fun metadataCounts(account:Long):String = db.rawQuery("SELECT COALESCE(m.state,'PENDING'),count(*) FROM tracks t LEFT JOIN metadata_status m ON m.account=t.account AND m.chat=t.chat AND m.message=t.message AND m.uniqueId=t.uniqueId WHERE t.account=? AND EXISTS (SELECT 1 FROM sources s WHERE s.account=t.account AND s.chat=t.chat AND (s.topic=-1 OR s.topic=t.topic)) GROUP BY COALESCE(m.state,'PENDING')",arrayOf("$account")).use{c->buildList{while(c.moveToNext())add(c.getString(0).lowercase()+" "+c.getInt(1))}.joinToString(" / ").ifBlank{"empty"}}
    fun retryMetadata(account:Long){
        db.delete("metadata_status","account=? AND state IN ('RETRY','DEFERRED')",arrayOf("$account"))
        db.execSQL("UPDATE metadata_status SET retry=0 WHERE account=? AND state='PARTIAL'",arrayOf(account))
    }
    fun trackByUnique(account:Long,unique:String):Track?=db.rawQuery("SELECT * FROM tracks WHERE account=? AND uniqueId=? AND EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat AND (s.topic=-1 OR s.topic=tracks.topic)) LIMIT 1",arrayOf("$account",unique)).use{if(it.moveToFirst())readTrack(it)else null}

    fun sources(account: Long): List<Source> = db.rawQuery("SELECT chat,name,checkpoint,cursor,high,topic FROM sources WHERE account=? ORDER BY name",arrayOf(account.toString())).use { c -> buildList { while(c.moveToNext()) add(Source(c.getLong(0),c.getString(1),c.getLong(2),c.getLong(3),c.getLong(4),c.getLong(5))) } }
    fun select(account: Long, requested: Map<SourceKey,String>) {
        val selected=normalizeSources(requested)
        val d=db; d.beginTransaction(); try {
            for(s in sources(account)) if(s.key !in selected) d.delete("sources","account=? AND chat=? AND topic=?",arrayOf("$account","${s.chat}","${s.topic}"))
            for((key,name) in selected) {
                d.execSQL("INSERT OR IGNORE INTO sources(account,chat,topic,name) VALUES(?,?,?,?)",arrayOf(account,key.chat,key.topic,TextRepair.clean(name)))
                d.execSQL("UPDATE sources SET name=? WHERE account=? AND chat=? AND topic=?",arrayOf(TextRepair.clean(name),account,key.chat,key.topic))
            }
            // Keep overlapping tracks and their enriched tags when narrowing a group to topics.
            d.execSQL("DELETE FROM tracks WHERE account=? AND NOT EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat AND (s.topic=-1 OR s.topic=tracks.topic))",arrayOf(account))
            for(table in listOf("audio_gain","source_tags","metadata_status","catalog_entries"))
                d.execSQL("DELETE FROM $table WHERE account=? AND NOT EXISTS (SELECT 1 FROM tracks t WHERE t.account=$table.account AND t.chat=$table.chat AND t.message=$table.message)",arrayOf(account))
            for(table in listOf("catalog_scan","catalog_documents"))
                d.execSQL("DELETE FROM $table WHERE account=? AND NOT EXISTS (SELECT 1 FROM sources s WHERE s.account=$table.account AND s.chat=$table.chat AND s.topic=$table.scope)",arrayOf(account))
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
    }
    fun resetCheckpoints(account:Long){db.execSQL("UPDATE sources SET checkpoint=0,cursor=0,high=0 WHERE account=?",arrayOf(account))}
    fun updateTopics(account:Long,chat:Long,topics:Map<Long,String>) {
        // Preserve previously indexed General rows when the current forum API
        // explicitly identifies General as 1 or its legacy shifted identity.
        val general=if(0L in topics)null else topics.keys.firstOrNull{it==1L||it==(1L shl 20)}
        if(general!=null&&isSelected(account,chat,general))db.execSQL("UPDATE tracks SET topic=? WHERE account=? AND chat=? AND topic=0",arrayOf(general,account,chat))
        for((id,name) in topics)db.execSQL("UPDATE tracks SET playlist=? WHERE account=? AND chat=? AND topic=?",arrayOf(TextRepair.clean(name),account,chat,id))
    }
    fun isSelected(account: Long, chat: Long) = db.rawQuery("SELECT 1 FROM sources WHERE account=? AND chat=?",arrayOf("$account","$chat")).use { it.moveToFirst() }
    fun isSelected(account:Long,chat:Long,topic:Long)=db.rawQuery("SELECT 1 FROM sources WHERE account=? AND chat=? AND (topic=-1 OR topic=?)",arrayOf("$account","$chat","$topic")).use{it.moveToFirst()}
    fun hasSource(account:Long,key:SourceKey)=db.rawQuery("SELECT 1 FROM sources WHERE account=? AND chat=? AND topic=?",arrayOf("$account","${key.chat}","${key.topic}")).use{it.moveToFirst()}
    fun tracks(account: Long, query: String = "", playlist: Pair<Long,Long>? = null): List<Track> {
        val args=mutableListOf("$account"); var sql="SELECT * FROM tracks WHERE account=? AND EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat AND (s.topic=-1 OR s.topic=tracks.topic))"
        if(playlist!=null) { sql+=" AND chat=? AND topic=?"; args.add("${playlist.first}"); args.add("${playlist.second}") }
        for(word in query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }) {
            val pattern="%"+word.replace("\\","\\\\").replace("%","\\%").replace("_","\\_")+"%"
            sql+=" AND (title LIKE ? ESCAPE '\\' OR artist LIKE ? ESCAPE '\\' OR album LIKE ? ESCAPE '\\' OR name LIKE ? ESCAPE '\\' OR albumArtist LIKE ? ESCAPE '\\')"; repeat(5){args.add(pattern)}
        }
        sql+=if(playlist==null) " ORDER BY title COLLATE NOCASE,chat,message" else " ORDER BY message"
        return db.rawQuery(sql,args.toTypedArray()).use { c -> buildList { while(c.moveToNext()) add(readTrack(c)) } }
    }
    data class Playlist(val chat:Long,val topic:Long,val name:String,val count:Int)
    fun playlists(account:Long)=db.rawQuery("SELECT chat,topic,playlist,count(*) FROM tracks WHERE account=? AND EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat AND (s.topic=-1 OR s.topic=tracks.topic)) GROUP BY chat,topic ORDER BY playlist COLLATE NOCASE",arrayOf("$account")).use{c->buildList{while(c.moveToNext())add(Playlist(c.getLong(0),c.getLong(1),c.getString(2),c.getInt(3)))}}
    fun browseCount(account:Long,playlist:Pair<Long,Long>?):Int {
        val sql="SELECT count(*) FROM tracks WHERE account=? AND EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat AND (s.topic=-1 OR s.topic=tracks.topic))"+if(playlist==null)"" else " AND chat=? AND topic=?"
        val args=if(playlist==null)arrayOf("$account") else arrayOf("$account","${playlist.first}","${playlist.second}")
        return db.rawQuery(sql,args).use{c->if(c.moveToFirst())c.getInt(0) else 0}
    }
    fun browse(account:Long,playlist:Pair<Long,Long>?,start:Int,size:Int):List<Track>{
        val args=mutableListOf("$account");var sql="SELECT * FROM tracks WHERE account=? AND EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat AND (s.topic=-1 OR s.topic=tracks.topic))"
        if(playlist!=null){sql+=" AND chat=? AND topic=? ORDER BY message";args.add("${playlist.first}");args.add("${playlist.second}")}else sql+=" ORDER BY title COLLATE NOCASE,chat,message"
        sql+=" LIMIT ? OFFSET ?";args.add("$size");args.add("$start")
        return db.rawQuery(sql,args.toTypedArray()).use{c->buildList{while(c.moveToNext())add(readTrack(c))}}
    }
    fun track(key: String): Track? {
        val p=key.split('/').map { it.toLongOrNull() ?: return null }; if(p.size!=3) return null
        if(p[0]!=Telegram.accountId || !isSelected(p[0],p[1])) return null
        return db.rawQuery("SELECT * FROM tracks WHERE account=? AND chat=? AND message=? AND EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat AND (s.topic=-1 OR s.topic=tracks.topic))",p.map{it.toString()}.toTypedArray()).use { c -> if(!c.moveToFirst()) null else readTrack(c) }
    }
    fun put(original: Track) {
        val t=original.copy(title=TextRepair.clean(original.title),artist=TextRepair.clean(original.artist),album=TextRepair.clean(original.album),name=TextRepair.clean(original.name),genre=TextRepair.clean(original.genre),playlist=TextRepair.clean(original.playlist))
        val d=db;d.beginTransaction();try{
            if(!isSelected(t.account,t.chat,t.topic)){d.setTransactionSuccessful();return}
            val old=track(t.key)
            if(old!=null&&(old.unique!=t.unique||old.size!=t.size||old.name!=t.name||old.topic!=t.topic)){
                val args=arrayOf("${t.account}","${t.chat}","${t.message}")
                for(table in listOf("catalog_entries","audio_gain","metadata_status"))d.delete(table,"account=? AND chat=? AND message=?",args)
                d.execSQL("UPDATE tracks SET recordingId='',recordingDuration=0,catalogBitrate=0,title=?,artist=?,album='',albumArtist='',genre='',lyrics='',duration=? WHERE account=? AND chat=? AND message=?",arrayOf(t.title,t.artist,t.duration,t.account,t.chat,t.message))
                // Explicit verification can reconsider old catalogs after the live identity changes.
            }
            db.execSQL("INSERT OR IGNORE INTO tracks(account,chat,message,topic,playlist,title,artist,album,name,duration,mime,size,fileId,uniqueId) SELECT ?,?,?,?,?,?,?,?,?,?,?,?,?,? WHERE EXISTS (SELECT 1 FROM sources WHERE account=? AND chat=? AND (topic=-1 OR topic=?))",arrayOf(t.account,t.chat,t.message,t.topic,t.playlist,t.title,t.artist,t.album,t.name,t.duration,t.mime,t.size,t.fileId,t.unique,t.account,t.chat,t.topic))
            db.execSQL("UPDATE tracks SET topic=?,playlist=?,title=CASE WHEN uniqueId<>? OR title='' THEN ? ELSE title END,artist=CASE WHEN uniqueId<>? OR artist='' THEN ? ELSE artist END,name=?,duration=CASE WHEN recordingDuration>0 THEN duration WHEN ? > 0 THEN ? ELSE duration END,mime=?,size=?,fileId=?,album=CASE WHEN uniqueId<>? THEN '' ELSE album END,lyrics=CASE WHEN uniqueId<>? THEN '' ELSE lyrics END,genre=CASE WHEN uniqueId<>? THEN '' ELSE genre END,uniqueId=? WHERE account=? AND chat=? AND message=?",arrayOf(t.topic,t.playlist,t.unique,t.title,t.unique,t.artist,t.name,t.duration,t.duration,t.mime,t.size,t.fileId,t.unique,t.unique,t.unique,t.unique,t.account,t.chat,t.message))
            db.execSQL("INSERT OR REPLACE INTO source_tags SELECT account,chat,message,uniqueId,?,?,? FROM tracks WHERE account=? AND chat=? AND message=? AND uniqueId=?",arrayOf(t.title,t.artist,t.duration,t.account,t.chat,t.message,t.unique))
            d.setTransactionSuccessful()
        }finally{d.endTransaction()}
    }
    fun remove(account:Long,chat:Long,message:Long) { db.delete("catalog_entries","account=? AND chat=? AND message=?",arrayOf("$account","$chat","$message")); db.delete("audio_gain","account=? AND chat=? AND message=?",arrayOf("$account","$chat","$message")); db.delete("source_tags","account=? AND chat=? AND message=?",arrayOf("$account","$chat","$message")); db.delete("metadata_status","account=? AND chat=? AND message=?",arrayOf("$account","$chat","$message")); db.delete("tracks","account=? AND chat=? AND message=?",arrayOf("$account","$chat","$message")) }
    fun page(account:Long,s:Source,rows:List<Track>,cursor:Long,high:Long,finished:Boolean) {
        val d=db; d.beginTransaction(); try { if(hasSource(account,s.key)) {
            rows.forEach(::put)
            if(finished) d.execSQL("UPDATE sources SET checkpoint=?,cursor=0,high=0 WHERE account=? AND chat=? AND topic=?",arrayOf(maxOf(s.checkpoint,high),account,s.chat,s.topic))
            else d.execSQL("UPDATE sources SET cursor=?,high=? WHERE account=? AND chat=? AND topic=?",arrayOf(cursor,high,account,s.chat,s.topic))
        };d.setTransactionSuccessful() } finally { d.endTransaction() }
    }
    fun updateTags(t:Track,title:String?,artist:String?,album:String?,duration:Int,lyrics:String?,genre:String?=null,albumArtist:String?=null) {
        val d=db;d.beginTransaction()
        try{
            val imported=d.rawQuery("SELECT tags FROM catalog_entries WHERE account=? AND chat=? AND message=? AND uniqueId=?",arrayOf("${t.account}","${t.chat}","${t.message}",t.unique)).use{c->if(c.moveToFirst())org.json.JSONObject(c.getString(0))else null}
            val v=ContentValues()
            fun add(key:String,value:String?,catalogKey:String=key){if(!value.isNullOrBlank()&&imported?.optString(catalogKey).isNullOrBlank())v.put(key,if(key=="lyrics")value else TextRepair.clean(value))}
            add("title",title);add("artist",artist);add("album",album);add("albumArtist",albumArtist,"album_artist");add("genre",genre);add("lyrics",lyrics)
            if(duration>0&&(track(t.key)?.recordingDuration?:0L)==0L)v.put("duration",duration)
            if(v.size()>0)d.update("tracks",v,"account=? AND chat=? AND message=? AND uniqueId=?",arrayOf("${t.account}","${t.chat}","${t.message}",t.unique))
            d.setTransactionSuccessful()
        }finally{d.endTransaction()}
    }
    private fun createCatalog(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE catalog_scan(account INTEGER,chat INTEGER,scope INTEGER,checkpoint INTEGER,cursor INTEGER,high INTEGER,PRIMARY KEY(account,chat,scope))")
        db.execSQL("CREATE TABLE catalog_documents(account INTEGER,chat INTEGER,scope INTEGER,message INTEGER,digest TEXT,PRIMARY KEY(account,chat,scope,message))")
        db.execSQL("CREATE TABLE catalog_entries(account INTEGER,chat INTEGER,message INTEGER,uniqueId TEXT,catalogMessage INTEGER,digest TEXT,tags TEXT,document TEXT,codec TEXT,sampleRate INTEGER,channels INTEGER,complete INTEGER,hasArtwork INTEGER,PRIMARY KEY(account,chat,message))")
    }
    internal data class CatalogScan(val checkpoint:Long=0,val cursor:Long=0,val high:Long=0)
    internal fun catalogScan(a:Long,s:SourceKey):CatalogScan=db.rawQuery("SELECT checkpoint,cursor,high FROM catalog_scan WHERE account=? AND chat=? AND scope=?",arrayOf("$a","${s.chat}","${s.topic}")).use{c->if(c.moveToFirst())CatalogScan(c.getLong(0),c.getLong(1),c.getLong(2))else CatalogScan()}
    internal fun catalogResetScan(a:Long){db.delete("catalog_scan","account=?",arrayOf("$a"))}
    // Revisit old headers, including rejected documents previously checkpointed
    // by 0.6.0. Keep all projections and native metadata/audio caches intact.
    internal fun catalogVerify(a:Long){
        val d=db;d.beginTransaction()
        try{
            check(a!=0L&&a==Telegram.accountId&&!Downloads.isClearing)
            catalogResetScan(a)
            d.delete("catalog_documents","account=?",arrayOf("$a"))
            d.setTransactionSuccessful()
        }finally{d.endTransaction()}
    }
    internal fun catalogSeen(a:Long,s:SourceKey,message:Long,digest:String)=db.rawQuery("SELECT 1 FROM catalog_documents WHERE account=? AND chat=? AND scope=? AND message=? AND digest=?",arrayOf("$a","${s.chat}","${s.topic}","$message",digest)).use{it.moveToFirst()}
    internal fun catalogMayApply(t:Track,doc:Long,digest:String):Boolean=db.rawQuery("SELECT catalogMessage,digest FROM catalog_entries WHERE account=? AND chat=? AND message=? AND uniqueId=?",arrayOf("${t.account}","${t.chat}","${t.message}",t.unique)).use{!it.moveToFirst()||it.getLong(0)<doc||(it.getLong(0)==doc&&it.getString(1)==digest)}
    internal fun catalogUsable(t:Track):Boolean{
        val art=db.rawQuery("SELECT hasArtwork FROM catalog_entries WHERE account=? AND chat=? AND message=? AND uniqueId=? AND complete=1 AND EXISTS (SELECT 1 FROM tracks t WHERE t.account=catalog_entries.account AND t.chat=catalog_entries.chat AND t.message=catalog_entries.message AND t.uniqueId=catalog_entries.uniqueId AND (t.album='' OR t.albumArtist<>''))",arrayOf("${t.account}","${t.chat}","${t.message}",t.unique)).use{c->if(c.moveToFirst())c.getInt(0)!=0 else return false}
        return !art||ArtCache.hasTrackArtwork(t)
    }
    internal fun catalogCount(a:Long)=db.rawQuery("SELECT count(*) FROM catalog_entries WHERE account=?",arrayOf("$a")).use{it.moveToFirst();it.getInt(0)}
    internal data class CatalogMatch(val track:Track,val entry:CatalogEntry,val artworkOk:Boolean)
    // All entry metadata, processed document and cursor commit together. External
    // art/lyric writes precede this idempotent transaction and bind to physical identity.
    internal fun catalogCommit(a:Long,s:SourceKey,scan:CatalogScan,doc:Long=0,digest:String="",matches:List<CatalogMatch> = emptyList()):Int{
        val d=db;d.beginTransaction()
        try{
            check(a==Telegram.accountId&&hasSource(a,s)&&!Downloads.isClearing)
            var imported=0
            for((t,e,artworkOk) in matches){
                val fresh=track(t.key)?:continue
                if(fresh.unique!=t.unique||fresh.size!=t.size||fresh.name!=t.name||fresh.topic!=t.topic||!s.includes(fresh)||!catalogMayApply(t,doc,e.digest))continue
                val args=arrayOf("$a","${t.chat}","${t.message}",t.unique)
                val values=ContentValues().apply{
                    for(k in listOf("title","artist","album","genre"))e.tags[k]?.takeIf{it.isNotBlank()}?.let{put(k,TextRepair.clean(it))}
                    e.tags["album_artist"]?.takeIf{it.isNotBlank()}?.let{put("albumArtist",TextRepair.clean(it))}
                    if(e.durationMs>0)put("duration",e.duration)
                    put("recordingId",e.recording);put("recordingDuration",e.durationMs);put("catalogBitrate",e.bitrate)
                }
                d.update("tracks",values,"account=? AND chat=? AND message=? AND uniqueId=?",args)
                val complete=e.complete&&artworkOk
                d.execSQL("INSERT OR REPLACE INTO catalog_entries VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",arrayOf(a,t.chat,t.message,t.unique,doc,e.digest,org.json.JSONObject(e.tags.filterKeys{it!="lyrics"}).toString(),e.document,e.codec,e.rate,e.channels,if(complete&&!e.tags["lyrics"].isNullOrBlank())1 else 0,if(e.artwork.isNotEmpty())1 else 0))
                putGain(t,e.gain())
                if(e.backgroundReady&&artworkOk)metadataMark(t,"READY")
                imported++
            }
            if(doc>0)d.execSQL("INSERT OR REPLACE INTO catalog_documents VALUES(?,?,?,?,?)",arrayOf(a,s.chat,s.topic,doc,digest))
            d.execSQL("INSERT OR REPLACE INTO catalog_scan VALUES(?,?,?,?,?,?)",arrayOf(a,s.chat,s.topic,scan.checkpoint,scan.cursor,scan.high))
            d.setTransactionSuccessful();return imported
        }finally{d.endTransaction()}
    }
    data class Cached(val id:Int,val unique:String,val touched:Long)
    fun touch(account:Long,file:TdApi.File) { db.execSQL("INSERT OR REPLACE INTO cache VALUES(?,?,?,?)",arrayOf(account,file.id,file.remote.uniqueId,System.currentTimeMillis())) }
    fun audioCandidates(account:Long)=db.rawQuery("SELECT DISTINCT fileId,uniqueId FROM tracks WHERE account=? AND uniqueId<>'' AND fileId>0 AND EXISTS (SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat AND (s.topic=-1 OR s.topic=tracks.topic))",arrayOf("$account")).use{c->buildList{while(c.moveToNext())add(Cached(c.getInt(0),c.getString(1),0))}}
    fun cached(account:Long) = db.rawQuery("SELECT fileId,uniqueId,touched FROM cache WHERE account=? ORDER BY touched",arrayOf("$account")).use { c -> buildList { while(c.moveToNext())add(Cached(c.getInt(0),c.getString(1),c.getLong(2))) } }
    fun uncache(account:Long,id:Int){db.delete("cache","account=? AND fileId=?",arrayOf("$account","$id"))}
    fun prefs() = app.getSharedPreferences("playback",Context.MODE_PRIVATE)
}
private fun field(o:Any?,name:String):Any? = runCatching { o?.javaClass?.getField(name)?.get(o) }.getOrNull()
internal fun topicId(m:TdApi.Message):Long {
    val topic=field(m,"topicId")
    if(topic!=null) return (field(topic,"forumTopicId") as? Number)?.toLong() ?: (field(topic,"messageThreadId") as? Number)?.toLong() ?: 0
    return (field(m,"forumTopicId") as? Number)?.toLong() ?: (field(m,"messageThreadId") as? Number)?.toLong() ?: 0
}
// A few TDLib builds expose a General message with a zero thread ID even
// while their actual forum listing identifies General as 1 or 1 << 20.
internal fun indexedTopic(m:TdApi.Message,topics:Map<Long,String>):Long{
    val actual=topicId(m)
    if(actual!=0L||topics.isEmpty()||topics.containsKey(0L))return actual
    return topics.keys.firstOrNull{it==1L||it==(1L shl 20)}?:actual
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
    val topic=indexedTopic(m,topics); if(!source.key.includes(m.chatId,topic))return null
    val playlist=topics[topic] ?: if(source.topic!=WHOLE_CHAT||topic==0L)source.name else "${source.name} / Topic $topic"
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
            var success=false;val started=android.os.SystemClock.elapsedRealtime();var pages=0;var total=0;var missingTopics=0
            fun checkSession(){if(account!=Telegram.accountId||!Telegram.isReady()||!Telegram.isConnected())throw IOException("Waiting for Telegram connection")}
            fun report(message:String){lastStatus=message;progress(message)}
            try {
                checkSession()
                if(verify)Library.resetCheckpoints(account)
                report(if(verify)"Verifying library…" else "Synchronizing library…")
                val forumTopics=mutableMapOf<Long,List<Telegram.Topic>>()
                for(initial in Library.sources(account)) {
                    checkSession()
                    if(!Library.hasSource(account,initial.key))continue
                    val available=forumTopics.getOrPut(initial.chat){
                        if(initial.topic==WHOLE_CHAT)runCatching{Telegram.topics(initial.chat)}.getOrDefault(emptyList())
                        else Telegram.topics(initial.chat)
                    }
                    val scope=if(initial.topic==WHOLE_CHAT)null else available.firstOrNull{it.id==initial.topic}
                    if(initial.topic!=WHOLE_CHAT&&scope==null){
                        missingTopics++;Diagnostics.event("Index: selected topic unavailable");report("Topic unavailable: ${initial.name}");continue
                    }
                    val topics=if(available.isEmpty())names[account to initial.chat].orEmpty() else available.associate{it.id to it.name}
                    names[account to initial.chat]=topics;Library.updateTopics(account,initial.chat,topics)
                    // Finish any interrupted backfill, then scan from the head for messages added meanwhile.
                    val passes=if(initial.cursor!=0L)2 else 1
                    repeat(passes){
                        val s=Library.sources(account).firstOrNull{it.key==initial.key}?:return@repeat
                        var cursor=s.cursor;var high=s.high;var count=0
                        while(Library.hasSource(account,s.key)){
                            checkSession()
                            var raw=Telegram.history(s.chat,scope,cursor);pages++
                            var page=raw.filter{cursor==0L||it.id<cursor}
                            // TDLib may return a short page or a temporarily repeated anchor.
                            if(page.isEmpty()){
                                repeat(2){if(page.isEmpty()){Thread.sleep(250);checkSession();raw=Telegram.history(s.chat,scope,cursor);pages++;page=raw.filter{cursor==0L||it.id<cursor}}}
                                checkSession()
                                if(page.isEmpty()){
                                    // A repeated anchor is not proof of end of history. Ask just before it.
                                    if(cursor>0L&&raw.isNotEmpty()){
                                        raw=Telegram.history(s.chat,scope,cursor-1);pages++;page=raw.filter{it.id<cursor}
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
                checkSession()
                if(CatalogImporter.enabled(account))CatalogImporter.scan(account,forumTopics){report(it)}
                checkSession();success=true;report(if(missingTopics==0)"Library synchronized" else "Library synchronized · $missingTopics topics unavailable")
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
            is TdApi.UpdateNewMessage -> { val a=Telegram.accountId; if(a==0L)return; Indexer.worker.execute { if(a==Telegram.accountId) runCatching { val m=update.message; val topics=Indexer.names[a to m.chatId].orEmpty(); val s=Library.sources(a).firstOrNull{it.key.includes(m.chatId,indexedTopic(m,topics))}?:return@runCatching; trackFrom(a,m,s,topics)?.let{Library.put(it);Indexer.changed()} } } }
            is TdApi.UpdateMessageContent -> { val a=Telegram.accountId; if(a==0L)return; Indexer.worker.execute { if(a==Telegram.accountId) runCatching { val s=Library.sources(a).firstOrNull{it.chat==update.chatId}?:return@runCatching; val m=Telegram.call(TdApi.GetMessage(update.chatId,update.messageId)) as TdApi.Message; val topics=Indexer.names[a to s.chat].orEmpty(); val matching=Library.sources(a).firstOrNull{it.key.includes(m.chatId,indexedTopic(m,topics))}; val t=matching?.let{trackFrom(a,m,it,topics)}; if(t!=null)Library.put(t) else Library.remove(a,s.chat,update.messageId);Indexer.changed() } } }
            is TdApi.UpdateDeleteMessages -> { if(!update.isPermanent)return; val a=Telegram.accountId; if(a==0L)return; Indexer.worker.execute { if(a==Telegram.accountId&&Library.isSelected(a,update.chatId)){update.messageIds.forEach { Library.remove(a,update.chatId,it) };Indexer.changed()} } }
        }
    }
}

object ArtCache {
    @Volatile var generation=0L;private set
    @Synchronized fun clear(account:Long):Boolean{
        val paths=listOf(java.io.File(Library.app.filesDir,"art-v2-$account"),java.io.File(Library.app.cacheDir,"art-$account"))
        pointers.clear();rawImages.keys.removeAll{it.startsWith("$account/")};artBytes.remove(account)
        // Evaluate both directories even if one deletion fails.
        val removed=paths.map{!it.exists()||it.deleteRecursively()}
        generation++
        return removed.all{it}&&paths.none{it.exists()}
    }

    private val pointers=java.util.concurrent.ConcurrentHashMap<String,String>()
    private val rawImages=HashMap<String,String>()
    private val artBytes=HashMap<Long,Long>()
    private fun hash(bytes:ByteArray):String{
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex="0123456789abcdef"
        return buildString(64){for(b in digest){val n=b.toInt() and 255;append(hex[n ushr 4]);append(hex[n and 15])}}
    }
    private fun identity(t:Track)=hash(t.unique.ifBlank{t.key}.toByteArray(Charsets.UTF_8))
    private fun root(t:Track)=java.io.File(Library.app.filesDir,"art-v2-${t.account}")
    private fun link(t:Track)=java.io.File(java.io.File(root(t),"links"),identity(t))
    private fun albumLink(t:Track,oldIdentity:Boolean=false):java.io.File?{
        if(t.album.isBlank()||(if(oldIdentity)t.artist else t.albumCredit).isBlank())return null
        val identity=if(oldIdentity)AlbumIdentity.key(t.album,t.artist,"") else t.albumKey
        val key=hash(identity.toByteArray(Charsets.UTF_8))
        return java.io.File(java.io.File(root(t),"albums"),key)
    }
    private fun image(t:Track,key:String)=java.io.File(java.io.File(root(t),"images"),"$key.jpg")
    private fun legacy(t:Track)=java.io.File(java.io.File(Library.app.cacheDir,"art-${t.account}"),identity(t)+".jpg")
    private fun linked(t:Track,f:java.io.File?):java.io.File?=runCatching{
        val pointerFile=f?:return@runCatching null
        val path=pointerFile.absolutePath
        val key=pointers[path]?:pointerFile.takeIf{it.isFile&&it.length()==64L}?.readText()?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}?.also{
            if(pointers.size>40000)pointers.clear()
            pointers[path]=it
        }?:return@runCatching null
        image(t,key).takeIf{it.isFile}
    }.getOrNull()
    fun hasTrackArtwork(t:Track)=linked(t,link(t))!=null
    fun find(t:Track)=linked(t,link(t))?:legacy(t).takeIf{it.isFile}?:linked(t,albumLink(t))?:
        if(t.albumArtist.isNotBlank()&&!t.artist.equals(t.albumCredit,ignoreCase=true))linked(t,albumLink(t,true))else null
    private fun atomic(dest:java.io.File,bytes:ByteArray){
        dest.parentFile?.mkdirs()
        val tmp=java.io.File(dest.parentFile,dest.name+".tmp")
        try{tmp.writeBytes(bytes);check(tmp.renameTo(dest)){"Artwork write failed"}}finally{tmp.delete()}
    }
    @Synchronized fun migrate(t:Track){
        val old=legacy(t);if(old.isFile&&linked(t,link(t))==null&&old.length() in 1L..4L*1048576)store(t,old.readBytes())
    }
    @Synchronized fun store(t:Track,data:ByteArray){
        if(t.account!=Telegram.accountId||Library.track(t.key)?.unique!=t.unique)return
        val rawKey="${t.account}/"+hash(data)
        val known=rawImages[rawKey]
        if(known!=null&&image(t,known).isFile){linkImage(t,known);return}
        val opt=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
        android.graphics.BitmapFactory.decodeByteArray(data,0,data.size,opt)
        if(opt.outWidth<=0||opt.outHeight<=0)return
        var sample=1;while(maxOf(opt.outWidth,opt.outHeight)/sample>512)sample*=2
        opt.inJustDecodeBounds=false;opt.inSampleSize=sample
        val bmp=android.graphics.BitmapFactory.decodeByteArray(data,0,data.size,opt)?:return
        val bytes=try{java.io.ByteArrayOutputStream().use{check(bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG,85,it));it.toByteArray()}}finally{bmp.recycle()}
        val key=hash(bytes);val dest=image(t,key)
        if(!dest.isFile){
            val parent=dest.parentFile
            val before=artBytes[t.account]?:parent?.listFiles()?.filter{it.extension=="jpg"}?.sumOf{it.length()}?:0L
            atomic(dest,bytes)
            var total=before+dest.length()
            if(total>256*1048576L){
                val files=parent?.listFiles()?.filter{it.extension=="jpg"}?.sortedBy{it.lastModified()}.orEmpty()
                total=files.sumOf{it.length()}
                for(f in files){if(total<=256*1048576L)break;if(f==dest)continue;val length=f.length();if(f.delete())total-=length}
            }
            artBytes[t.account]=total
        }
        if(rawImages.size>=20000)rawImages.clear()
        rawImages[rawKey]=key
        linkImage(t,key)
    }
    private fun linkImage(t:Track,key:String){
        val fresh=Library.track(t.key)?.takeIf{it.unique==t.unique}?:return
        val pointer=key.toByteArray(Charsets.US_ASCII)
        val trackLink=link(t)
        if(linked(t,trackLink)!=image(t,key)){atomic(trackLink,pointer);pointers[trackLink.absolutePath]=key}
        albumLink(fresh)?.let{if(linked(fresh,it)==null){atomic(it,pointer);pointers[it.absolutePath]=key}}
        legacy(t).delete()
    }
}
