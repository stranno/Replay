package replay.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.catch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

// UI snapshots are owned by the Activity; no TDLib requests from composables.
internal data class NowUi(
    val id:String="", val title:String="", val artist:String="", val track:Track?=null,
    val position:Long=0, val duration:Long=0, val buffered:Long=0, val playing:Boolean=false,
    val buffering:Boolean=false, val shuffle:Boolean=false, val repeat:Int=0,
    val canPlay:Boolean=false, val canPrevious:Boolean=false, val canNext:Boolean=false,
    val canSeek:Boolean=false, val canShuffle:Boolean=false, val canRepeat:Boolean=false,
    val index:Int=-1, val queueSize:Int=0
)
internal data class QueueUi(val index:Int,val id:String,val title:String,val artist:String,val track:Track?)
internal data class ChatChoice(val id:SourceKey,val name:String,val canTopics:Boolean=false)
internal data class SourcePickerUi(
    val selected:Map<SourceKey,String>, val choices:List<ChatChoice>, val loading:Boolean=true,
    val saving:Boolean=false, val error:String="", val mainLimit:Int=100, val archiveLimit:Int=0, val topicChat:ChatChoice?=null
)
internal class ReplayUiState {
    var widgetDestination by mutableStateOf("")
    var tracks by mutableStateOf(emptyList<Track>())
    var aliases by mutableStateOf(emptyMap<String,String>())
    var recordingIds by mutableStateOf(emptyMap<String,String>())
    var variantCounts by mutableStateOf(emptyMap<String,Int>())
    var quality by mutableStateOf("High quality")
    var personal by mutableStateOf(PersonalView())
    var songSort by mutableIntStateOf(0)
    var albumsByTitle by mutableStateOf(false)
    var sources by mutableStateOf(emptyList<Source>())
    var loaded by mutableStateOf(false)
    var status by mutableStateOf("")
    var artRevision by mutableIntStateOf(0)
    var now by mutableStateOf(NowUi())
    var queue by mutableStateOf(emptyList<QueueUi>())
    var queueEditable by mutableStateOf(false)
    var picker by mutableStateOf<SourcePickerUi?>(null)
    var theme by mutableStateOf("system")
    var dynamic by mutableStateOf(false)
}
internal interface ReplayActions {
    fun play(rows:List<Track>,index:Int,shuffle:Boolean=false)
    fun transport(action:String)
    fun seek(id:String,position:Long)
    fun showQueue(visible:Boolean)
    fun jumpQueue(index:Int,id:String)
    fun editQueue(index:Int,id:String,action:String)
    fun openSources()
    fun loadChats(archived:Boolean)
    fun searchChats(query:String)
    fun openTopics(choice:ChatChoice)
    fun closeTopics()
    fun toggleSource(choice:ChatChoice)
    fun saveSources()
    fun closeSources()
    fun sync()
    fun quality()
    fun audio()
    fun advanced()
    fun widgets()
    fun settings()
    fun diagnostics()
    fun updates()
    fun personalSync()
    fun lyricsSettings()
    fun showLyrics(key:String?)
    fun fetchLyrics(key:String)
    fun adjustLyrics(key:String,delta:Long,reset:Boolean=false)
    fun trackOptions(track:Track,playlist:String?)
    fun playlistOptions(id:String?)
    fun groupAlbumsByTitle(enabled:Boolean)
    fun sortSongs(sort:Int)
    fun theme(mode:String,dynamic:Boolean)
}

private val ReplayGreen=Color(0xFFA3E8BD)
private val ReplayDark=darkColorScheme(
    primary=ReplayGreen,onPrimary=Color(0xFF153823),primaryContainer=Color(0xFF294B37),
    onPrimaryContainer=Color(0xFFC9F7D8),background=Color(0xFF101513),
    surface=Color(0xFF101513),surfaceVariant=Color(0xFF293630),
    surfaceContainer=Color(0xFF1B2420),surfaceContainerHigh=Color(0xFF26322C),
    onSurface=Color(0xFFE7EFE8),onSurfaceVariant=Color(0xFFB4C4B9),
    secondary=Color(0xFFB5C9B9),outline=Color(0xFF829387)
)
private val ReplayLight=lightColorScheme(
    primary=Color(0xFF22683D),onPrimary=Color.White,primaryContainer=Color(0xFFB8F2C9),
    onPrimaryContainer=Color(0xFF092C16),background=Color(0xFFF7FBF6),
    surface=Color(0xFFF7FBF6),surfaceVariant=Color(0xFFDFE8DD),
    surfaceContainer=Color(0xFFEBF2E9),surfaceContainerHigh=Color(0xFFE1EADF),
    onSurface=Color(0xFF17231C),onSurfaceVariant=Color(0xFF47564A)
)

@Composable
internal fun ReplayTheme(state:ReplayUiState,content:@Composable ()->Unit){
    val context=LocalContext.current
    val dark=state.theme=="dark"||state.theme=="amoled"||(state.theme=="system"&&androidx.compose.foundation.isSystemInDarkTheme())
    val base=if(state.dynamic&&Build.VERSION.SDK_INT>=31){
        if(dark)dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }else if(dark)ReplayDark else ReplayLight
    val colors=if(state.theme=="amoled")base.copy(background=Color.Black,surface=Color.Black,surfaceContainer=Color(0xFF111614),surfaceContainerHigh=Color(0xFF1C2420))else base
    SideEffect {
        (context as? Activity)?.window?.let { window ->
            window.statusBarColor=android.graphics.Color.rgb((colors.background.red*255).toInt(),(colors.background.green*255).toInt(),(colors.background.blue*255).toInt())
            window.navigationBarColor=window.statusBarColor
            WindowCompat.getInsetsController(window,window.decorView).apply {
                isAppearanceLightStatusBars=!dark
                isAppearanceLightNavigationBars=!dark
            }
        }
    }
    MaterialTheme(colorScheme=colors,content=content)
}

