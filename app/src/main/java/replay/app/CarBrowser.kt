package replay.app

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import org.drinkless.tdlib.TdApi
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Local-only car browsing independent of the Activity and playback/download planner. */
@UnstableApi
internal class CarBrowser(private val context:Context) {
    companion object {
        const val AUTO="com.google.android.projection.gearhead"
        private const val BROWSABLE_STYLE="android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        private const val PLAYABLE_STYLE="android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        private const val SINGLE_STYLE="android.media.browse.CONTENT_STYLE_SINGLE_ITEM_HINT"
        private const val GROUP_TITLE="android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT"
        private const val ROOT_LIMIT="androidx.media.MediaBrowserCompat.Extras.KEY_ROOT_CHILDREN_LIMIT"
        private const val LIST=1
        private const val GRID=2
        fun trace(message:String){Log.i("ReplayAuto",message);Diagnostics.event("Media browser: $message")}
    }
    private val worker=ThreadPoolExecutor(1,1,15L,TimeUnit.SECONDS,ArrayBlockingQueue(24)).apply{allowCoreThreadTimeOut(true)}
    @Volatile private var closed=false
    @Volatile private var restorePending=true
    private val revision=AtomicLong()
    private val invalidation:()->Unit={revision.incrementAndGet();Unit}
    private data class Snapshot(val model:CarLibrary,val revision:Long,val sourceKeys:Set<SourceKey>)
    private var projection:Snapshot?=null
    private data class SearchCache(val model:CarLibrary,val view:PersonalView,val query:String,val at:Long,val items:List<MediaItem>)
    private var searchCache:SearchCache?=null
    init{Indexer.observe(invalidation)}
    fun verifiedAuto(controller:MediaSession.ControllerInfo)=CarArtworkProvider.verifiedAuto(context,controller.packageName,controller.uid)
    fun allowed(controller:MediaSession.ControllerInfo)=
        (controller.packageName==context.packageName&&controller.uid==Process.myUid())||controller.isTrusted||verifiedAuto(controller)

