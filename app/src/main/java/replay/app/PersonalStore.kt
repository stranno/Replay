package replay.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

/** Account-scoped, versioned records. No TDLib IDs that differ between devices, credentials or paths. */
data class PersonalRecord(val key:String,val updated:Long,val device:String,val value:JSONObject)
data class SavedPlaylist(val id:String,val name:String,val keys:List<String>)
data class PlayStat(val count:Int,val listenedMs:Long,val lastPlayed:Long)
data class HistoryEvent(val id:String,val track:String,val title:String,val artist:String,val started:Long,val listenedMs:Long)
data class PersonalView(
    val favorites:Set<String> = emptySet(), val playlists:List<SavedPlaylist> = emptyList(),
    val stats:Map<String,PlayStat> = emptyMap(), val podcastOverrides:Map<String,Boolean> = emptyMap(),
    val positions:Map<String,Long> = emptyMap(), val history:List<HistoryEvent> = emptyList()
){
    fun podcast(t:Track)=podcastOverrides[t.key] ?: (t.duration>=20*60)
}
object PersonalStore {
    private lateinit var dbHelper:SQLiteOpenHelper
    private lateinit var context:Context
    val worker=Executors.newSingleThreadExecutor()
    private val idPattern=Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    @Volatile private var cached=0L to PersonalView()
    private val listeners=java.util.concurrent.CopyOnWriteArrayList<()->Unit>()
    fun observe(listener:()->Unit){listeners.add(listener)}
    fun remove(listener:()->Unit){listeners.remove(listener)}
    fun changed(){listeners.forEach{runCatching{it()}}}
    fun init(c:Context){
        context=c.applicationContext
        dbHelper=object:SQLiteOpenHelper(context,"personal.db",null,2){
            override fun onCreate(db:SQLiteDatabase){
                db.execSQL("CREATE TABLE records(account INTEGER NOT NULL,k TEXT NOT NULL,updated INTEGER NOT NULL,device TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY(account,k))")
                createSyncTables(db)
            }
            override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
                if(oldVersion<2)createSyncTables(db)
            }
        }
        dbHelper.setWriteAheadLoggingEnabled(true)
    }
    private fun createSyncTables(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE sync_outbox(account INTEGER NOT NULL,k TEXT NOT NULL,updated INTEGER NOT NULL,device TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY(account,k))")
        db.execSQL("CREATE TABLE sync_seen(account INTEGER NOT NULL,token TEXT NOT NULL,PRIMARY KEY(account,token))")
        db.execSQL("CREATE TABLE sync_seed(account INTEGER PRIMARY KEY)")
    }
    private val db get()=dbHelper.writableDatabase
    @Synchronized fun device():String {
        val p=context.getSharedPreferences("personal-device",Context.MODE_PRIVATE)
        return p.getString("id",null) ?: UUID.randomUUID().toString().also{check(p.edit().putString("id",it).commit())}
    }
    fun validDevice(s:String)=idPattern.matches(s)
    fun validTrack(account:Long,s:String):Boolean {
        val p=s.split('/')
        return account!=0L&&p.size==3&&p[0].toLongOrNull()==account&&p[1].toLongOrNull()?.let{it!=0L}==true&&p[2].toLongOrNull()?.let{it>0L}==true
    }
    fun records(account:Long):List<PersonalRecord> = db.rawQuery("SELECT k,updated,device,value FROM records WHERE account=? ORDER BY k",arrayOf("$account")).use{c->
        buildList{while(c.moveToNext())add(PersonalRecord(c.getString(0),c.getLong(1),c.getString(2),JSONObject(c.getString(3))))}
    }
    fun eqProfiles(account:Long):List<PersonalRecord> = db.rawQuery("SELECT k,updated,device,value FROM records WHERE account=? AND k LIKE 'eqprofile:%' ORDER BY k",arrayOf("$account")).use{c->
        buildList{while(c.moveToNext())add(PersonalRecord(c.getString(0),c.getLong(1),c.getString(2),JSONObject(c.getString(3))))}
    }
    fun record(account:Long,key:String):PersonalRecord? = db.rawQuery("SELECT updated,device,value FROM records WHERE account=? AND k=?",arrayOf("$account",key)).use{c->
        if(c.moveToFirst())PersonalRecord(key,c.getLong(0),c.getString(1),JSONObject(c.getString(2)))else null
    }
    private fun upsert(account:Long,r:PersonalRecord){
        // A replayed snapshot never increments a play count or overwrites a newer change.
        db.execSQL("INSERT OR IGNORE INTO records VALUES(?,?,?,?,?)",arrayOf(account,r.key,r.updated,r.device,r.value.toString()))
        db.execSQL("UPDATE records SET updated=?,device=?,value=? WHERE account=? AND k=? AND (updated<? OR (updated=? AND device<?))",
            arrayOf(r.updated,r.device,r.value.toString(),account,r.key,r.updated,r.updated,r.device))
    }
    @Synchronized fun put(account:Long,key:String,value:JSONObject,at:Long=System.currentTimeMillis()){
        if(account==0L)return
        val old=record(account,key)
        if(old?.value?.toString()==value.toString())return
        val r=PersonalRecord(key,maxOf(at,(old?.updated?:0L)+1),device(),value)
        val d=db;d.beginTransaction()
        try{
            upsert(account,r)
            d.execSQL("INSERT OR REPLACE INTO sync_outbox VALUES(?,?,?,?,?)",arrayOf(account,r.key,r.updated,r.device,r.value.toString()))
            d.setTransactionSuccessful()
        }finally{d.endTransaction()}
    }
    @Synchronized fun merge(account:Long,records:List<PersonalRecord>){
        val d=db;d.beginTransaction()
        try{records.forEach{upsert(account,it)};d.setTransactionSuccessful()}finally{d.endTransaction()}
    }
    @Synchronized fun seedOutbox(a:Long){
        val d=db;d.beginTransaction()
        try{
            val seeded=d.rawQuery("SELECT 1 FROM sync_seed WHERE account=?",arrayOf("$a")).use{it.moveToFirst()}
            if(!seeded){
                d.execSQL("INSERT OR IGNORE INTO sync_outbox SELECT * FROM records WHERE account=?",arrayOf(a))
                d.execSQL("INSERT INTO sync_seed VALUES(?)",arrayOf(a))
            }
            d.setTransactionSuccessful()
        }finally{d.endTransaction()}
    }
    fun seen(a:Long,token:String)=db.rawQuery("SELECT 1 FROM sync_seen WHERE account=? AND token=?",arrayOf("$a",token)).use{it.moveToFirst()}
    fun pending(a:Long):List<PersonalRecord> = db.rawQuery("SELECT k,updated,device,value FROM sync_outbox WHERE account=? ORDER BY updated,k LIMIT 512",arrayOf("$a")).use{c->
        buildList{
            var bytes=0L
            while(c.moveToNext()){
                val raw=c.getString(3);bytes+=raw.toByteArray(Charsets.UTF_8).size+1024L
                if(bytes>4L*1024*1024&&isNotEmpty())break
                add(PersonalRecord(c.getString(0),c.getLong(1),c.getString(2),JSONObject(raw)))
            }
        }
    }
    fun pendingCount(a:Long)=db.rawQuery("SELECT count(*) FROM sync_outbox WHERE account=?",arrayOf("$a")).use{it.moveToFirst();it.getInt(0)}
    @Synchronized fun receive(a:Long,token:String,records:List<PersonalRecord>,acknowledge:Boolean){
        val d=db;d.beginTransaction()
        try{
            records.forEach{r->
                upsert(a,r)
                // Never acknowledge a newer local edit while an older upload was in flight.
                if(acknowledge)d.execSQL("DELETE FROM sync_outbox WHERE account=? AND k=? AND updated=? AND device=?",arrayOf(a,r.key,r.updated,r.device))
                // No need to publish a local version already superseded by a remote winner.
                d.execSQL("DELETE FROM sync_outbox WHERE account=? AND k=? AND (updated<? OR (updated=? AND device<?))",arrayOf(a,r.key,r.updated,r.updated,r.device))
            }
            d.execSQL("INSERT OR IGNORE INTO sync_seen VALUES(?,?)",arrayOf(a,token))
            d.setTransactionSuccessful()
        }finally{d.endTransaction()}
    }
    fun current(account:Long)=cached.let{if(it.first==account)it.second else PersonalView()}
    fun ensure(account:Long)=cached.let{if(it.first==account)it.second else reload(account)}
    @Synchronized fun reload(account:Long):PersonalView{
        val favorites=mutableSetOf<String>();val playlists=mutableListOf<SavedPlaylist>()
        val history=mutableListOf<HistoryEvent>();val stats=mutableMapOf<String,PlayStat>();val podcasts=mutableMapOf<String,Boolean>();val positions=mutableMapOf<String,Long>()
        for(r in records(account)){
            val v=r.value;val key=r.key.substringAfter(':')
            when(r.key.substringBefore(':')){
                "favorite"->if(v.optBoolean("on"))favorites.add(key)
                "playlist"->if(!v.optBoolean("deleted"))playlists.add(SavedPlaylist(key,v.getString("name"),strings(v.getJSONArray("tracks"))))
                "play"->{val track=v.getString("track");val old=stats[track]?:PlayStat(0,0,0);history.add(HistoryEvent(key,track,v.getString("title"),v.getString("artist"),v.getLong("started"),v.getLong("listened")));stats[track]=PlayStat(old.count+1,old.listenedMs+v.getLong("listened"),maxOf(old.lastPlayed,v.getLong("started")))}
                "podcast"->podcasts[key]=v.getBoolean("on")
                "position"->positions[key]=v.getLong("ms")
            }
        }
        val result=PersonalView(favorites,playlists.sortedBy{it.name.lowercase()},stats,podcasts,positions,history.sortedByDescending{it.started})
        // Do not publish an old account's data as the current account.
        if(account==Telegram.accountId)cached=account to result
        return result
    }
    fun change(account:Long,action:()->Unit){
        if(account==0L)return
        worker.execute{if(account==Telegram.accountId){runCatching{action();reload(account);changed()}.onFailure{android.util.Log.w("ReplayPersonal","Local change failed",it)}}}
    }
    fun favorite(account:Long,key:String,on:Boolean)=put(account,"favorite:$key",JSONObject().put("on",on))
    fun podcast(account:Long,key:String,on:Boolean)=put(account,"podcast:$key",JSONObject().put("on",on))
    fun playlist(account:Long,id:String,name:String,keys:List<String>,deleted:Boolean=false)=
        put(account,"playlist:$id",JSONObject().put("name",name.trim().take(120)).put("tracks",JSONArray(keys.distinct())).put("deleted",deleted))
    fun position(account:Long,key:String,ms:Long)=put(account,"position:$key",JSONObject().put("ms",ms.coerceAtLeast(0)))
    fun play(account:Long,id:String,key:String,started:Long,listened:Long,title:String,artist:String)=
        put(account,"play:$id",JSONObject().put("track",key).put("started",started).put("listened",listened).put("title",title.take(512)).put("artist",artist.take(512)))
    fun recordListening(account:Long,id:String,key:String,started:Long,listened:Long,title:String,artist:String,
                        duration:Long,ms:Long,newPlay:Boolean,positionChanged:Boolean){
        worker.execute{
            if(account!=Telegram.accountId)return@execute
            runCatching{
                val prior=ensure(account)
                var view=prior
                if(newPlay){
                    val old=record(account,"play:$id")
                    val previous=old?.value?.optLong("listened")?:0L
                    play(account,id,key,started,listened,title,artist)
                    val event=HistoryEvent(id,key,title.take(512),artist.take(512),started,listened)
                    val oldStat=prior.stats[key]?:PlayStat(0,0,0)
                    val stat=PlayStat(oldStat.count+(if(old==null)1 else 0),oldStat.listenedMs+listened-previous,maxOf(oldStat.lastPlayed,started))
                    // Only the active listening event changed. Avoid re-reading the entire SQL
                    // history on every periodic progress checkpoint.
                    val history=if(old==null)(listOf(event)+prior.history).sortedByDescending{it.started}
                        else prior.history.map{if(it.id==id)event else it}
                    view=view.copy(stats=prior.stats+(key to stat),history=history)
                }
                if(positionChanged&&listened>0){
                    val t=Library.track(key)
                    val podcast=record(account,"podcast:$key")?.value?.optBoolean("on") ?: ((t?.duration?:0)>=1200||duration>=1200000)
                    if(podcast){position(account,key,ms);view=view.copy(positions=view.positions+(key to ms))}
                }
                if(account==Telegram.accountId){cached=account to view;changed()}
            }.onFailure{android.util.Log.w("ReplayPersonal","Playback history update failed",it)}
        }
    }
    fun strings(a:JSONArray):List<String> = (0 until a.length()).map{a.getString(it)}
}