private data class BrowseSelection(val kind:String,val value:String,val title:String)
private val selectionSaver=listSaver<BrowseSelection?,String>(
    save={it?.let{listOf(it.kind,it.value,it.title)}?:emptyList()},
    restore={if(it.size==3)BrowseSelection(it[0],it[1],it[2])else null}
)
private data class MusicGroup(val selection:BrowseSelection,val tracks:List<Track>)
private fun genres(t:Track)=t.genre.split(';').map{it.trim()}.filter{it.isNotBlank()}
private fun matches(t:Track,s:BrowseSelection?,personal:PersonalView=PersonalView())=when(s?.kind){
    "source" -> t.chat.toString()==s.value
    "topic" -> "${t.chat}/${t.topic}"==s.value
    "artist" -> t.artist.trim().lowercase(Locale.ROOT)==s.value
    "album" -> t.albumKey==s.value
    "album-title" -> t.albumTitleKey==s.value
    "genre" -> genres(t).any{it.lowercase(Locale.ROOT)==s.value}
    "favorites" -> t.key in personal.favorites
    "recent","most" -> t.key in personal.stats
    "podcasts" -> personal.podcast(t)
    "saved" -> personal.playlists.firstOrNull{it.id==s.value}?.keys?.contains(t.key)==true
    else -> true
}
private fun groups(tracks:List<Track>,kind:String,sources:Map<Long,String>):List<MusicGroup> {
    val result=when(kind){
        "album","album-title" -> tracks.filter{it.album.isNotBlank()}.groupBy{if(kind=="album-title")it.albumTitleKey else it.albumKey}.map{(key,rows)->MusicGroup(BrowseSelection(kind,key,rows.first().album),rows)}
        "artist" -> tracks.filter{it.artist.isNotBlank()}.groupBy{it.artist.trim().lowercase(Locale.ROOT)}.map{(key,rows)->MusicGroup(BrowseSelection(kind,key,rows.first().artist),rows)}
        "genre" -> tracks.flatMap{t->genres(t).map{it to t}}.groupBy{it.first.lowercase(Locale.ROOT)}.map{(key,entries)->MusicGroup(BrowseSelection(kind,key,entries.first().first),entries.map{it.second}.distinctBy{it.key})}
        else -> tracks.groupBy{"${it.chat}/${it.topic}"}.map{(key,rows)->
            val first=rows.first()
            val title=if(first.topic==0L)sources[first.chat]?:first.playlist else first.playlist
            MusicGroup(BrowseSelection("topic",key,title),rows)
        }
    }
    return result.sortedBy{it.selection.title.lowercase(Locale.ROOT)}
}
private fun clock(ms:Long):String {
    val s=ms.coerceAtLeast(0)/1000
    return if(s>=3600)String.format(Locale.US,"%d:%02d:%02d",s/3600,s/60%60,s%60)else String.format(Locale.US,"%d:%02d",s/60,s%60)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReplayLibrary(state:ReplayUiState,actions:ReplayActions){
    ReplayTheme(state){
        var tab by rememberSaveable{mutableStateOf("Home")}
        var detail by rememberSaveable(stateSaver=selectionSaver){mutableStateOf<BrowseSelection?>(null)}
        var sourceParent by rememberSaveable(stateSaver=selectionSaver){mutableStateOf<BrowseSelection?>(null)}
        var query by rememberSaveable{mutableStateOf("")}
        var collection by rememberSaveable{mutableStateOf("album")}
        var sort by rememberSaveable{mutableIntStateOf(state.songSort)}
        LaunchedEffect(state.songSort){if(detail==null)sort=state.songSort}
        var full by rememberSaveable{mutableStateOf(false)}
        var lyrics by rememberSaveable{mutableStateOf(false)}
        var queue by rememberSaveable{mutableStateOf(false)}
        var lyricsExpanded by rememberSaveable{mutableStateOf(false)}
        var tabletopLibrary by rememberSaveable{mutableStateOf(false)}
        val holder=rememberSaveableStateHolder()
        val activity=LocalContext.current as? Activity
        var fold by remember(activity){mutableStateOf<FoldingFeature?>(null)}
        var origin by remember{mutableStateOf(Offset.Zero)}
        LaunchedEffect(activity){
            if(activity!=null)WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).catch{fold=null}.collect{info->
                fold=info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
            }
        }
        val activeId by remember(state){derivedStateOf{state.now.id}}
        LaunchedEffect(state.widgetDestination,activeId){
            if(state.widgetDestination.isNotBlank()&&activeId.isNotBlank()){
                full=true;lyrics=false;queue=state.widgetDestination=="queue"
                state.widgetDestination=""
            }else if(state.widgetDestination.isNotBlank()){kotlinx.coroutines.delay(5000);state.widgetDestination=""}
        }
        val lyricKey=activeId.takeIf{lyrics&&!queue&&state.picker==null&&it.isNotBlank()}
        DisposableEffect(lyricKey){actions.showLyrics(lyricKey);onDispose{actions.showLyrics(null)}}
        var menu by remember{mutableStateOf(false)}
        var themeDialog by remember{mutableStateOf(false)}
        val context=LocalContext.current
        var lyricLook by remember(context){mutableStateOf(LyricsLook.load(context))}
        var lyricAppearance by remember{mutableStateOf(false)}
        fun browseBack(){detail=sourceParent;sourceParent=null;query="";sort=if(detail?.kind=="topic")3 else state.songSort}
        fun back(){
            when {
                state.picker!=null -> if(state.picker?.topicChat!=null)actions.closeTopics() else actions.closeSources()
                queue -> queue=false
                lyrics -> {lyrics=false;lyricsExpanded=false}
                full -> full=false
                detail!=null -> browseBack()
                else -> {tab="Home";query=""}
            }
        }
        fun open(s:BrowseSelection){sourceParent=detail?.takeIf{it.kind=="source"&&s.kind=="topic"};detail=s;query="";sort=if(s.kind=="topic")3 else state.songSort}
        fun changeTab(t:String){tab=t;detail=null;sourceParent=null;query="";sort=state.songSort}
        fun showQueue(){queue=true}
        BackHandler(enabled=state.picker!=null||queue||lyrics||full||detail!=null||tab!="Home"){back()}
        val sourceNames=remember(state.sources){state.sources.filter{it.topic==WHOLE_CHAT}.associate{it.chat to it.name}}
        val tracks=state.tracks
        val personal=state.personal
        val filtered=remember(tracks,detail,query,sort,personal){
            val words=query.trim().split(Regex("\\s+")).filter{it.isNotBlank()}
            val rows=tracks.filter{t->matches(t,detail,personal)&&words.all{q->listOf(t.title,t.artist,t.album,t.albumArtist,t.name,t.genre).any{it.contains(q,ignoreCase=true)}}}
            when{
                detail?.kind=="recent" -> rows.sortedByDescending{personal.stats[it.key]?.lastPlayed?:0}
                detail?.kind=="most" -> rows.sortedWith(compareByDescending<Track>{personal.stats[it.key]?.count?:0}.thenByDescending{personal.stats[it.key]?.lastPlayed?:0})
                detail?.kind=="saved" -> {val order=personal.playlists.firstOrNull{it.id==detail?.value}?.keys.orEmpty().withIndex().associate{it.value to it.index};rows.sortedBy{order[it.key]?:Int.MAX_VALUE}}
                else -> when(sort){
                1 -> rows.sortedWith(compareBy<Track>{it.artist.lowercase(Locale.ROOT)}.thenBy{it.title.lowercase(Locale.ROOT)})
                2 -> rows.sortedWith(compareBy<Track>{it.album.lowercase(Locale.ROOT)}.thenBy{it.title.lowercase(Locale.ROOT)})
                3 -> rows.sortedWith(compareBy<Track>{it.chat}.thenBy{it.message})
                else -> rows
                }
            }
        }
        Surface(modifier=Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background){
            BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned{origin=it.positionInWindow()}){
                val density=LocalDensity.current.density
                val fontScale=LocalDensity.current.fontScale
                val feature=fold
                val separating=feature?.let{it.isSeparating||it.occlusionType==FoldingFeature.OcclusionType.FULL}==true
                val vertical=separating&&feature?.orientation==FoldingFeature.Orientation.VERTICAL
                val horizontal=separating&&feature?.orientation==FoldingFeature.Orientation.HORIZONTAL
                val start=if(vertical)feature!!.bounds.left-origin.x else if(horizontal)feature!!.bounds.top-origin.y else 0f
                val end=if(vertical)feature!!.bounds.right-origin.x else if(horizontal)feature!!.bounds.bottom-origin.y else 0f
                val w=maxWidth.value.toInt();val h=maxHeight.value.toInt()
                val wantSplit=state.picker==null&&(queue||lyrics&&!lyricsExpanded||full&&!lyrics||vertical&&!lyricsExpanded&&activeId.isNotBlank())
                val foldStart=kotlin.math.floor(start/density).toInt()
                val foldEnd=kotlin.math.ceil(end/density).toInt()
                val tabletop=AdaptiveLayoutPolicy.tabletop(w,h,horizontal,foldStart,foldEnd,
                    state.picker==null&&!queue&&(full||lyrics)&&activeId.isNotBlank())
                val lowerPanel=tabletop?.let{AdaptiveLayoutPolicy.lowerPanel(it.width,(it.bottom/fontScale.coerceAtLeast(1f)).toInt())}
                    ?:AdaptiveLayoutPolicy.LowerPanel.CONTROLS
                val tabletopBrowse=tabletop!=null&&lowerPanel!=AdaptiveLayoutPolicy.LowerPanel.CONTROLS
                val queueVisible=queue||(tabletopBrowse&&!tabletopLibrary)
                LaunchedEffect(queueVisible){actions.showQueue(queueVisible)}
                val layout=AdaptiveLayoutPolicy.assess(w,h,vertical,horizontal,foldStart,foldEnd,wantSplit)
                val dual=layout.split()
                val canSplit=dual||(lyricsExpanded&&AdaptiveLayoutPolicy.assess(w,h,vertical,horizontal,kotlin.math.floor(start/density).toInt(),kotlin.math.ceil(end/density).toInt(),true).split())
                val mode=when{
                    state.picker!=null->"sources"
                    tabletop!=null->"tabletop+"+(if(lyrics)"lyrics" else "artwork")+(if(tabletopBrowse)(if(tabletopLibrary)"+library" else "+queue") else "")
                    queue->if(dual)"player+queue" else "queue"
                    lyrics->if(dual)"player+lyrics" else "lyrics"
                    dual->"library+player"
                    full->"player"
                    else->"library"
                }
                val rail=layout.rail()&&!dual
                val foldLabel=feature?.let{"${it.orientation} / ${it.state} / separating ${it.isSeparating} / ${it.bounds.toShortString()} px"}?:"none reported"
                val paneLabel=if(tabletop!=null)"${tabletop.top}+${tabletop.gap}+${tabletop.bottom} dp vertical · "+lowerPanel.name.lowercase(Locale.ROOT) else if(dual)"${layout.left}+${layout.gap}+${layout.right} dp" else "${layout.width}×${layout.height} dp at ${layout.x},${layout.y}"
                LaunchedEffect(w,h,mode,rail,foldLabel,paneLabel){Diagnostics.layout("$w×$h dp | $mode | $paneLabel | ${if(rail&&mode=="library")"rail" else "no rail"} | fold: $foldLabel")}
                val tabs=listOf("Home" to "home","Songs" to "music","Collections" to "albums","Sources" to "folder")
                val libraryPane:@Composable ()->Unit={
                  holder.SaveableStateProvider("library"){
                    Row(Modifier.fillMaxSize()){
                        if(rail)NavigationRail(containerColor=MaterialTheme.colorScheme.surfaceContainer){
                            for((label,icon) in tabs)NavigationRailItem(selected=tab==label,onClick={changeTab(label)},icon={Glyph(icon,MaterialTheme.colorScheme.onSurface)},label={Text(label,maxLines=1,overflow=TextOverflow.Ellipsis)})
                        }
                        Column(Modifier.weight(1f).fillMaxHeight()){
                            Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                                if(detail!=null)GlyphButton("back","Back to library"){browseBack()}
                                Column(Modifier.weight(1f)){
                                    Text(detail?.let{d->if(d.kind=="saved")state.personal.playlists.firstOrNull{it.id==d.value}?.name?:d.title else d.title}?:if(tab=="Home")"Replay" else tab,style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                                    Text(if(detail!=null)"${filtered.size} tracks" else "${tracks.size} tracks · ${state.sources.size} sources",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                GlyphButton("sync","Synchronize library",enabled=state.loaded&&state.sources.isNotEmpty()){actions.sync()}
                                Box{
                                    GlyphButton("more","More options"){menu=true}
                                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                                        DropdownMenuItem(text={Text("Appearance")},onClick={menu=false;themeDialog=true})
                                        DropdownMenuItem(text={Text("Quality: "+state.quality)},onClick={menu=false;actions.quality()})
                                        DropdownMenuItem(text={Text("Playback & storage")},onClick={menu=false;actions.settings()})
                                        DropdownMenuItem(text={Text("Launcher widgets")},onClick={menu=false;actions.widgets()})
                                        DropdownMenuItem(text={Text("Audio processing")},onClick={menu=false;actions.audio()})
                                        DropdownMenuItem(text={Text("Advanced playback")},onClick={menu=false;actions.advanced()})
                                        DropdownMenuItem(text={Text("Lyrics")},onClick={menu=false;actions.lyricsSettings()})
                                        DropdownMenuItem(text={Text("Lyrics appearance")},onClick={menu=false;lyricAppearance=true})
                                        DropdownMenuItem(text={Text("Account sync")},onClick={menu=false;actions.personalSync()})
                                        DropdownMenuItem(text={Text("DBG")},onClick={menu=false;actions.diagnostics()})
                                        DropdownMenuItem(text={Text("Updates")},onClick={menu=false;actions.updates()})
                                    }
                                }
                            }
                            if(state.status.isNotBlank()&&state.status!="Library synchronized"&&state.status!="${tracks.size} tracks"){
                                Text(state.status,Modifier.padding(horizontal=20.dp,vertical=4.dp),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()){
                                when {
                                    !state.loaded -> Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){CircularProgressIndicator()}
                                    state.sources.isEmpty()&&tab!="Home"&&detail==null -> EmptyLibrary("Choose your music sources","Select the groups, channels or individual topics that contain your music. Replay scans only selected sources.","Choose sources"){actions.openSources()}
                                    detail?.kind=="history" -> HistoryScreen(state,actions)
                                    detail!=null -> {
                                        val topicGroups=remember(tracks,detail,sourceNames){if(detail?.kind=="source")groups(tracks.filter{matches(it,detail)},"topic",sourceNames).filter{it.tracks.first().topic!=0L}else emptyList()}
                                        Column(Modifier.fillMaxSize()){
                                            if(detail?.kind=="saved")TextButton(onClick={actions.playlistOptions(detail?.value)}){Text("Manage playlist")}
                                            Box(Modifier.weight(1f)){TrackScreen(filtered,query,{query=it},sort,{sort=it},state,actions,topicGroups,{open(it)},detail?.kind,detail?.value)}
                                        }
                                    }
                                    tab=="Songs" -> TrackScreen(filtered,query,{query=it},sort,{sort=it;actions.sortSongs(it)},state,actions)
                                    tab=="Sources" -> SourcesScreen(state,onManage={actions.openSources()},onOpen={open(it)})
                                    tab=="Collections" -> {
                                        val musicGroups=remember(tracks,collection,sourceNames,state.albumsByTitle){groups(tracks,if(collection=="album"&&state.albumsByTitle)"album-title" else collection,sourceNames)}
                                        Column(Modifier.fillMaxSize()){
                                            LazyRow(contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                                items(listOf("album" to "Albums","artist" to "Artists","genre" to "Genres","topic" to "Topics")){(id,label)->FilterChip(selected=collection==id,onClick={collection=id},label={Text(label,maxLines=1,overflow=TextOverflow.Ellipsis)})}
                                            }
                                            if(collection=="album")TextButton(onClick={actions.groupAlbumsByTitle(!state.albumsByTitle)},modifier=Modifier.padding(horizontal=12.dp)){
                                                Text(if(state.albumsByTitle)"Grouping: album title (within source)" else "Grouping: album artist + title")
                                            }
                                            if(musicGroups.isEmpty())EmptyLibrary("No indexed ${if(collection=="album")"albums" else "collections"}","Album and artist tags appear as the metadata index progresses. Open Sync for progress and network settings.")
                                            else CollectionGrid(musicGroups,state.artRevision,{open(it)})
                                        }
                                    }
                                    else -> HomeScreen(state,sourceNames,{changeTab("Songs")},{changeTab("Sources")},{open(it)},actions)
                                }
                            }
                            if(!dual)MiniPlayer(state,actions,onOpen={if(state.now.id.isNotEmpty())full=true},onQueue={showQueue()})
                            if(!rail)NavigationBar(containerColor=MaterialTheme.colorScheme.surfaceContainer,tonalElevation=0.dp){
                                for((label,icon) in tabs){
                                    NavigationBarItem(selected=tab==label,onClick={changeTab(label)},icon={Glyph(icon,MaterialTheme.colorScheme.onSurface)},label={Text(label,maxLines=1,overflow=TextOverflow.Ellipsis)})
                                }
                            }
                        }
                    }
                  }
                }
                val playerPane:@Composable ()->Unit={
                    holder.SaveableStateProvider("player"){
                        FullPlayer(state,actions,onBack={if(queue||lyrics){queue=false;lyrics=false;lyricsExpanded=false;full=false}else full=false},
                            onQueue={lyrics=false;lyricsExpanded=false;queue=true},onLyrics={queue=false;lyrics=true;lyricsExpanded=false},
                            embedded=dual,hideClose=dual&&vertical&&!queue&&!lyrics)
                    }
                }
                val lyricsPane:@Composable ()->Unit={
                    holder.SaveableStateProvider("lyrics"){
                        LyricsScreen(state,actions,onBack={back()},embedded=dual||tabletop!=null,
                            onExpand=if(canSplit&&tabletop==null){{lyricsExpanded=!lyricsExpanded}}else null,
                            expanded=lyricsExpanded,look=lyricLook,onAppearance={lyricAppearance=true},tabletop=tabletop!=null)
                    }
                }
                val queuePane:@Composable ()->Unit={
                    holder.SaveableStateProvider("queue"){QueueScreen(state,actions,onBack={back()},embedded=dual)}
                }
                if(tabletop!=null){
                    Box(Modifier.width(tabletop.width.dp).height(tabletop.top.dp).clipToBounds(),contentAlignment=Alignment.Center){
                        if(lyrics)lyricsPane()
                        else BoxWithConstraints(Modifier.fillMaxSize().padding(8.dp),contentAlignment=Alignment.Center){
                            val artworkSize=minOf(maxWidth,maxHeight)
                            PlayerArtwork(state.now,state.artRevision,actions,Modifier.size(artworkSize))
                        }
                    }
                    if(tabletop.gap>0)Box(Modifier.absoluteOffset(y=tabletop.top.dp).width(tabletop.width.dp).height(tabletop.gap.dp).background(MaterialTheme.colorScheme.outlineVariant))
                    Box(Modifier.absoluteOffset(y=(tabletop.top+tabletop.gap).dp).width(tabletop.width.dp).height(tabletop.bottom.dp).clipToBounds()){
                      holder.SaveableStateProvider("tabletopBottom"){
                        TabletopBottom(state,actions,lyrics,lowerPanel,tabletopLibrary,
                            onPanel={tabletopLibrary=it},
                            onBack={lyrics=false;lyricsExpanded=false;full=false},
                            onLyrics={full=true;lyrics=!lyrics;lyricsExpanded=false},
                            onQueue={if(tabletopBrowse)tabletopLibrary=false else {
                                lyrics=false;lyricsExpanded=false;full=true;queue=true
                            }})
                      }
                    }
                }else Box(Modifier.absoluteOffset(layout.x.dp,layout.y.dp).width(layout.width.dp).height(layout.height.dp).clipToBounds(),contentAlignment=Alignment.TopStart){
                    if(dual){
                        val playerFirst=queue||lyrics
                        Box(Modifier.width(layout.left.dp).fillMaxHeight()){
                            if(playerFirst)playerPane() else libraryPane()
                        }
                        if(layout.gap>0)Box(Modifier.absoluteOffset(x=layout.left.dp).width(layout.gap.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                        Box(Modifier.absoluteOffset(x=(layout.left+layout.gap).dp).width(layout.right.dp).fillMaxHeight()){
                            when{queue->queuePane();lyrics->lyricsPane();else->playerPane()}
                        }
                    }else{
                        when {
                            state.picker!=null -> SourcePicker(state.picker!!,actions)
                            queue -> queuePane()
                            lyrics -> lyricsPane()
                            full -> playerPane()
                            else -> libraryPane()
                        }
                    }
                }
            }
        }
        if(lyricAppearance)LyricsAppearanceDialog(lyricLook,onClose={lyricAppearance=false},onApply={
            lyricLook=it;it.save(context);lyricAppearance=false
        })
        if(themeDialog){
            AlertDialog(onDismissRequest={themeDialog=false},title={Text("Appearance")},text={
                Column{
                    for((id,label) in listOf("system" to "System","light" to "Light","dark" to "Dark","amoled" to "AMOLED")){
                        Row(Modifier.fillMaxWidth().clickable{actions.theme(id,state.dynamic)},verticalAlignment=Alignment.CenterVertically){
                            RadioButton(selected=state.theme==id,onClick={actions.theme(id,state.dynamic)})
                            Text(label)
                        }
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text("Use system colors",Modifier.weight(1f))
                        Switch(checked=state.dynamic,onCheckedChange={actions.theme(state.theme,it)},enabled=Build.VERSION.SDK_INT>=31)
                    }
                }
            },confirmButton={TextButton(onClick={themeDialog=false}){Text("Done")}})
        }
    }
}

@Composable
private fun HistoryScreen(state:ReplayUiState,actions:ReplayActions){
    val p=state.personal
    val byKey=remember(state.tracks){state.tracks.associateBy{it.key}}
    val date=remember{java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,java.text.DateFormat.SHORT)}
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        item {
            Text("Listening history",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
            Text("${p.history.size} plays · ${clock(p.history.sumOf{it.listenedMs})} listened")
            Text("A play is counted after 10 seconds of listening (half the duration for very short tracks).",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if(p.history.isEmpty())item{Text("Play some music to start your history.")}
        items(p.history,key={it.id}){event->
            val t=byKey[event.track]
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer).clickable(enabled=t!=null){if(t!=null)actions.play(listOf(t),0)}.padding(12.dp)){
                Text(t?.title?:event.title.ifBlank{"Unknown track"},fontWeight=FontWeight.SemiBold)
                Text(t?.artist?:event.artist,style=MaterialTheme.typography.bodyMedium)
                Text(date.format(java.util.Date(event.started))+" · "+clock(event.listenedMs)+if(t==null)" · Source unavailable" else "",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun EmptyLibrary(title:String,description:String,button:String?=null,action:()->Unit={}){
    Column(Modifier.fillMaxSize().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
        Surface(shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.primaryContainer){
            Box(Modifier.size(76.dp),contentAlignment=Alignment.Center){Glyph("music",MaterialTheme.colorScheme.onPrimaryContainer,Modifier.size(40.dp))}
        }
        Spacer(Modifier.height(20.dp))
        Text(title,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(description,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(button!=null){Spacer(Modifier.height(18.dp));Button(onClick=action){Text(button)}}
    }
}
@Composable
private fun HomeScreen(state:ReplayUiState,names:Map<Long,String>,onSongs:()->Unit,onSources:()->Unit,onOpen:(BrowseSelection)->Unit,actions:ReplayActions){
    val albums=remember(state.tracks,names,state.albumsByTitle){groups(state.tracks,if(state.albumsByTitle)"album-title" else "album",names)}
    val topics=remember(state.tracks,names){groups(state.tracks,"topic",names)}
    val counts=remember(state.tracks){buildMap<SourceKey,Int>{for(track in state.tracks){for(key in listOf(SourceKey(track.chat),SourceKey(track.chat,track.topic)))put(key,(get(key)?:0)+1)}}}
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item {
            Surface(Modifier.padding(horizontal=16.dp).fillMaxWidth(),shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.primaryContainer){
                Column(Modifier.padding(20.dp)){
                    Text("Your music",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.onPrimaryContainer)
                    Text("${state.tracks.size} tracks in ${state.sources.size} selected sources",color=MaterialTheme.colorScheme.onPrimaryContainer)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick=if(state.sources.isEmpty())({actions.openSources()})else onSongs){Glyph("music",MaterialTheme.colorScheme.onPrimary,Modifier.size(18.dp));Spacer(Modifier.width(8.dp));Text(if(state.sources.isEmpty())"Choose sources" else "Browse songs")}
                }
            }
        }
        item {SectionHeading("Your library")}
        item {
            Column(Modifier.padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                val p=state.personal
                for((id,label,count) in listOf(
                    Triple("favorites","Favorites",p.favorites.size.toString()),
                    Triple("recent","Recently played",p.stats.size.toString()),
                    Triple("most","Most played",p.stats.size.toString()),
                    Triple("podcasts","Podcasts",state.tracks.count{p.podcast(it)}.toString()),
                    Triple("history","Listening history & stats",p.history.size.toString())
                )){
                    Surface(onClick={onOpen(BrowseSelection(id,"",label))},modifier=Modifier.fillMaxWidth(),color=MaterialTheme.colorScheme.surfaceContainer,shape=RoundedCornerShape(14.dp)){
                        Row(Modifier.padding(13.dp),verticalAlignment=Alignment.CenterVertically){Text(label,Modifier.weight(1f),fontWeight=FontWeight.Medium);Text(count,color=MaterialTheme.colorScheme.onSurfaceVariant);Spacer(Modifier.width(10.dp));Glyph("chevron",MaterialTheme.colorScheme.onSurfaceVariant)}
                    }
                }
            }
        }
        item {SectionHeading("Saved playlists","New"){actions.playlistOptions(null)}}
        items(state.personal.playlists,key={it.id}){list->
            Surface(onClick={onOpen(BrowseSelection("saved",list.id,list.name))},modifier=Modifier.padding(horizontal=16.dp).fillMaxWidth(),color=MaterialTheme.colorScheme.surfaceContainer,shape=RoundedCornerShape(14.dp)){
                Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text(list.name,fontWeight=FontWeight.SemiBold);Text("${list.keys.size} tracks",style=MaterialTheme.typography.bodySmall)};GlyphButton("more","Manage playlist"){actions.playlistOptions(list.id)}}
            }
        }
        item {SectionHeading("Music sources","Manage",onSources)}
        items(state.sources,key={it.key.id}){source->SourceCard(source,counts[source.key]?:0){onOpen(if(source.topic==WHOLE_CHAT)BrowseSelection("source",source.chat.toString(),source.name)else BrowseSelection("topic",source.key.id,source.name))}}
        if(topics.isNotEmpty()){
            item {SectionHeading("Topic playlists")}
            item {LazyRow(contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                items(topics,key={it.selection.value}){group->GroupTile(group,state.artRevision,Modifier.width(144.dp)){onOpen(group.selection)}}
            }}
        }
        if(albums.isNotEmpty()){
            item {SectionHeading("Albums")}
            item {LazyRow(contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                items(albums,key={it.selection.value}){group->GroupTile(group,state.artRevision,Modifier.width(144.dp)){onOpen(group.selection)}}
            }}
        }
    }
}
@Composable
private fun SectionHeading(title:String,actionLabel:String?=null,action:()->Unit={}){
    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically){
        Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
        if(actionLabel!=null)TextButton(onClick=action){Text(actionLabel)}
    }
}
@Composable
private fun SourcesScreen(state:ReplayUiState,onManage:()->Unit,onOpen:(BrowseSelection)->Unit){
    val counts=remember(state.tracks){buildMap<SourceKey,Int>{for(track in state.tracks){for(key in listOf(SourceKey(track.chat),SourceKey(track.chat,track.topic)))put(key,(get(key)?:0)+1)}}}
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        item {Text("Only selected groups, channels or individual topics are indexed.",Modifier.padding(horizontal=20.dp),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
        item {Button(onClick=onManage,modifier=Modifier.padding(horizontal=16.dp)){Glyph("plus",MaterialTheme.colorScheme.onPrimary,Modifier.size(20.dp));Spacer(Modifier.width(8.dp));Text("Manage sources")}}
        items(state.sources,key={it.key.id}){source->SourceCard(source,counts[source.key]?:0){onOpen(if(source.topic==WHOLE_CHAT)BrowseSelection("source",source.chat.toString(),source.name)else BrowseSelection("topic",source.key.id,source.name))}}
    }
}
@Composable
private fun SourceCard(source:Source,count:Int,onClick:()->Unit){
    Surface(onClick=onClick,modifier=Modifier.padding(horizontal=16.dp).fillMaxWidth(),shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.surfaceContainer){
        Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer),contentAlignment=Alignment.Center){Glyph("folder",MaterialTheme.colorScheme.onPrimaryContainer,Modifier.size(26.dp))}
            Column(Modifier.weight(1f)){Text(source.name,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis);Text("$count tracks"+if(source.topic==WHOLE_CHAT)"" else " · Topic",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            Glyph("chevron",MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
@Composable
private fun GroupTile(group:MusicGroup,revision:Int,modifier:Modifier=Modifier,onClick:()->Unit){
    Column(modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick=onClick)){
        Cover(group.tracks.firstOrNull(),revision,Modifier.fillMaxWidth().aspectRatio(1f),large=false,fallbackKey=group.selection.title)
        Text(group.selection.title,Modifier.padding(top=6.dp,start=3.dp,end=3.dp),fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
        val albumCredit=if(group.selection.kind in listOf("album","album-title")){
            val credits=group.tracks.map{it.albumCredit}.filter{it.isNotBlank()}.distinctBy{it.lowercase(Locale.ROOT)}
            when(credits.size){0->"Unknown artist";1->credits[0];else->"Various artists"}+" · "
        }else ""
        Text("$albumCredit${group.tracks.size} tracks",Modifier.padding(start=3.dp,bottom=6.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}
@Composable
private fun CollectionGrid(groups:List<MusicGroup>,revision:Int,onOpen:(BrowseSelection)->Unit){
    LazyVerticalGrid(columns=GridCells.Adaptive(144.dp),contentPadding=PaddingValues(16.dp),horizontalArrangement=Arrangement.spacedBy(14.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
        items(groups,key={it.selection.value}){group->GroupTile(group,revision){onOpen(group.selection)}}
    }
}
@Composable
private fun TrackScreen(rows:List<Track>,query:String,onQuery:(String)->Unit,sort:Int,onSort:(Int)->Unit,state:ReplayUiState,actions:ReplayActions,topics:List<MusicGroup> = emptyList(),onTopic:(BrowseSelection)->Unit={},kind:String?=null,selection:String?=null){
    var sortMenu by remember{mutableStateOf(false)}
    val activeId by remember{derivedStateOf{state.aliases[state.now.id]?:state.now.id}}
    Column(Modifier.fillMaxSize()){
        OutlinedTextField(value=query,onValueChange=onQuery,modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp),singleLine=true,shape=RoundedCornerShape(20.dp),placeholder={Text("Search this collection")},leadingIcon={Glyph("search",MaterialTheme.colorScheme.onSurfaceVariant)},trailingIcon={if(query.isNotEmpty())GlyphButton("close","Clear search"){onQuery("")}})
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Button(enabled=rows.isNotEmpty(),onClick={actions.play(rows,0)}){Glyph("play",MaterialTheme.colorScheme.onPrimary,Modifier.size(18.dp));Spacer(Modifier.width(6.dp));Text("Play all")}
            OutlinedButton(enabled=rows.isNotEmpty(),onClick={actions.play(rows,rows.indices.random(),true)}){Glyph("shuffle",MaterialTheme.colorScheme.primary,Modifier.size(18.dp));Spacer(Modifier.width(6.dp));Text("Shuffle")}
            Spacer(Modifier.weight(1f))
            if(kind !in listOf("saved","most","recent"))Box{
                GlyphButton("sort","Sort tracks"){sortMenu=true}
                DropdownMenu(expanded=sortMenu,onDismissRequest={sortMenu=false}){
                    listOf("Title","Artist","Album","Original order").forEachIndexed{i,label->DropdownMenuItem(text={Text(if(sort==i)"✓ $label" else label)},onClick={onSort(i);sortMenu=false})}
                }
            }
        }
        if(rows.isEmpty()&&topics.isEmpty())EmptyLibrary("No tracks",if(query.isBlank())"This source has no indexed audio yet. Synchronize to check for new files." else "No tracks match the search.")
        else LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=8.dp)){
            if(topics.isNotEmpty()&&query.isBlank()){
                item {SectionHeading("Topics")}
                item {LazyRow(contentPadding=PaddingValues(horizontal=16.dp,vertical=6.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){items(topics,key={it.selection.value}){g->GroupTile(g,state.artRevision,Modifier.width(112.dp)){onTopic(g.selection)}}}}
                item {SectionHeading("All tracks")}
            }
            items(rows,key={state.recordingIds[it.key]?:it.key}){t->
                TrackRow(t,state.artRevision,activeId==t.key, favorite=t.key in state.personal.favorites,extra=when(kind){"most","recent"->state.personal.stats[t.key]?.let{"${it.count} plays"}.orEmpty();"podcasts"->state.personal.positions[t.key]?.takeIf{it>0}?.let{"Resume at ${clock(it)}"}.orEmpty();else->state.variantCounts[t.key]?.takeIf{it>1}?.let{"$it quality variants"}.orEmpty()},onOptions={actions.trackOptions(t,selection.takeIf{kind=="saved"})}){val index=rows.indexOf(t);if(index>=0)actions.play(rows,index)}
            }
        }
    }
}
@Composable
private fun TrackRow(t:Track,revision:Int,active:Boolean,favorite:Boolean=false,extra:String="",onOptions:(()->Unit)?=null,onPlay:()->Unit){
    val colors=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if(active)colors.primaryContainer else Color.Transparent).clickable(onClick=onPlay).padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Cover(t,revision,Modifier.size(54.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(t.title,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis,color=if(active)colors.onPrimaryContainer else colors.onSurface)
            Text(t.artist.ifBlank{"Unknown artist"}+if(t.duration>0)" · "+clock(t.duration*1000L)else "",style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(t.playlist.isNotBlank()||extra.isNotBlank())Text(listOf(t.playlist,extra).filter{it.isNotBlank()}.joinToString(" · "),style=MaterialTheme.typography.labelSmall,color=colors.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        if(favorite)Text("♥",color=colors.primary)
        FormatBadge(t.formatLabel)
        if(onOptions!=null)GlyphButton("more","Track options",onClick=onOptions)
        if(active)Glyph("playing",colors.onPrimaryContainer,Modifier.size(20.dp))
    }
}
@Composable
private fun FormatBadge(format:String){
    if(format.isNotBlank())Surface(shape=RoundedCornerShape(6.dp),color=MaterialTheme.colorScheme.surfaceVariant){
        Text(format,Modifier.padding(horizontal=7.dp,vertical=4.dp),style=MaterialTheme.typography.labelSmall,fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1)
    }
}

// Decode only artwork already in Replay's own on-disk cache. Missing art is never a download trigger.
private object CoverBitmaps {
    private val cache=object:LruCache<String,Bitmap>(16*1024*1024){override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount}
    fun load(t:Track,large:Boolean):Bitmap?{
        val key=ArtCache.generation.toString()+"/"+t.key+"/"+t.unique+"/"+large
        cache.get(key)?.let{return it}
        val file=ArtCache.find(t)?:return null
        val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.path,options)
        if(options.outWidth<=0||options.outHeight<=0)return null
        val target=if(large)512 else 160
        var sample=1
        while(maxOf(options.outWidth,options.outHeight)/(sample*2)>=target)sample*=2
        options.inJustDecodeBounds=false;options.inSampleSize=sample
        val bitmap=BitmapFactory.decodeFile(file.path,options)?:return null
        cache.put(key,bitmap)
        return bitmap
    }
}
@Composable
private fun Cover(track:Track?,revision:Int,modifier:Modifier=Modifier,large:Boolean=false,fallbackKey:String=track?.title.orEmpty()){
    val imageState=key(track?.key,track?.unique,large){
        produceState<Bitmap?>(null,revision){
            if(track!=null)value=withContext(Dispatchers.IO){runCatching{CoverBitmaps.load(track,large)}.getOrNull()}
        }
    }
    val bitmap=imageState.value
    val shape=RoundedCornerShape(if(large)24.dp else 12.dp)
    val color=MaterialTheme.colorScheme
    val fallback=listOf(color.primaryContainer,color.secondaryContainer,color.tertiaryContainer)[(fallbackKey.hashCode() and Int.MAX_VALUE)%3]
    Box(modifier.clip(shape).background(fallback),contentAlignment=Alignment.Center){
        val b=bitmap
        if(b!=null)Image(b.asImageBitmap(),contentDescription=null,modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        else Glyph("music",color.onSurfaceVariant,Modifier.fillMaxSize(if(large)0.34f else 0.46f))
    }
}

@Composable
private fun MiniPlayer(state:ReplayUiState,actions:ReplayActions,onOpen:()->Unit,onQueue:()->Unit){
    val now=state.now
    if(now.id.isEmpty())return
    Surface(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=5.dp),shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surfaceContainerHigh){
        Column{
            LinearProgressIndicator(progress={ratio(now.position,now.duration)},modifier=Modifier.fillMaxWidth().height(3.dp),color=MaterialTheme.colorScheme.primary,trackColor=MaterialTheme.colorScheme.surfaceVariant)
            Row(Modifier.fillMaxWidth().clickable(onClick=onOpen).padding(horizontal=10.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Cover(now.track,state.artRevision,Modifier.size(44.dp))
                Column(Modifier.weight(1f)){
                    Text(now.title,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(if(now.buffering)"Buffering · ${now.artist}" else now.artist,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                GlyphButton(if(now.playing)"pause" else "play",if(now.playing)"Pause" else "Play",enabled=now.canPlay){actions.transport("play")}
                GlyphButton("next","Next track",enabled=now.canNext){actions.transport("next")}
                GlyphButton("queue","Queue",enabled=now.queueSize>0){onQueue()}
            }
        }
    }
}
private fun ratio(value:Long,duration:Long)=if(duration>0)(value.coerceIn(0,duration).toDouble()/duration).toFloat() else 0f

@Composable
private fun FullPlayer(state:ReplayUiState,actions:ReplayActions,onBack:()->Unit,onQueue:()->Unit,onLyrics:()->Unit,embedded:Boolean=false,hideClose:Boolean=false){
    val now=state.now
    Column(Modifier.fillMaxSize().padding(horizontal=16.dp)){
        Row(Modifier.fillMaxWidth().padding(top=8.dp),verticalAlignment=Alignment.CenterVertically){
            if(!hideClose)GlyphButton(if(embedded)"back" else "down","Return to library",onClick=onBack)
            Column(Modifier.weight(1f).padding(horizontal=8.dp)){
                Text("Now playing",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Text(now.track?.playlist.orEmpty(),style=MaterialTheme.typography.titleSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            if(now.id.isNotEmpty())TextButton(onClick=onLyrics){Text("Lyrics")}
            now.track?.let{track->GlyphButton("more","Track options"){actions.trackOptions(track,null)}}
            GlyphButton("queue","Playback queue",enabled=now.queueSize>0,onClick=onQueue)
        }
        if(now.id.isEmpty()){EmptyLibrary("Nothing playing","Choose a track from your library.");return}
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()){
            if(maxWidth>maxHeight&&maxWidth>560.dp){
                val artworkSize=minOf(maxHeight,maxWidth/2-12.dp)
                Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(24.dp)){
                    Box(Modifier.weight(1f).fillMaxHeight(),contentAlignment=Alignment.Center){PlayerArtwork(now,state.artRevision,actions,Modifier.size(artworkSize))}
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical=12.dp)){PlayerControls(now,actions,onQueue)}
                }
            }else{
                // Read BoxWithConstraintsScope dimensions before entering ColumnScope.
                val artworkSize=minOf(maxWidth,420.dp,maxHeight*.48f)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom=18.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Spacer(Modifier.height(20.dp))
                    if(embedded){
                        PlayerArtwork(now,state.artRevision,actions,Modifier.size(artworkSize))
                    }else PlayerArtwork(now,state.artRevision,actions,Modifier.widthIn(max=420.dp).fillMaxWidth().aspectRatio(1f))
                    Spacer(Modifier.height(24.dp))
                    PlayerControls(now,actions,onQueue)
                }
            }
        }
    }
}
@Composable
private fun PlayerArtwork(now:NowUi,revision:Int,actions:ReplayActions,modifier:Modifier){
    Cover(now.track,revision,modifier.pointerInput(now.id){
        var distance=0f
        detectHorizontalDragGestures(onDragStart={distance=0f},onDragCancel={distance=0f},onDragEnd={
            if(abs(distance)>size.width*.18f){
                if(distance<0)actions.transport("next") else actions.transport("previous")
            }
            distance=0f
        }){change,amount->change.consume();distance+=amount}
    },large=true)
}
@Composable
private fun PlayerControls(now:NowUi,actions:ReplayActions,onQueue:()->Unit){
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Text(now.title,Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold,maxLines=3,overflow=TextOverflow.Ellipsis)
            now.track?.let{FormatBadge(it.formatLabel)}
        }
        Text(now.artist.ifBlank{"Unknown artist"},style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
        now.track?.album?.takeIf{it.isNotBlank()}?.let{Text(it,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)}
        if(now.buffering)Text("Buffering…",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
        PlaybackProgress(now,actions)
        PlaybackTransport(now,actions)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            OutlinedButton(onClick={actions.transport("seekBack")},enabled=now.canSeek,modifier=Modifier.weight(1f)){Text("−${AudioOptions.seekBack()}s")}
            OutlinedButton(onClick={actions.advanced()},modifier=Modifier.weight(1f)){Text("Options")}
            OutlinedButton(onClick={actions.transport("seekForward")},enabled=now.canSeek,modifier=Modifier.weight(1f)){Text("+${AudioOptions.seekForward()}s")}
        }
        if(now.queueSize>0)OutlinedButton(onClick=onQueue,modifier=Modifier.fillMaxWidth()){
            Glyph("queue",MaterialTheme.colorScheme.primary,Modifier.size(20.dp));Spacer(Modifier.width(10.dp));Text("Queue · ${(now.index+1).coerceAtLeast(1)} / ${now.queueSize}")
        }
    }
}
@Composable
private fun PlaybackProgress(now:NowUi,actions:ReplayActions,compact:Boolean=false){
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(if(compact)2.dp else 8.dp)){
        var drag by remember(now.id){mutableStateOf<Float?>(null)}
        var draggedId by remember(now.id){mutableStateOf(now.id)}
        val value=drag?:ratio(now.position,now.duration)
        Slider(value=value,onValueChange={if(drag==null)draggedId=now.id;drag=it},onValueChangeFinished={
            val f=drag
            if(f!=null&&now.duration>0&&draggedId==now.id)actions.seek(draggedId,(f*now.duration.toDouble()).toLong())
            drag=null
        },enabled=now.canSeek&&now.duration>0,modifier=Modifier.fillMaxWidth().semantics{contentDescription="Playback position"})
        LinearProgressIndicator(progress={ratio(now.buffered,now.duration)},modifier=Modifier.fillMaxWidth().height(2.dp),color=MaterialTheme.colorScheme.secondary,trackColor=MaterialTheme.colorScheme.surfaceVariant)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text(clock(drag?.let{(it*now.duration.toDouble()).toLong()}?:now.position),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if(now.duration>0)clock(now.duration) else "—",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlaybackTransport(now:NowUi,actions:ReplayActions,compact:Boolean=false){
    Row(Modifier.fillMaxWidth().padding(vertical=if(compact)0.dp else 10.dp),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
        GlyphButton("shuffle",if(now.shuffle)"Shuffle on" else "Shuffle off",active=now.shuffle,enabled=now.canShuffle){actions.transport("shuffle")}
        GlyphButton("previous","Previous track",enabled=now.canPrevious){actions.transport("previous")}
        FilledIconButton(onClick={actions.transport("play")},enabled=now.canPlay,modifier=Modifier.size(if(compact)56.dp else 76.dp)){
            Glyph(if(now.playing)"pause" else "play",MaterialTheme.colorScheme.onPrimary,Modifier.size(if(compact)28.dp else 37.dp),description=if(now.playing)"Pause" else "Play")
        }
        GlyphButton("next","Next track",enabled=now.canNext){actions.transport("next")}
        GlyphButton(if(now.repeat==1)"repeatOne" else "repeat",when(now.repeat){1->"Repeat one";2->"Repeat all";else->"Repeat off"},active=now.repeat!=0,enabled=now.canRepeat){actions.transport("repeat")}
    }
}

@Composable
private fun TabletopBottom(state:ReplayUiState,actions:ReplayActions,lyrics:Boolean,
    layout:AdaptiveLayoutPolicy.LowerPanel,library:Boolean,onPanel:(Boolean)->Unit,
    onBack:()->Unit,onLyrics:()->Unit,onQueue:()->Unit){
    Surface(color=MaterialTheme.colorScheme.surfaceContainer,modifier=Modifier.fillMaxSize()){
        when(layout){
            AdaptiveLayoutPolicy.LowerPanel.CONTROLS -> TabletopControls(state,actions,lyrics,onBack,onLyrics,onQueue,Modifier.fillMaxSize(),true)
            AdaptiveLayoutPolicy.LowerPanel.STACKED -> Column(Modifier.fillMaxSize()){
                TabletopControls(state,actions,lyrics,onBack,onLyrics,onQueue,Modifier.fillMaxWidth(),false)
                HorizontalDivider()
                Box(Modifier.weight(1f).fillMaxWidth()){
                    TabletopBrowse(state,actions,library,onPanel)
                }
            }
            AdaptiveLayoutPolicy.LowerPanel.SIDE_BY_SIDE -> Row(Modifier.fillMaxSize()){
                TabletopControls(state,actions,lyrics,onBack,onLyrics,onQueue,Modifier.weight(1f).fillMaxHeight(),true)
                Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                Box(Modifier.weight(1f).fillMaxHeight()){
                    TabletopBrowse(state,actions,library,onPanel)
                }
            }
        }
    }
}

@Composable
private fun TabletopBrowse(state:ReplayUiState,actions:ReplayActions,library:Boolean,onPanel:(Boolean)->Unit){
    var search by rememberSaveable{mutableStateOf("")}
    var searchOpen by remember{mutableStateOf(false)}
    val tracks=state.tracks
    val playingId by remember(state){derivedStateOf{state.now.id}}
    val queueSize by remember(state){derivedStateOf{state.now.queueSize}}
    val rows=remember(tracks,search,library){
        if(!library)return@remember emptyList<Track>()
        val words=search.trim().split(Regex("\\s+")).filter{it.isNotBlank()}
        if(words.isEmpty())tracks else tracks.filter{t->words.all{q->listOf(t.title,t.artist,t.album,t.albumArtist,t.name).any{it.contains(q,ignoreCase=true)}}}
    }
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
            TextButton(onClick={onPanel(false)},colors=ButtonDefaults.textButtonColors(contentColor=if(!library)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)){
                Text("Queue",fontWeight=if(!library)FontWeight.Bold else FontWeight.Normal)
            }
            TextButton(onClick={onPanel(true)},colors=ButtonDefaults.textButtonColors(contentColor=if(library)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)){
                Text("Library",fontWeight=if(library)FontWeight.Bold else FontWeight.Normal)
            }
            Text((if(library)rows.size else queueSize).toString(),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            if(library)GlyphButton("search","Search library"){searchOpen=true}
        }
        if(library){
            if(rows.isEmpty())Text("No matching tracks",Modifier.padding(12.dp),style=MaterialTheme.typography.bodySmall)
            else LazyColumn(Modifier.weight(1f).fillMaxWidth()){
                items(rows,key={it.key}){t->
                    Row(Modifier.fillMaxWidth().background(if(playingId==t.key)MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                        .clickable{val index=rows.indexOf(t);if(index>=0)actions.play(rows,index)}
                        .padding(horizontal=10.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Cover(t,state.artRevision,Modifier.size(36.dp))
                        Column(Modifier.weight(1f)){
                            Text(t.title,style=MaterialTheme.typography.bodyMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(t.artist,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                        FormatBadge(t.formatLabel)
                        GlyphButton("more","Track options"){actions.trackOptions(t,null)}
                    }
                }
            }
        }else QueueItems(state,actions,Modifier.weight(1f).fillMaxWidth(),compact=true)
    }
    if(searchOpen)AlertDialog(onDismissRequest={searchOpen=false},title={Text("Search library")},text={
        OutlinedTextField(value=search,onValueChange={search=it},singleLine=true,modifier=Modifier.fillMaxWidth(),placeholder={Text("Title, artist or album")})
    },confirmButton={TextButton(onClick={searchOpen=false}){Text("Done")}},dismissButton={TextButton(onClick={search="";searchOpen=false}){Text("Clear")}})
}

@Composable
private fun TabletopControls(state:ReplayUiState,actions:ReplayActions,lyrics:Boolean,onBack:()->Unit,onLyrics:()->Unit,onQueue:()->Unit,
    modifier:Modifier,scroll:Boolean){
    val now=state.now
    Surface(color=MaterialTheme.colorScheme.surfaceContainer,modifier=modifier){
        Column(Modifier.fillMaxWidth().then(if(scroll)Modifier.verticalScroll(rememberScrollState())else Modifier).padding(horizontal=12.dp,vertical=4.dp),
            verticalArrangement=Arrangement.spacedBy(2.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                GlyphButton("down","Return to library",onClick=onBack)
                Column(Modifier.weight(1f).padding(horizontal=4.dp)){
                    Text(now.title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        Text(now.artist.ifBlank{"Unknown artist"},Modifier.weight(1f,fill=false),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                        now.track?.let{FormatBadge(it.formatLabel)}
                    }
                }
                TextButton(onClick=onLyrics){Text(if(lyrics)"Artwork" else "Lyrics")}
                now.track?.let{track->GlyphButton("more","Track options"){actions.trackOptions(track,null)}}
                GlyphButton("queue","Playback queue",enabled=now.queueSize>0,onClick=onQueue)
            }
            PlaybackProgress(now,actions,compact=true)
            PlaybackTransport(now,actions,compact=true)
        }
    }
}

@Composable
private fun LyricsScreen(state:ReplayUiState, actions:ReplayActions,onBack:()->Unit,embedded:Boolean=false,onExpand:(()->Unit)?=null,expanded:Boolean=false,
    look:LyricsLook=LyricsLook(),onAppearance:()->Unit={},tabletop:Boolean=false){
    val now=state.now
    val revision by Lyrics.revision.collectAsState()
    val key=now.id
    var data by remember(key){mutableStateOf(LyricUi())}
    LaunchedEffect(key,revision){
        data=withContext(Dispatchers.IO){if(key.isBlank())LyricUi(status="Nothing playing")else Lyrics.snapshot(key)}
    }
    val doc=data.lyrics
    val listState=androidx.compose.foundation.lazy.rememberLazyListState()
    var follow by rememberSaveable(key){mutableStateOf(true)}
    var settings by remember{mutableStateOf(false)}
    val position=(now.position+data.offset).coerceAtLeast(0)
    val active=doc?.active(position)?:-1
    val colors=MaterialTheme.colorScheme
    val connection=remember(key){
        object:NestedScrollConnection{
            override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset{
                if(source==NestedScrollSource.UserInput&&available.y!=0f)follow=false
                return Offset.Zero
            }
        }
    }
    val viewport by remember(listState){derivedStateOf{listState.layoutInfo.viewportSize.height}}
    LaunchedEffect(key,active,follow,viewport,look){
        if(follow&&active>=0&&viewport>0){
            // Bring the active line itself into view, even with large wrapped text.
            // A negative scroll offset leaves room for preceding context.
            listState.animateScrollToItem(active,-viewport/4)
        }
    }
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=Alignment.CenterVertically){
            if(!tabletop)GlyphButton("down","Close lyrics",onClick=onBack)
            Column(Modifier.weight(1f).padding(horizontal=8.dp)){
                if(!tabletop){
                    Text(now.title.ifBlank{"Lyrics"},style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(now.artist,style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                if(data.source.isNotBlank()&&doc!=null)Text(data.source+" · "+when(doc.precision){2->"Word / syllable sync";1->"Line sync";else->"Plain text"},style=MaterialTheme.typography.labelSmall,color=colors.primary)
                else if(tabletop)Text("Lyrics",style=MaterialTheme.typography.titleMedium)
            }
            if(onExpand!=null)TextButton(onClick=onExpand){Text(if(expanded)"Split" else "Full")}
            Box{
                GlyphButton("more","Lyrics options"){settings=true}
                DropdownMenu(expanded=settings,onDismissRequest={settings=false}){
                    DropdownMenuItem(text={Text("Lyrics appearance")},onClick={settings=false;onAppearance()})
                    DropdownMenuItem(text={Text("Lyrics settings")},onClick={settings=false;actions.lyricsSettings()})
                    if(data.canFetch)DropdownMenuItem(text={Text("Search providers again")},onClick={settings=false;actions.fetchLyrics(key)})
                    if(doc!=null&&doc.precision>0){
                        DropdownMenuItem(text={Text("Lyrics offset: ${data.offset} ms")},onClick={settings=false})
                        DropdownMenuItem(text={Text("Earlier by 250 ms")},onClick={actions.adjustLyrics(key,250)})
                        DropdownMenuItem(text={Text("Later by 250 ms")},onClick={actions.adjustLyrics(key,-250)})
                        DropdownMenuItem(text={Text("Reset offset")},onClick={settings=false;actions.adjustLyrics(key,0,true)})
                    }
                }
            }
        }
        if(doc==null||doc.lines.isEmpty()){
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(if(tabletop)8.dp else 24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                Text(data.status,style=MaterialTheme.typography.bodyLarge,textAlign=TextAlign.Center)
                if(data.canFetch)TextButton(onClick={actions.fetchLyrics(key)}){Text("Search online")}
                TextButton(onClick={actions.lyricsSettings()}){Text("Lyrics settings")}
            }
        }else{
            Box(Modifier.weight(1f).fillMaxWidth()){
                LazyColumn(state=listState,modifier=Modifier.fillMaxSize().nestedScroll(connection),
                    horizontalAlignment=Alignment.CenterHorizontally,
                    contentPadding=PaddingValues(horizontal=if(tabletop)16.dp else 24.dp,vertical=if(tabletop)16.dp else 52.dp),
                    verticalArrangement=Arrangement.spacedBy(look.gap(tabletop))){
                    items(doc.lines.size,key={it}){i->
                        val line=doc.lines[i];val selected=i==active
                        val dim=if(doc.precision==0||selected)colors.onSurface else if(i<active)colors.onSurfaceVariant.copy(alpha=.55f) else colors.onSurfaceVariant
                        val annotated=buildAnnotatedString{
                            if(selected&&line.parts.isNotEmpty()){
                                for(part in line.parts){
                                    val passed=position>=part.start
                                    withStyle(SpanStyle(color=if(passed)colors.primary else colors.onSurfaceVariant)){append(part.text)}
                                }
                            }else withStyle(SpanStyle(color=if(selected)colors.primary else dim)){append(line.text)}
                        }
                        Text(annotated,Modifier.fillMaxWidth(look.width/100f).clip(RoundedCornerShape(8.dp))
                            .clickable(enabled=line.start>=0&&now.canSeek){follow=true;actions.seek(key,(line.start-data.offset).coerceAtLeast(0))},
                            style=look.style(if(selected)MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall,selected))
                    }
                }
                if(!follow&&doc.precision>0)Button(onClick={follow=true},modifier=Modifier.align(Alignment.BottomCenter).padding(10.dp)){Text("Return to current line")}
            }
        }
        if(!embedded)Surface(color=colors.surfaceContainer,modifier=Modifier.fillMaxWidth()){
            Column(Modifier.padding(horizontal=16.dp,vertical=6.dp)){
                var drag by remember(key){mutableStateOf<Float?>(null)}
                Slider(value=drag?:ratio(now.position,now.duration),onValueChange={drag=it},onValueChangeFinished={
                    drag?.let{if(now.duration>0)actions.seek(key,(it*now.duration.toDouble()).toLong())};drag=null
                },enabled=now.canSeek&&now.duration>0)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                    Text(clock(now.position),style=MaterialTheme.typography.labelMedium)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        GlyphButton("previous","Previous track",enabled=now.canPrevious){actions.transport("previous")}
                        FilledIconButton(onClick={actions.transport("play")},enabled=now.canPlay){Glyph(if(now.playing)"pause" else "play",colors.onPrimary,Modifier.size(24.dp))}
                        GlyphButton("next","Next track",enabled=now.canNext){actions.transport("next")}
                    }
                    Text(clock(now.duration),style=MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
@Composable
private fun QueueScreen(state:ReplayUiState,actions:ReplayActions,onBack:()->Unit,embedded:Boolean=false){
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){
            GlyphButton("back","Back",onClick=onBack)
            Column(Modifier.weight(1f)){
                Text("Playback queue",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                Text("${state.queue.size} tracks",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        QueueItems(state,actions,Modifier.weight(1f).fillMaxWidth())
        if(!embedded)MiniPlayer(state,actions,onOpen=onBack,onQueue=onBack)
    }
}
@Composable
private fun QueueItems(state:ReplayUiState,actions:ReplayActions,modifier:Modifier,compact:Boolean=false){
    val index by remember{derivedStateOf{state.now.index}}
    val listState=androidx.compose.foundation.lazy.rememberLazyListState()
    val queue=state.queue
    LaunchedEffect(queue.isEmpty()){
        if(queue.isNotEmpty())listState.scrollToItem(index.coerceIn(0,queue.lastIndex))
    }
    if(queue.isEmpty())Box(modifier,contentAlignment=Alignment.Center){
        if(compact)Text("Queue is empty",style=MaterialTheme.typography.bodySmall)
        else EmptyLibrary("Queue is empty","Play a collection to add tracks to your queue.")
    }
    else LazyColumn(modifier,state=listState){
        // Same media ID can legitimately appear more than once in a queue.
        items(queue,key={"${it.index}/${it.id}"}){q->
            var menu by remember{mutableStateOf(false)}
            val active=q.index==index
            Row(Modifier.fillMaxWidth().background(if(active)MaterialTheme.colorScheme.primaryContainer else Color.Transparent).clickable{actions.jumpQueue(q.index,q.id)}.padding(horizontal=if(compact)8.dp else 16.dp,vertical=if(compact)2.dp else 8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Text("${q.index+1}",Modifier.width(if(compact)24.dp else 32.dp),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Cover(q.track,state.artRevision,Modifier.size(if(compact)36.dp else 48.dp))
                Column(Modifier.weight(1f)){
                    Text(q.title,style=if(compact)MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(q.artist,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                if(active)Glyph("playing",MaterialTheme.colorScheme.primary)
                Box{
                    GlyphButton("more","Queue options",enabled=state.queueEditable){menu=true}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        DropdownMenuItem(text={Text("Move up")},enabled=q.index>0,onClick={menu=false;actions.editQueue(q.index,q.id,"up")})
                        DropdownMenuItem(text={Text("Move down")},enabled=q.index<queue.lastIndex,onClick={menu=false;actions.editQueue(q.index,q.id,"down")})
                        DropdownMenuItem(text={Text("Remove from queue")},onClick={menu=false;actions.editQueue(q.index,q.id,"remove")})
                    }
                }
            }
        }
    }
}
@Composable
private fun SourcePicker(picker:SourcePickerUi,actions:ReplayActions){
    var query by remember(picker.topicChat?.id){mutableStateOf("")}
    val choices=remember(picker.choices,picker.selected,query,picker.topicChat){
        (picker.selected.mapValues{ChatChoice(it.key,it.value)}+picker.choices.associateBy{it.id}).values
            .filter{if(picker.topicChat!=null)it.id.chat==picker.topicChat.id.chat&&it.id.topic!=WHOLE_CHAT else it.id.topic==WHOLE_CHAT||it.id in picker.selected}
            .filter{it.name.contains(query.trim(),ignoreCase=true)}
            .sortedWith(compareByDescending<ChatChoice>{it.id in picker.selected}.thenBy{it.name.lowercase(Locale.ROOT)})
    }
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){
            GlyphButton("back","Back",enabled=!picker.saving){if(picker.topicChat!=null)actions.closeTopics() else actions.closeSources()}
            Column(Modifier.weight(1f)){
                Text(picker.topicChat?.name?:"Music sources",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                Text("${picker.selected.size} selected",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick={actions.saveSources()},enabled=!picker.loading&&!picker.saving){Text("Save")}
        }
        Text(if(picker.topicChat!=null)"Choose individual topics. Selecting one replaces the whole-group selection." else "Select a whole group or channel, or open Topics to index only the conversations you want.",Modifier.padding(horizontal=16.dp,vertical=8.dp),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(value=query,onValueChange={query=it},modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp),singleLine=true,shape=RoundedCornerShape(18.dp),placeholder={Text(if(picker.topicChat!=null)"Find topic" else "Find chat by title")},leadingIcon={Glyph("search",MaterialTheme.colorScheme.onSurfaceVariant)},trailingIcon={if(picker.topicChat==null)GlyphButton("search","Search known Telegram chats",enabled=query.isNotBlank()&&!picker.loading&&!picker.saving){actions.searchChats(query)}})
        if(picker.topicChat==null)Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton(onClick={actions.loadChats(false)},enabled=!picker.loading&&!picker.saving,modifier=Modifier.weight(1f)){Text("More chats")}
            OutlinedButton(onClick={actions.loadChats(true)},enabled=!picker.loading&&!picker.saving,modifier=Modifier.weight(1f)){Text("Archived")}
        }
        if(picker.loading||picker.saving)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(picker.error.isNotBlank())Text(picker.error,Modifier.padding(16.dp),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
        if(choices.isEmpty()&&!picker.loading)Text(if(picker.topicChat!=null)"No matching topics." else "No matching groups or channels. Try the search button or load more chats.",Modifier.padding(20.dp),style=MaterialTheme.typography.bodyMedium)
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(vertical=6.dp)){
            items(choices,key={it.id.id}){choice->
                val selected=choice.id in picker.selected
                Row(Modifier.fillMaxWidth().clickable(enabled=!picker.saving){actions.toggleSource(choice)}.padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),contentAlignment=Alignment.Center){Glyph("folder",MaterialTheme.colorScheme.onSurfaceVariant)}
                    Column(Modifier.weight(1f)){
                        Text(choice.name,maxLines=3,overflow=TextOverflow.Ellipsis)
                        Text(if(choice.id.topic==WHOLE_CHAT)"Entire chat" else "Topic",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if(choice.canTopics&&choice.id.topic==WHOLE_CHAT)TextButton(onClick={actions.openTopics(choice)},enabled=!picker.loading&&!picker.saving){Text("Topics")}
                    Checkbox(checked=selected,onCheckedChange={actions.toggleSource(choice)},enabled=!picker.saving)
                }
            }
        }
    }
}

@Composable
private fun GlyphButton(name:String,label:String,active:Boolean=false,enabled:Boolean=true,onClick:()->Unit){
    IconButton(onClick=onClick,enabled=enabled,modifier=Modifier.semantics{contentDescription=label}){
        Glyph(name,if(!enabled)MaterialTheme.colorScheme.onSurface.copy(alpha=.30f)else if(active)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
    }
}
// Original, resolution-independent glyphs; no icon-font or imported graphical assets.
@Composable
private fun Glyph(name:String,color:Color,modifier:Modifier=Modifier.size(24.dp),description:String?=null){
    Canvas(modifier.then(if(description!=null)Modifier.semantics{contentDescription=description}else Modifier)){
        val sx=size.width/24f;val sy=size.height/24f;val sw=minOf(sx,sy)*1.8f
        fun p(x:Float,y:Float)=Offset(x*sx,y*sy)
        fun line(x:Float,y:Float,xx:Float,yy:Float)=drawLine(color,p(x,y),p(xx,yy),sw,cap=androidx.compose.ui.graphics.StrokeCap.Round)
        fun poly(vararg coords:Float,fill:Boolean=false){
            val path=Path().apply{moveTo(coords[0]*sx,coords[1]*sy);for(i in 2 until coords.size step 2)lineTo(coords[i]*sx,coords[i+1]*sy);if(fill)close()}
            if(fill)drawPath(path,color)else drawPath(path,color,style=Stroke(sw,cap=androidx.compose.ui.graphics.StrokeCap.Round,join=androidx.compose.ui.graphics.StrokeJoin.Round))
        }
        fun rect(x:Float,y:Float,w:Float,h:Float,fill:Boolean=false){if(fill)drawRect(color,p(x,y),Size(w*sx,h*sy))else drawRect(color,p(x,y),Size(w*sx,h*sy),style=Stroke(sw))}
        fun circle(x:Float,y:Float,r:Float,fill:Boolean=false){if(fill)drawCircle(color,r*minOf(sx,sy),p(x,y))else drawCircle(color,r*minOf(sx,sy),p(x,y),style=Stroke(sw))}
        when(name){
            "play" -> poly(7f,4f,20f,12f,7f,20f,fill=true)
            "pause" -> {rect(6f,4f,4f,16f,true);rect(14f,4f,4f,16f,true)}
            "previous" -> {rect(4f,5f,3f,14f,true);poly(19f,5f,7f,12f,19f,19f,fill=true)}
            "next" -> {rect(17f,5f,3f,14f,true);poly(5f,5f,17f,12f,5f,19f,fill=true)}
            "shuffle" -> {poly(3f,5f,7f,5f,18f,19f,21f,19f);poly(17f,15f,21f,19f,17f,23f);poly(3f,19f,7f,19f,10f,15f);poly(14f,9f,18f,5f,21f,5f);poly(17f,1f,21f,5f,17f,9f)}
            "repeat","repeatOne" -> {poly(4f,10f,4f,6f,20f,6f);poly(16f,2f,20f,6f,16f,10f);poly(20f,14f,20f,18f,4f,18f);poly(8f,14f,4f,18f,8f,22f);if(name=="repeatOne"){poly(10f,11f,12f,9f,12f,15f)}}
            "home" -> {poly(3f,11f,12f,3f,21f,11f);poly(5f,10f,5f,21f,10f,21f,10f,15f,14f,15f,14f,21f,19f,21f,19f,10f)}
            "music" -> {poly(9f,17f,9f,5f,20f,3f,20f,15f);circle(6.5f,18.5f,3f,true);circle(17.5f,16.5f,3f,true);line(9f,8f,20f,6f)}
            "albums" -> {rect(3f,4f,16f,16f);line(22f,7f,22f,22f);line(6f,22f,22f,22f);circle(11f,12f,5f);circle(11f,12f,1f,true)}
            "folder" -> poly(3f,5f,10f,5f,13f,8f,21f,8f,21f,20f,3f,20f,3f,5f)
            "queue" -> {line(3f,5f,20f,5f);line(3f,11f,16f,11f);line(3f,17f,12f,17f);poly(17f,15f,22f,18f,17f,21f,fill=true)}
            "back" -> {poly(10f,4f,2f,12f,10f,20f);line(3f,12f,22f,12f)}
            "down" -> poly(5f,8f,12f,15f,19f,8f)
            "chevron" -> poly(9f,5f,16f,12f,9f,19f)
            "more" -> {circle(12f,5f,1.7f,true);circle(12f,12f,1.7f,true);circle(12f,19f,1.7f,true)}
            "search" -> {circle(10f,10f,6.5f);line(15f,15f,21f,21f)}
            "close" -> {line(5f,5f,19f,19f);line(19f,5f,5f,19f)}
            "plus" -> {line(12f,4f,12f,20f);line(4f,12f,20f,12f)}
            "sort" -> {line(3f,5f,19f,5f);line(3f,12f,15f,12f);line(3f,19f,10f,19f)}
            "sync" -> {poly(3f,11f,5f,6f,10f,3f,16f,4f,20f,8f,20f,10f);poly(15f,9f,20f,10f,22f,5f);poly(21f,13f,19f,18f,14f,21f,8f,20f,4f,16f,4f,14f);poly(2f,19f,4f,14f,9f,15f)}
            "playing" -> {line(5f,10f,5f,17f);line(12f,5f,12f,21f);line(19f,8f,19f,19f)}
        }
    }
}
