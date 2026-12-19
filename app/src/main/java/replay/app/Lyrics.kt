package replay.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

internal data class LyricUi(val source:String="",val lyrics:LyricText?=null,val status:String="Waiting for audio metadata",val offset:Long=0,val canFetch:Boolean=false)
internal data class LyricRecord(val status:String,val source:String,val raw:String,val quality:Int,val expires:Long,val obtained:Long=0)
internal data class CloudLyric(val fingerprint:String,val record:LyricRecord)
internal object LyricStore {
    private lateinit var helper:SQLiteOpenHelper
    fun init(c:Context){
        helper=object:SQLiteOpenHelper(c.applicationContext,"lyrics.db",null,2){
            override fun onCreate(db:SQLiteDatabase){
                db.execSQL("CREATE TABLE embedded(account INTEGER NOT NULL, track TEXT NOT NULL, identity TEXT NOT NULL, status TEXT NOT NULL, raw TEXT NOT NULL, PRIMARY KEY(account,track,identity))")
                db.execSQL("CREATE TABLE remote(account INTEGER NOT NULL, fingerprint TEXT NOT NULL, status TEXT NOT NULL, source TEXT NOT NULL, raw TEXT NOT NULL, quality INTEGER NOT NULL, expires INTEGER NOT NULL, touched INTEGER NOT NULL, cloud INTEGER NOT NULL DEFAULT 0, accessed INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(account,fingerprint))")
                db.execSQL("CREATE TABLE offsets(account INTEGER NOT NULL, track TEXT NOT NULL, identity TEXT NOT NULL, ms INTEGER NOT NULL, PRIMARY KEY(account,track,identity))")
            }
            override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){if(oldVersion<2){db.execSQL("ALTER TABLE remote ADD COLUMN cloud INTEGER NOT NULL DEFAULT 0");db.execSQL("ALTER TABLE remote ADD COLUMN accessed INTEGER NOT NULL DEFAULT 0");db.execSQL("UPDATE remote SET accessed=touched")}}
        }
        helper.setWriteAheadLoggingEnabled(true)
    }
    private val db get()=helper.writableDatabase
    fun identity(t:Track)=t.unique.ifBlank{t.name}+"/${t.size}"
    fun embedded(t:Track):LyricRecord?=db.rawQuery("SELECT status,raw FROM embedded WHERE account=? AND track=? AND identity=?",arrayOf("${t.account}",t.key,identity(t))).use{
        if(it.moveToFirst())LyricRecord(it.getString(0),"Embedded",it.getString(1),0,Long.MAX_VALUE)else null
    }
    fun putEmbedded(t:Track,result:EmbeddedLyrics.Result){
        db.execSQL("INSERT OR REPLACE INTO embedded VALUES(?,?,?,?,?)",arrayOf(t.account,t.key,identity(t),result.state,result.text))
    }
    fun remote(a:Long,f:String):LyricRecord?=db.rawQuery("SELECT status,source,raw,quality,expires,touched FROM remote WHERE account=? AND fingerprint=?",arrayOf("$a",f)).use{
        if(it.moveToFirst())LyricRecord(it.getString(0),it.getString(1),it.getString(2),it.getInt(3),it.getLong(4),it.getLong(5))else null
    }
    @Synchronized fun putRemote(a:Long,f:String,result:LyricRecord,fromCloud:Boolean=false){
        val obtained=result.obtained.takeIf{it>0}?:System.currentTimeMillis()
        val old=remote(a,f)
        if(old?.status=="FOUND"){
            if(result.status!="FOUND"||old.quality>result.quality)return
            if(old.quality==result.quality){
                // Content already present remotely is acknowledged without republishing it.
                if(old.raw==result.raw&&old.source==result.source){
                    if(fromCloud)db.execSQL("UPDATE remote SET cloud=1 WHERE account=? AND fingerprint=? AND raw=? AND source=?",arrayOf(a,f,result.raw,result.source))
                    return
                }
                if(old.obtained>obtained||(old.obtained==obtained&&old.source+"\u0000"+old.raw>=result.source+"\u0000"+result.raw))return
            }
        }
        val d=db;d.beginTransaction()
        try{
            d.execSQL("INSERT OR REPLACE INTO remote(account,fingerprint,status,source,raw,quality,expires,touched,cloud,accessed) VALUES(?,?,?,?,?,?,?,?,?,?)",arrayOf(a,f,result.status,result.source,result.raw,result.quality,result.expires,obtained,if(fromCloud)1 else 0,System.currentTimeMillis()))
            // Lyrics never count against the audio cache. Retain up to 32 MiB of provider text per account.
            d.execSQL("DELETE FROM remote WHERE account=? AND fingerprint IN (SELECT fingerprint FROM remote WHERE account=? ORDER BY accessed DESC LIMIT -1 OFFSET 20000)",arrayOf(a,a))
            var bytes=d.rawQuery("SELECT COALESCE(SUM(length(CAST(raw AS BLOB))),0) FROM remote WHERE account=?",arrayOf("$a")).use{if(it.moveToFirst())it.getLong(0)else 0L}
            if(bytes>32L*1024*1024){
                val old=d.rawQuery("SELECT fingerprint,length(CAST(raw AS BLOB)) FROM remote WHERE account=? ORDER BY accessed",arrayOf("$a")).use{c->buildList{while(c.moveToNext())add(c.getString(0) to c.getLong(1))}}
                for((id,n) in old){if(bytes<=32L*1024*1024)break;d.delete("remote","account=? AND fingerprint=?",arrayOf("$a",id));bytes-=n}
            }
            d.setTransactionSuccessful()
        }finally{d.endTransaction()}
    }
    fun pending(a:Long):List<CloudLyric> = db.rawQuery("SELECT fingerprint,source,raw,quality,touched FROM remote WHERE account=? AND status='FOUND' AND cloud=0 ORDER BY touched LIMIT 256",arrayOf("$a")).use{c->
        buildList{
            var bytes=0
            while(c.moveToNext()){
                val raw=c.getString(2);bytes+=raw.toByteArray(Charsets.UTF_8).size+1024
                if(bytes>1024*1024&&isNotEmpty())break
                add(CloudLyric(c.getString(0),LyricRecord("FOUND",c.getString(1),raw,c.getInt(3),Long.MAX_VALUE,c.getLong(4))))
            }
        }
    }
    fun acknowledge(a:Long,records:List<CloudLyric>){
        val d=db;d.beginTransaction()
        try{
            for(x in records){val r=x.record;d.execSQL("UPDATE remote SET cloud=1 WHERE account=? AND fingerprint=? AND source=? AND raw=? AND quality=? AND touched=?",arrayOf(a,x.fingerprint,r.source,r.raw,r.quality,r.obtained))}
            d.setTransactionSuccessful()
        }finally{d.endTransaction()}
    }
    fun pendingCount(a:Long)=db.rawQuery("SELECT count(*) FROM remote WHERE account=? AND status='FOUND' AND cloud=0",arrayOf("$a")).use{it.moveToFirst();it.getInt(0)}
    @Synchronized fun clear(a:Long){db.delete("remote","account=?",arrayOf("$a"))}
    fun offset(t:Track)=db.rawQuery("SELECT ms FROM offsets WHERE account=? AND track=? AND identity=?",arrayOf("${t.account}",t.key,identity(t))).use{if(it.moveToFirst())it.getLong(0)else 0L}
    fun offset(t:Track,ms:Long){db.execSQL("INSERT OR REPLACE INTO offsets VALUES(?,?,?,?)",arrayOf(t.account,t.key,identity(t),ms.coerceIn(-15000,15000)))}
}