    fun restore(){
        val startup=java.util.concurrent.Executors.newSingleThreadExecutor()
        startup.execute {
            try {
                val restored=Telegram.restoreStored(context)
                trace(if(restored)"Telegram session requested" else "No saved Telegram session; open Replay on phone")
            }catch(e:Throwable){trace("Telegram restore failed: ${e.javaClass.simpleName}")}
            finally{restorePending=false}
        }
        startup.shutdown()
    }
    private fun account():Long {
        val until=SystemClock.elapsedRealtime()+4000
        while(!closed){
            val a=Telegram.accountId
            if(a!=0L&&Telegram.isReady())return a
            val auth=Telegram.auth
            if((!Telegram.hasClient()&&!restorePending)||Telegram.authError!=null||
                (auth!=null&&auth !is TdApi.AuthorizationStateWaitTdlibParameters&&auth !is TdApi.AuthorizationStateReady))return 0
            if(SystemClock.elapsedRealtime()>=until)return 0
            Thread.sleep(50)
        }
        return 0
    }
    private fun accountError():Int {
        val auth=Telegram.auth
        return if((!Telegram.hasClient()&&!restorePending)||
            (auth!=null&&auth !is TdApi.AuthorizationStateWaitTdlibParameters&&auth !is TdApi.AuthorizationStateReady))
            SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED else SessionError.ERROR_INVALID_STATE
    }
    private fun <T> submit(action:()->T):ListenableFuture<T> {
        val result=SettableFuture.create<T>()
        try{worker.execute{
            if(result.isCancelled)return@execute
            try{check(!closed);result.set(action())}
            catch(e:Exception){trace("Request failed: ${e.javaClass.simpleName}");result.setException(e)}
        }}catch(e:java.util.concurrent.RejectedExecutionException){result.setException(e)}
        return result
    }
    private fun <T:Any> query(action:()->LibraryResult<T>):ListenableFuture<LibraryResult<T>> =
        Futures.catching(submit(action),Exception::class.java,{LibraryResult.ofError<T>(SessionError.ERROR_IO)},context.mainExecutorCompat())
    private fun model(a:Long):CarLibrary {
        val at=revision.get()
        val saver=RecordingCatalog.saver()
        val titleOnly=Library.prefs().getBoolean("albumsByTitle",false)
        val sources=Library.sources(a)
        val keys=sources.mapTo(hashSetOf()){it.key}
        projection?.let{if(it.model.account==a&&it.revision==at&&it.model.catalog.saver==saver&&it.model.titleOnly==titleOnly&&it.sourceKeys==keys)return it.model}
        val start=SystemClock.elapsedRealtime()
        val m=CarLibrary(a,RecordingCatalog(Library.tracks(a),saver),sources,titleOnly)
        projection=Snapshot(m,at,keys);searchCache=null
        trace("Projection: ${m.tracks.size} recordings / ${SystemClock.elapsedRealtime()-start} ms")
        return m
    }
    private fun stillCurrent(m:CarLibrary)=!closed&&m.account==Telegram.accountId&&Telegram.isReady()&&
        m.catalog.saver==RecordingCatalog.saver()&&m.titleOnly==Library.prefs().getBoolean("albumsByTitle",false)&&
        m.sources.map{it.key}.toSet()==Library.sources(m.account).map{it.key}.toSet()
    private fun icon(res:Int)=Uri.parse("android.resource://${context.packageName}/${context.resources.getResourceTypeName(res)}/${context.resources.getResourceEntryName(res)}")
    private fun folder(id:String,title:String,art:Uri?=null,sub:String="",style:Int=LIST,childStyle:Int=LIST,group:String=""):MediaItem =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(MediaMetadata.Builder().setTitle(title.take(160))
            .setSubtitle(sub.take(120)).setIsBrowsable(true).setIsPlayable(false).apply{
                if(art!=null)setArtworkUri(art)
                setExtras(Bundle().apply{
                    putInt(SINGLE_STYLE,style);putInt(BROWSABLE_STYLE,childStyle);putInt(PLAYABLE_STYLE,LIST)
                    if(group.isNotEmpty())putString(GROUP_TITLE,group)
                })
            }.build()).build()
    private fun node(id:String,title:String,res:Int,style:Int=LIST,childStyle:Int=LIST)=folder(id,title,icon(res),style=style,childStyle=childStyle)
    // Use the regular list renderer for icon-only rows as well as direct-play actions.
    // The host's category renderer can visibly blur these same vectors; row assets
    // carry their own optical margins instead, while the top-level tabs stay unpadded.
    private fun category(id:String,title:String,res:Int,childStyle:Int=LIST)=node(id,title,res,LIST,childStyle)
    private fun start(id:String,title:String,res:Int,group:String=""):MediaItem =
        MediaItem.Builder().setMediaId("start/$id").setMediaMetadata(MediaMetadata.Builder().setTitle(title)
            .setIsBrowsable(false).setIsPlayable(true).setArtworkUri(icon(res))
            .setExtras(Bundle().apply{putInt(SINGLE_STYLE,LIST);if(group.isNotEmpty())putString(GROUP_TITLE,group)}).build()).build()
    private fun song(t:Track,base:String,header:String=""):MediaItem =
        MediaItem.Builder().setMediaId(CarPolicy.playId(base,t.key))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(t.title.take(160)).setArtist(t.artist.take(120))
                .setSubtitle(t.artist.take(120)).setAlbumTitle(t.album.take(160)).setIsPlayable(true).setIsBrowsable(false)
                .setArtworkUri(CarArtworkProvider.uri(t)?:icon(R.drawable.car_browse_song_placeholder))
                .setExtras(Bundle().apply{putInt(SINGLE_STYLE,LIST);if(header.isNotEmpty())putString(GROUP_TITLE,header)}).build()).build()
    private fun playable(t:Track)=t.item(false).let{item->
        item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(CarArtworkProvider.uri(t)).build()).build()
    }
    fun root(params:LibraryParams?):MediaItem{
        val limit=(params?.extras?.getInt(ROOT_LIMIT,4)?:4).coerceIn(1,4)
        return folder(if(limit==4)"root" else "root/$limit","Replay")
    }
    fun rootParams()=LibraryParams.Builder().setExtras(Bundle().apply{
        putInt(BROWSABLE_STYLE,LIST);putInt(PLAYABLE_STYLE,LIST)
        putBoolean("android.media.browse.SEARCH_SUPPORTED",true)
    }).build()
    private fun roots(compact:Boolean=false)=listOf(
        node("home","Home",if(compact)R.drawable.car_browse_row_home else R.drawable.car_browse_home),
        node("library","Library",if(compact)R.drawable.car_browse_row_library else R.drawable.car_browse_library),
        node("playlists","Playlists",if(compact)R.drawable.car_browse_row_playlist else R.drawable.car_browse_playlist),
        node("podcasts","Podcasts",if(compact)R.drawable.car_browse_row_podcast else R.drawable.car_browse_podcast))
    private fun rootChildren(id:String):List<MediaItem>?{
        if(id=="root")return roots()
        val limit=id.removePrefix("root/").toIntOrNull()?:return null
        return if(id.startsWith("root/")&&limit in 1..3)
            listOf(node("home/compact/$limit","Home",R.drawable.car_browse_home))+roots().drop(1).take(limit-1)else null
    }
    private fun home(m:CarLibrary,v:PersonalView):List<MediaItem> = buildList{
        if(savedQueue(m.account)!=null||m.rows("recent",v).orEmpty().isNotEmpty())add(start("continue","Continue listening",R.drawable.car_browse_quick_play,"Quick play"))
        if(m.rows("music",v).orEmpty().isNotEmpty())add(start("smart","Smart shuffle",R.drawable.car_browse_quick_shuffle,"Quick play"))
        add(folder("favorites","Favorites",icon(R.drawable.car_browse_row_heart),style=LIST,group="Your music"))
        add(folder("recent","Recently played",icon(R.drawable.car_browse_row_history),style=LIST,group="Your music"))
        add(folder("recent-albums","Recent albums",icon(R.drawable.car_browse_row_album),style=LIST,childStyle=GRID,group="Your music"))
    }
    private fun categoryFolders(id:String,m:CarLibrary,v:PersonalView):List<MediaItem>?=when(id){
        "home"->home(m,v)
        "home/compact/1","home/compact/2","home/compact/3"->home(m,v)+roots(compact=true).drop(id.substringAfterLast('/').toInt())
        "library"->listOf(category("albums","Albums",R.drawable.car_browse_row_album,GRID),
            category("artists","Artists",R.drawable.car_browse_row_artist),category("genres","Genres",R.drawable.car_browse_row_genre),
            category("all","All songs",R.drawable.car_browse_row_music),category("sources","Sources",R.drawable.car_browse_row_folder))
        "playlists"->listOf(category("saved","Personal playlists",R.drawable.car_browse_row_playlist),category("topics","Telegram topics",R.drawable.car_browse_row_folder),category("favorites","Favorites",R.drawable.car_browse_row_heart))
        "podcasts"->listOf(category("podcast-recent","Continue episodes",R.drawable.car_browse_row_history),category("episodes","All episodes",R.drawable.car_browse_row_podcast),category("podcast-favorites","Favorite episodes",R.drawable.car_browse_row_heart))
        else->null
    }
    private data class Node(val base:String,val start:Int=0,val end:Int?=null)
    private fun parse(id:String):Node? {
        if(id.length>160)return null
        if(!id.startsWith("range/"))return Node(id)
        val p=id.split('/',limit=4)
        val start=p.getOrNull(1)?.toIntOrNull()?:return null
        val end=p.getOrNull(2)?.toIntOrNull()?:return null
        val base=p.getOrNull(3)?:return null
        return if(start>=0&&end>start&&!base.startsWith("range/"))Node(base,start,end)else null
    }
    private fun groupItem(g:CarLibrary.Group,style:Int=LIST,header:String=""):MediaItem {
        val artwork=g.artwork?.let{CarArtworkProvider.uri(it)}
        val fallback=when(g.id.substringBefore('/')){
            "album"->if(style==GRID)R.drawable.car_browse_album_placeholder else R.drawable.car_browse_row_album
            "artist"->R.drawable.car_browse_row_artist
            "genre"->R.drawable.car_browse_row_genre
            "playlist"->R.drawable.car_browse_row_playlist
            else->R.drawable.car_browse_row_folder
        }
        return folder(g.id,g.title,artwork?:icon(fallback),
            (listOf(g.subtitle,"${g.rows.size} tracks").filter{it.isNotBlank()}).joinToString(" · "),style=style,group=header)
    }
    private fun children(m:CarLibrary,id:String):List<MediaItem>?{
        val n=parse(id)?:return null
        val v=m.view()
        if(n.end==null)categoryFolders(n.base,m,v)?.let{return it}
        val groups=m.groups(n.base,v)
        val rows=if(groups==null)m.rows(n.base,v)?:return null else emptyList()
        val count=groups?.size?:rows.size
        val end=minOf(n.end?:count,count)
        if(n.start>=end)return emptyList()
        val ranges=BrowseRanges.children(n.start,end)
        if(ranges.isNotEmpty())return ranges.map{category("range/${it.start}/${it.end}/${n.base}","${it.start+1}–${it.end}",R.drawable.car_browse_row_folder)}
        return if(groups!=null)groups.subList(n.start,end).map{groupItem(it,if(n.base=="albums"||n.base=="recent-albums")GRID else LIST)}
        else rows.subList(n.start,end).map{song(it,n.base)}
    }
    private fun previewRow(m: CarLibrary, rows: List<MediaItem>, sample: Pair<String, Long>): List<MediaItem> {
        val (key, position) = sample
        if (key !in m.byKey) return rows
        val line = runCatching {
            val snapshot = Lyrics.snapshot(key)
            snapshot.lyrics?.preview((position + snapshot.offset).coerceAtLeast(0))
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return rows
        return rows.map { row ->
            if (row.mediaId != "recent") row else {
                val metadata = row.mediaMetadata.buildUpon().setSubtitle("♪ $line").build()
                row.buildUpon().setMediaMetadata(metadata).build()
            }
        }
    }

    fun getChildren(parent:String,params:LibraryParams?,preview:Pair<String,Long>?=null):ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        rootChildren(parent)?.let{trace("Root children: ${it.size}");return Futures.immediateFuture(LibraryResult.ofItemList(it,params))}
        return query{
            val a=account()
            if(a==0L)LibraryResult.ofError(accountError())else {
                val started=SystemClock.elapsedRealtime()
                val m=model(a)
                val items=children(m,parent)?.let { rows ->
                    if (preview == null) rows else previewRow(m, rows, preview)
                }
                if(items==null||!stillCurrent(m))LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                else{trace("Children returned: ${items.size} / ${SystemClock.elapsedRealtime()-started} ms");LibraryResult.ofItemList(items,params)}
            }
        }
    }
    fun getItem(id:String):ListenableFuture<LibraryResult<MediaItem>> {
        rootChildren(id)?.let{return Futures.immediateFuture(LibraryResult.ofItem(folder(id,"Replay"),null))}
        roots().find{it.mediaId==id}?.let{return Futures.immediateFuture(LibraryResult.ofItem(it,null))}
        if(id in listOf("home/compact/1","home/compact/2","home/compact/3"))return Futures.immediateFuture(LibraryResult.ofItem(node(id,"Home",R.drawable.car_browse_home),null))
        return query{
            val a=account()
            if(a==0L)LibraryResult.ofError(accountError())else{
                val m=model(a);val v=m.view();val sel=CarPolicy.selection(id)
                val n=parse(id)
                val item=when{
                    sel!=null->trackSelection(m,sel,v)?.let{song(it,sel.group)}
                    id.startsWith("start/")->home(m,v).find{it.mediaId==id}
                    n?.end!=null->if(m.rows(n.base,v)!=null||m.groups(n.base,v)!=null)category(id,"${n.start+1}–${n.end}",R.drawable.car_browse_row_folder)else null
                    else-> m.find(id,v)?.let{groupItem(it)} ?:
                        (home(m,v)+roots().flatMap{categoryFolders(it.mediaId,m,v).orEmpty()}).find{it.mediaId==id} ?:
                        Library.track(id)?.let{playable(it)}
                }
                if(item==null||!stillCurrent(m))LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)else LibraryResult.ofItem(item,null)
            }
        }
    }
    private fun trackSelection(m:CarLibrary,sel:CarPolicy.Selection,v:PersonalView):Track? {
        val t=m.byKey[m.catalog.representative(sel.key)]?:return null
        if(t.account!=m.account)return null
        return t.takeIf{sel.group=="single"||m.rows(sel.group,v)?.any{it.key==t.key}==true}
    }
    fun searchItems(query:String):ListenableFuture<List<MediaItem>> = submit{
        require(query.length<=CarPolicy.MAX_QUERY)
        val a=account();require(a!=0L)
        val m=model(a);val v=m.view()
        val now=SystemClock.elapsedRealtime()
        val normalized=CarPolicy.normalize(query)
        searchCache?.takeIf{it.model===m&&it.view===v&&it.query==normalized&&now-it.at<10000L}?.let{
            require(stillCurrent(m));return@submit it.items
        }
        val list=m.search(query,v).let{matches->
            val groups=matches.mapNotNull{it.group}.groupBy{it.id.substringBefore('/')}
            val headers=mapOf("album" to "Albums","artist" to "Artists","genre" to "Genres","playlist" to "Playlists","topic" to "Telegram topics")
            groups.flatMap{(kind,values)->values.map{groupItem(it,header=headers[kind]?:"Collections")}}+
                matches.mapNotNull{it.track}.map{song(it,"single","Songs")}
        }
        require(stillCurrent(m));searchCache=SearchCache(m,v,normalized,now,list)
        trace("Search results: ${list.size}");list
    }
    data class QueuePlan(val items:List<MediaItem>,val index:Int,val position:Long,val smart:Boolean,val account:Long,val restoredShuffle:Boolean?=null)
    fun isContextual(item:MediaItem)=item.mediaId.startsWith("car|")||item.mediaId.startsWith("start/")||
        item.requestMetadata.searchQuery!=null||(item.mediaId.isBlank()&&(item.mediaMetadata.title!=null||item.mediaMetadata.artist!=null||item.mediaMetadata.albumTitle!=null))
    fun addItems(items:List<MediaItem>):ListenableFuture<List<MediaItem>> = submit{
        require(items.size<=CarPolicy.MAX_QUEUE&&!Downloads.isClearing)
        val a=account();require(a!=0L)
        val m=model(a);val v=m.view()
        val resolved=items.map{item->
            val select=CarPolicy.selection(item.mediaId)
            val t=if(select!=null)trackSelection(m,select,v)else Library.track(item.mediaId)
            playable(requireNotNull(t))
        }
        require(stillCurrent(m)&&!Downloads.isClearing)
        resolved
    }
    private fun voice(m:CarLibrary,v:PersonalView,item:MediaItem):Pair<String,Track?>?{
        val requested=item.requestMetadata.searchQuery.orEmpty().take(CarPolicy.MAX_QUERY)
        val md=item.mediaMetadata
        val title=md.title?.toString().orEmpty();val artist=md.artist?.toString().orEmpty();val album=md.albumTitle?.toString().orEmpty()
        if(requested.isBlank()&&title.isBlank()&&artist.isBlank()&&album.isBlank())return (if(m.rows("recent",v).orEmpty().isNotEmpty())"recent" else "smart") to null
        val q=CarPolicy.normalize(requested.ifBlank{listOf(title,artist,album).joinToString(" ")})
        if(q in listOf("favorites","my favorites","favoritos","mis favoritos","canciones favoritas"))return "favorites" to null
        if(q in listOf("shuffle","smart shuffle","aleatorio","musica aleatoria"))return "smart" to null
        if(q in listOf("podcasts","podcast","episodios"))return (if(m.rows("podcast-recent",v).orEmpty().isNotEmpty())"podcast-recent" else "episodes") to null
        if(q in listOf("recent","recently played","recientes","continuar escuchando"))return "recent" to null
        val structured=if(title.isNotBlank()||artist.isNotBlank()||album.isNotBlank())m.tracks.filter{
            (title.isBlank()||CarPolicy.normalize(it.title)==CarPolicy.normalize(title))&&
            (artist.isBlank()||CarPolicy.normalize(it.artist)==CarPolicy.normalize(artist)||CarPolicy.normalize(it.albumCredit)==CarPolicy.normalize(artist))&&
            (album.isBlank()||CarPolicy.normalize(it.album)==CarPolicy.normalize(album))
        }else emptyList()
        if(structured.isNotEmpty()&&title.isNotBlank())return "single" to structured.first()
        if(album.isNotBlank())m.groups("albums",v)?.firstOrNull{CarPolicy.normalize(it.title)==CarPolicy.normalize(album)&&(artist.isBlank()||it.rows.any{t->t in structured})}?.let{return it.id to null}
        if(artist.isNotBlank()&&title.isBlank()&&album.isBlank())m.groups("artists",v)?.firstOrNull{CarPolicy.normalize(it.title)==CarPolicy.normalize(artist)}?.let{return it.id to null}
        val result=m.search(q,v).firstOrNull()?:return null
        return if(result.group!=null)result.group.id to null else "single" to result.track
    }
    private fun savedQueue(account:Long)=runCatching{
        val json=context.getSharedPreferences("replay-queue-$account",Context.MODE_PRIVATE).getString("saved",null)?:return@runCatching null
        if(json.length>300000)return@runCatching null
        org.json.JSONObject(json)
    }.getOrNull()
    private fun restore(m:CarLibrary):QueuePlan? {
        val data=savedQueue(m.account)?:return null
        return runCatching{
            val keys=data.getJSONArray("keys")
            require(keys.length() in 1..2000)
            val index=data.getInt("index").coerceIn(0,keys.length()-1)
            val oldKey=keys.getString(index)
            val current=m.catalog.representative(oldKey)
            val selected=m.byKey[current]?:return null
            val rows=(0 until keys.length()).mapNotNull{m.byKey[m.catalog.representative(keys.getString(it))]}.distinctBy{it.key}
            val target=rows.indexOfFirst{it.key==selected.key};require(target>=0)
            val begin=CarPolicy.queueStart(rows.size,target)
            val items=rows.subList(begin,minOf(begin+CarPolicy.MAX_QUEUE,rows.size)).map(::playable)
            val saved=data.optLong("pos").coerceIn(0L,604800000L)
            val pos=if(selected.duration>0)saved.coerceAtMost((selected.duration*1000L-1000L).coerceAtLeast(0L))else saved
            QueuePlan(items,target-begin,pos,false,m.account,data.optBoolean("shuffle"))
        }.getOrNull()
    }
    fun queue(item:MediaItem,position:Long):ListenableFuture<QueuePlan> = submit{
        check(!Downloads.isClearing)
        val a=account();require(a!=0L)
        val m=model(a);val v=m.view();val sel=CarPolicy.selection(item.mediaId)
        if(item.mediaId=="start/continue"){
            val restored=restore(m)
            if(restored!=null){
                require(stillCurrent(m)&&!Downloads.isClearing)
                trace("Saved queue resumed: ${restored.items.size} / index ${restored.index}")
                return@submit restored
            }
        }
        val (group,track)=when{
            sel!=null->sel.group to requireNotNull(trackSelection(m,sel,v))
            item.mediaId.startsWith("start/")->item.mediaId.removePrefix("start/").let{if(it=="continue")"recent" else it}.also{require(it=="recent"||it=="smart")} to null
            item.requestMetadata.searchQuery!=null||item.mediaId.isBlank()->requireNotNull(voice(m,v,item))
            else->throw IllegalArgumentException("Invalid car selection")
        }
        selectionQueue(m,v,group,track,position)
    }
    class EmptySelection:IllegalArgumentException("No available tracks")
    data class WidgetQueuePlan(val plan:QueuePlan,val sources:Set<SourceKey>,val saver:Boolean,val titleOnly:Boolean)
    fun widgetQueue(group:String,expectedAccount:Long):ListenableFuture<WidgetQueuePlan> = submit{
        require(WidgetPolicy.builtin(group)||WidgetPolicy.validPreset(group,expectedAccount))
        check(!Downloads.isClearing)
        val a=account();require(WidgetPolicy.accountMatches(expectedAccount,a))
        val m=model(a);val v=m.view()
        val target=when(group){
            "continue"->"recent"
            "podcasts"->if(m.rows("podcast-recent",v).orEmpty().isNotEmpty())"podcast-recent" else "episodes"
            else->group
        }
        val plan=(if(group=="continue")restore(m) else null)?:selectionQueue(m,v,target,null,C.TIME_UNSET)
        require(stillCurrent(m)&&!Downloads.isClearing)
        WidgetQueuePlan(plan,m.sources.map{it.key}.toSet(),m.catalog.saver,m.titleOnly)
    }
    private fun selectionQueue(m:CarLibrary,v:PersonalView,group:String,track:Track?,position:Long):QueuePlan{
        val candidates=if(group=="single")listOf(requireNotNull(track))else requireNotNull(m.rows(group,v))
        if(candidates.isEmpty())throw EmptySelection()
        val smart=group=="smart"
        var rows=candidates
        if(smart){
            val sample=candidates.shuffled().take(CarPolicy.MAX_QUEUE)
            val byKey=sample.associateBy{it.key}
            rows=SmartShuffle.order(sample.map{SmartShuffle.Entry(it.key,it.artist,v.stats[it.key]?.lastPlayed?:0L)},
                sample.first().key,java.util.Random(),System.currentTimeMillis()).mapNotNull(byKey::get)
        }
        val index=if(track==null)0 else rows.indexOfFirst{it.key==track.key}
        require(index in rows.indices)
        val chosen=rows[index]
        val pos=if(position!=C.TIME_UNSET&&position>0)position else if(v.podcast(chosen))CarPolicy.resume(v.positions[chosen.key]?:0,chosen.duration)else 0L
        val start=CarPolicy.queueStart(rows.size,index)
        val entries=rows.subList(start,minOf(start+CarPolicy.MAX_QUEUE,rows.size)).map(::playable)
        require(stillCurrent(m)&&!Downloads.isClearing&&Library.track(chosen.key)!=null)
        trace("Queue: ${entries.size} / index ${index-start} / resume ${pos>0} / smart $smart")
        return QueuePlan(entries,index-start,pos,smart,m.account)
    }
    data class Detail(val key:String,val canonical:String,val aliases:List<String>,val podcast:Boolean)
    fun detail(key:String):ListenableFuture<Detail> = submit{
        val a=account();require(a!=0L)
        val m=model(a);val t=Library.track(key)?:error("Track unavailable")
        require(stillCurrent(m))
        Detail(key,m.catalog.canonical(key),m.catalog.aliases(key),m.view().podcast(m.byKey[m.catalog.representative(key)]?:t))
    }
    fun releaseProjection(){if(!closed)runCatching{worker.execute{projection=null;searchCache=null}}}
    fun close(){closed=true;Indexer.remove(invalidation);worker.shutdown()}
}