internal object Lyrics {
    // 0 embedded only, 1 manual, 2 automatic Wi-Fi, 3 automatic any network.
    fun mode()=Library.prefs().getInt("lyricsMode",0).coerceIn(0,3)
    fun third()=Library.prefs().getBoolean("lyricsLyrically",false)
    private lateinit var app:Context
    private val worker=Executors.newSingleThreadExecutor()
    private val running=AtomicBoolean(false)
    private val revisionValue=MutableStateFlow(0)
    val revision:StateFlow<Int> get()=revisionValue
    private val revisions=AtomicInteger()
    private fun changed(){revisionValue.value=revisions.incrementAndGet()}
    fun cloudChanged(){changed()}
    fun cloudUploadSafe()=current==null||allowCurrent
    @Volatile private var visible:String?=null
    @Volatile private var manual:String?=null
    @Volatile private var queue:List<String> = emptyList()
    @Volatile private var current:String?=null
    @Volatile private var allowCurrent=false
    @Volatile private var allowNext=false
    @Volatile private var lastPlan=0L
    @Volatile private var activeStatus="idle"
    private val cooldown=hashMapOf<String,Long>() // network worker only
    private val cloudChecks=hashMapOf<String,Long>()
    private val attempts=hashMapOf<String,Long>() // delay repeated checks for uninspected tracks
    private val hits=AtomicInteger();private val requests=AtomicInteger();private val embeddedHits=AtomicInteger()
    @Volatile private var lastLatency=0L
    fun init(c:Context){app=c.applicationContext;LyricStore.init(app)}
    fun debug()="Lyrics: $activeStatus | embedded ${embeddedHits.get()} | cache ${hits.get()} | HTTP ${requests.get()} | last ${lastLatency} ms"
    fun resetDiagnostics(){hits.set(0);requests.set(0);embeddedHits.set(0);lastLatency=0}
    private fun norm(s:String)=java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
    private fun fingerprint(t:Track):String?{
        if(t.title.isBlank()||t.artist.isBlank()||t.duration<=0)return null
        // Preserve remix/live/explicit/sped-up qualifiers. Do not equate different recordings.
        val album=norm(t.album);val raw=listOf(norm(t.title),norm(t.artist),album,t.duration.toString()).joinToString("\u0000")
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    // Called only on the existing completed-file metadata worker; never from an audio read callback.
    fun inspect(t:Track,path:String){
        if(t.account!=Telegram.accountId)return
        val old=LyricStore.embedded(t)
        if(old!=null&&old.status!="UNKNOWN")return
        val started=SystemClock.elapsedRealtime()
        val r=EmbeddedLyrics.scan(File(path))
        acceptEmbedded(t,r,"complete")
        Diagnostics.event("Lyrics: complete metadata ${SystemClock.elapsedRealtime()-started} ms")
    }
    fun acceptEmbedded(t:Track,r:EmbeddedLyrics.Result,origin:String){
        if(t.account!=Telegram.accountId)return
        val old=LyricStore.embedded(t)
        if(old?.status=="PRESENT"&&r.state!="PRESENT")return
        if(old?.status=="ABSENT"&&r.state=="UNKNOWN")return
        LyricStore.putEmbedded(t,r)
        if(r.state=="PRESENT")embeddedHits.incrementAndGet()
        Diagnostics.event("Lyrics: embedded ${r.state.lowercase()} / $origin")
        changed();kick()
    }
    fun safety(key:String?,ready:Boolean,background:Boolean){
        current=key;allowCurrent=key!=null&&ready;allowNext=key!=null&&background
        if(key==null){queue=emptyList();activeStatus="idle"}
    }
    fun plan(tracks:List<Track>){
        val keys=tracks.map{it.key};val now=SystemClock.elapsedRealtime()
        if(queue!=keys){queue=keys;lastPlan=0}
        if(now-lastPlan>=2500||lastPlan==0L){lastPlan=now;kick()}
    }
    fun show(key:String?){visible=key;if(manual!=key)manual=null;changed();kick()}
    fun fetch(key:String){manual=key;changed();kick()}
    fun settingsChanged(){changed();kick()}
    fun setOffset(key:String,delta:Long,reset:Boolean=false){
        worker.execute{Library.track(key)?.let{t->LyricStore.offset(t,if(reset)0 else LyricStore.offset(t)+delta);changed()}}
    }
    fun clearRemote(){val a=Telegram.accountId;worker.execute{if(a!=0L&&a==Telegram.accountId){LyricStore.clear(a);attempts.clear();changed()}}}
    fun snapshot(key:String):LyricUi{
        val t=Library.track(key)?:return LyricUi(status="Track not available")
        val offset=LyricStore.offset(t)
        // The existing library field is honored if populated by an earlier tagger.
        if(t.lyrics.isNotBlank())return LyricUi("Embedded",LyricText.parse(t.lyrics),"",offset)
        val local=LyricStore.embedded(t)
        if(local?.status=="PRESENT"){
            val parsed=LyricText.parse(local.raw)
            return LyricUi("Embedded",parsed.takeIf{it.lines.isNotEmpty()},"Embedded lyrics could not be decoded",offset)
        }
        if(local==null)return LyricUi(status="Waiting for audio metadata…",offset=offset)
        if(local.status!="ABSENT")return LyricUi(status="This metadata could not be verified; online lookup skipped.",offset=offset)
        val fp=fingerprint(t)?:return LyricUi(status="Accurate title, artist and duration are required.",offset=offset)
        val remote=LyricStore.remote(t.account,fp)
        if(remote?.status=="FOUND"){
            val parsed=LyricText.parse(remote.raw)
            return LyricUi(remote.source,parsed.takeIf{it.lines.isNotEmpty()},"Lyrics unavailable",offset,true)
        }
        val state=when{
            mode()==0->"Online lyrics are disabled."
            activeStatus=="personal cache"&&visible==key->"Checking personal lyrics cache…"
            activeStatus=="fetching"&&visible==key->"Searching for lyrics…"
            remote?.status=="MISS"&&remote.expires>System.currentTimeMillis()->"No matching lyrics found."
            remote?.status=="RETRY"&&remote.expires>System.currentTimeMillis()->"Provider unavailable. Try again later."
            !allowCurrent->"Waiting until playback is ready…"
            mode()==1->"Search online when you want lyrics."
            else->"Waiting for a permitted network…"
        }
        return LyricUi(status=state,offset=offset,canFetch=mode()!=0)
    }
    private fun wifi():Boolean{
        val cm=app.getSystemService(ConnectivityManager::class.java)?:return false
        val caps=cm.getNetworkCapabilities(cm.activeNetwork)?:return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)&&caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }
    private fun eligible(t:Track,explicit:Boolean):Boolean{
        if(t.account!=Telegram.accountId||mode()==0)return false
        if(!explicit&&(mode()==1||mode()==2&&!wifi()))return false
        if(mode()==2&&!wifi())return false
        val currentOk=t.key==current&&allowCurrent&&(explicit||mode()>=2)
        val nextOk=allowNext&&mode()>=2&&t.key in queue
        return currentOk||nextOk
    }
    private fun kick(){
        if(!running.compareAndSet(false,true))return
        worker.execute{
            try{work()}catch(_:Exception){activeStatus="pending"}
            finally{running.set(false)}
        }
    }
    private fun work(){
        if(mode()==0){activeStatus="embedded only";return}
        val a=Telegram.accountId;if(a==0L||(!allowCurrent&&!allowNext)){activeStatus="waiting for playback";return}
        val target=(listOfNotNull(manual,visible,current)+queue).distinct()
        val now=SystemClock.elapsedRealtime()
        for(key in target){
            if(a!=Telegram.accountId)return
            val explicit=manual==key
            if(!explicit&&(attempts[key]?:0)>now)continue
            val t=Library.track(key)?:continue
            if(!eligible(t,explicit))continue
            if(PersonalStore.current(a).podcast(t)&&!explicit)continue
            val local=LyricStore.embedded(t)
            if(t.lyrics.isNotBlank()||local?.status=="PRESENT"){
                if(explicit){manual=null;changed()};attempts[key]=now+60000;continue
            }
            if(local?.status!="ABSENT"){
                attempts[key]=now+5000;continue
            }
            val fp=fingerprint(t)?:continue
            val checkKey="$a/$fp"
            val old=LyricStore.remote(a,fp)
            if(!explicit&&old!=null&&((old.status=="FOUND"&&(old.quality==2||!LyricsCloud.enabled()||(cloudChecks[checkKey]?:0)>now))||(old.status!="FOUND"&&old.expires>System.currentTimeMillis()&&(!LyricsCloud.enabled()||(cloudChecks[checkKey]?:0)>now)))){
                hits.incrementAndGet();attempts[key]=now+60000;continue
            }
            // The account cache is tried before a provider, but never before verified embedded tags.
            if(LyricsCloud.enabled()&&(old?.status!="FOUND"||!explicit&&(old?.quality?:0)<2)&&(explicit||(cloudChecks[checkKey]?:0)<=now)){
                activeStatus="personal cache";changed()
                val cloudResult=runCatching{LyricsCloud.lookup(a,fp){eligible(t,explicit)}}
                cloudChecks[checkKey]=now+if(cloudResult.isSuccess)900000L else 120000L
                if(a!=Telegram.accountId)return
                val restored=LyricStore.remote(a,fp)
                if(restored?.status=="FOUND"){
                    hits.incrementAndGet();attempts[key]=now+60000
                    if(explicit&&manual==key)manual=null
                    activeStatus="idle";changed();return
                }
                if(!eligible(t,explicit)){activeStatus="idle";changed();return}
            }
            if(!explicit&&old!=null&&old.status!="FOUND"&&old.expires>System.currentTimeMillis()){attempts[key]=now+60000;activeStatus="idle";changed();continue}
            activeStatus="fetching";changed()
            val started=SystemClock.elapsedRealtime()
            val result=lookup(t){eligible(t,explicit)}
            lastLatency=SystemClock.elapsedRealtime()-started
            if(a!=Telegram.accountId)return
            if(eligible(t,explicit)){
                if(result!=null){
                    if(old?.status!="FOUND"||result.status=="FOUND"&&result.quality>=(old?.quality?:-1)) {
                        LyricStore.putRemote(a,fp,result)
                        if(result.status=="FOUND"&&LyricsCloud.enabled())PersonalSync.request()
                    }
                    Diagnostics.event("Lyrics: ${result.source.ifBlank{"providers"}} ${result.status.lowercase()} / ${lastLatency} ms")
                }
                if(explicit&&manual==key)manual=null
            }
            attempts[key]=SystemClock.elapsedRealtime()+5000;activeStatus="idle";changed();return // one song per planner tick
        }
        activeStatus="idle"
        if(attempts.size>200){attempts.keys.retainAll(target.toSet())}
        if(cloudChecks.size>2000)cloudChecks.entries.removeAll{it.value<now}
    }
    private class HttpError(val code:Int):IOException("HTTP $code")
    private fun enc(v:String)=URLEncoder.encode(v,"UTF-8")
    private fun query(base:String,params:Map<String,String>)=base+"?"+params.entries.joinToString("&"){enc(it.key)+"="+enc(it.value)}
    private fun http(url:String,still:()->Boolean):String{
        if(!still())throw IOException("Paused")
        val parsed=URL(url);val host=parsed.host
        if((cooldown[host]?:0)>SystemClock.elapsedRealtime())throw IOException("Rate limited")
        val c=parsed.openConnection() as HttpURLConnection
        try{
            c.connectTimeout=5000;c.readTimeout=5000;c.instanceFollowRedirects=false
            c.setRequestProperty("User-Agent","Replay/${BuildConfig.VERSION_NAME} (https://github.com/stranno/Replay)")
            c.setRequestProperty("Accept","application/json")
            requests.incrementAndGet()
            val status=c.responseCode
            if(status==429){
                val seconds=c.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(5,3600)?:60
                cooldown[host]=SystemClock.elapsedRealtime()+seconds*1000
            }
            if(status !in 200..299)throw HttpError(status)
            val limit=2*1024*1024;val out=ByteArrayOutputStream()
            c.inputStream.use{input->val buf=ByteArray(8192);while(true){
                if(!still())throw IOException("Paused")
                val n=input.read(buf);if(n<0)break;if(out.size()+n>limit)throw IOException("Lyrics response too large");out.write(buf,0,n)
            }}
            return out.toString("UTF-8")
        }finally{c.disconnect()}
    }
    private fun candidate(t:Track,source:String,raw:String?):LyricRecord?{
        if(raw.isNullOrBlank()||raw.length>LyricText.MAX_CHARS)return null
        val parsed=LyricText.parse(raw)
        if(parsed.lines.isEmpty())return null
        if(parsed.precision>0&&parsed.lines.last().start>t.duration*1000L+5000)return null
        return LyricRecord("FOUND",source,raw,parsed.precision,Long.MAX_VALUE)
    }
    private fun jsonText(o:JSONObject,key:String)=if(o.isNull(key))null else o.optString(key).takeIf{it.isNotBlank()}
    private fun better(t:Track,still:()->Boolean):LyricRecord?{
        val url=query("https://api.betterlyrics.org/getLyrics",mapOf("s" to t.title,"a" to t.artist,"al" to t.album,"d" to t.duration.toString()))
        val o=JSONObject(http(url,still))
        if(o.has("score")&&o.optDouble("score",0.0)<0.85)return null
        return candidate(t,"Better Lyrics",jsonText(o,"ttml"))
    }
    private fun lrclib(t:Track,still:()->Boolean):LyricRecord?{
        val params=linkedMapOf("track_name" to t.title,"artist_name" to t.artist)
        if(t.album.isNotBlank())params["album_name"]=t.album
        val arr=JSONArray(http(query("https://lrclib.net/api/search",params),still))
        val matches=(0 until arr.length()).mapNotNull{arr.optJSONObject(it)}.filter{
            norm(it.optString("trackName"))==norm(t.title)&&norm(it.optString("artistName"))==norm(t.artist)&&
                abs(it.optDouble("duration",-1000.0)-t.duration)<=2.5
        }.sortedWith(compareBy<JSONObject>{if(t.album.isNotBlank()&&norm(it.optString("albumName"))==norm(t.album))0 else 1}.thenBy{abs(it.optDouble("duration",-1000.0)-t.duration)})
        var best:LyricRecord?=null
        for(o in matches.take(6)){
            if(o.optBoolean("instrumental"))continue
            val r=candidate(t,"LRCLIB",jsonText(o,"syncedLyrics"))?:candidate(t,"LRCLIB",jsonText(o,"plainLyrics"))
            if(r!=null&&(best==null||r.quality>best.quality))best=r
        }
        return best
    }
    private fun lyrically(t:Track,still:()->Boolean):LyricRecord?{
        // Public iTunes catalogue search, then the documented public lyrics endpoint.
        // No Apple Music account token, private API, or subscription bypass.
        val country=Locale.getDefault().country.takeIf{it.length==2}?:"US"
        val search=JSONObject(http(query("https://itunes.apple.com/search",mapOf("term" to "${t.artist} ${t.title}","entity" to "song","limit" to "15","country" to country)),still)).optJSONArray("results")?:return null
        val m=(0 until search.length()).mapNotNull{search.optJSONObject(it)}.filter{
            norm(it.optString("trackName"))==norm(t.title)&&norm(it.optString("artistName"))==norm(t.artist)&&
                abs(it.optLong("trackTimeMillis",-1000000)-t.duration*1000L)<=2500L
        }.minByOrNull{(if(t.album.isNotBlank()&&norm(it.optString("collectionName"))==norm(t.album))0L else 10000L)+abs(it.optLong("trackTimeMillis")-t.duration*1000L)}?:return null
        val id=m.optLong("trackId",0);if(id<=0)return null
        val o=JSONObject(http(query("https://lyrics.paxsenix.org/apple-music/lyrics",mapOf("id" to id.toString())),still))
        return listOf("ttml","elrc","elrcMultiPerson","lrc","plain").mapNotNull{candidate(t,"Lyrically",jsonText(o,it))}.maxByOrNull{it.quality}
    }
    private fun lookup(t:Track,still:()->Boolean):LyricRecord?{
        var best:LyricRecord?=null;var transient=false
        val providers=mutableListOf<(Track,()->Boolean)->LyricRecord?>(::better)
        if(third())providers.add(::lyrically)
        providers.add(::lrclib)
        for(p in providers){
            if(!still())return best
            try{
                val r=p(t,still);if(r!=null&&(best==null||r.quality>best.quality))best=r
                if(best?.quality==2)return best
            }catch(e:HttpError){if(e.code !in listOf(401,403,404,422))transient=true}
            catch(_:Exception){transient=true}
        }
        if(!still())return best
        return best?:LyricRecord(if(transient)"RETRY" else "MISS","","",0,System.currentTimeMillis()+(if(transient)900000L else 86400000L))
    }
}
