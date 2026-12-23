package replay.watch

import android.os.Bundle
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.border
import java.text.SimpleDateFormat
import java.util.Date
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import replay.wire.WatchWire
import replay.wire.WatchArtwork
import java.util.Locale
import kotlin.math.abs

private val mint=Color(0xFFA2D4C5)
private val surface=Color(0xFF1A2622)
private val inactive=Color(0xFF81968E)
private val fg=Color(0xFFEBF3EF)

class WatchActivity:ComponentActivity(){
    private lateinit var remote:WatchRemote
    private var ambient by mutableStateOf(false)
    private var ambientTick by mutableLongStateOf(System.currentTimeMillis())
    private var request by mutableStateOf(0 to "now")
    private var started=false
    private val ambientObserver by lazy{AmbientLifecycleObserver(this,object:AmbientLifecycleObserver.AmbientLifecycleCallback{
        override fun onEnterAmbient(ambientDetails:AmbientLifecycleObserver.AmbientDetails){
            ambient=true;ambientTick=System.currentTimeMillis()
        }
        override fun onUpdateAmbient(){ambientTick=System.currentTimeMillis()}
        override fun onExitAmbient(){ambient=false;if(started)remote.attach()}
    })}
    private fun route(intent:Intent?){val s=intent?.getStringExtra("screen")?:return;if(s in listOf("now","volume","queue","recent","playlists"))request=(request.first+1) to s}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        remote=WatchRemote.get(this)
        route(intent)
        lifecycle.addObserver(ambientObserver)
        setContent{
            MaterialTheme(colorScheme=darkColorScheme(primary=mint,background=Color.Black,surface=surface,onSurface=fg)){
                Surface(modifier=Modifier.fillMaxSize(),color=Color.Black){
                    // Ambient replaces the interactive screen, suspending its graphical position ticker.
                    WatchContent(remote,request,ambient,ambientTick)
                }
            }
        }
        val prefs=getSharedPreferences("watch_ui",MODE_PRIVATE)
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED&&!prefs.getBoolean("asked_notifications",false)){
            prefs.edit().putBoolean("asked_notifications",true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),701)
        }
    }
    override fun onNewIntent(intent:Intent){super.onNewIntent(intent);setIntent(intent);route(intent)}
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<String>,grantResults:IntArray){super.onRequestPermissionsResult(requestCode,permissions,grantResults);SurfaceHub.refreshNotification()}
    override fun onStart(){super.onStart();started=true;if(!ambient)remote.attach();SurfaceHub.refresh()}
    override fun onStop(){started=false;remote.detach();super.onStop()}
}

@Composable
private fun AmbientScreen(tick:Long){
    val ctx=LocalContext.current
    // Event-driven snapshot is shared with the indicator, tiles and complications.
    val s=SurfaceHub.display
    val setting=WatchSettings.ambient(ctx)
    val show=setting==2||setting==1&&s.playing
    val clock=remember(tick){SimpleDateFormat("HH:mm",Locale.getDefault()).format(Date(tick))}
    Column(Modifier.fillMaxSize().background(Color.Black).padding(horizontal=20.dp,vertical=12.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
        Text(clock,color=Color(0xFFB7C7BF),fontSize=12.sp)
        if(show&&s.key.isNotBlank()){
            Spacer(Modifier.height(6.dp))
            Label(s.title,Color(0xFFBBCDC4),maxLines=2)
            Label(s.artist,Color(0xFF899C93),true)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement=Arrangement.spacedBy(7.dp),verticalAlignment=Alignment.CenterVertically){
                AmbientControl(R.drawable.ic_previous,"Previous",s.transport("previous"),42)
                AmbientControl(if(s.playing)R.drawable.ic_pause else R.drawable.ic_play,if(s.playing)"Pause" else "Play",s.transport(if(s.playing)"pause" else "play"),54)
                AmbientControl(R.drawable.ic_next,"Next",s.transport("next"),42)
            }
            Spacer(Modifier.height(10.dp));Label(s.format,Color(0xFF899C93),true)
        }
    }
}
@Composable
private fun AmbientControl(res:Int,label:String,a:SurfaceAction?,size:Int){
    Box(Modifier.size(size.dp).clip(CircleShape).border(1.dp,Color(0xFF758A81),CircleShape).clickable(enabled=a!=null,role=Role.Button){a?.let{SurfaceHub.execute(it){}}},contentAlignment=Alignment.Center){
        Icon(painterResource(res),label,Modifier.size(22.dp),tint=if(a!=null)Color(0xFFA8BDB3)else Color(0xFF46524D))
    }
}

@Composable
private fun WatchContent(r:WatchRemote,request:Pair<Int,String>,ambient:Boolean,ambientTick:Long){
    var screen by rememberSaveable{mutableStateOf("now")}
    var group by rememberSaveable{mutableStateOf("root")}
    var groupTitle by rememberSaveable{mutableStateOf("Library")}
    var pageNo by rememberSaveable{mutableIntStateOf(0)}
    var parentGroup by rememberSaveable{mutableStateOf("root")}
    var parentTitle by rememberSaveable{mutableStateOf("Library")}
    fun library(){screen="library";group="root";groupTitle="Library";parentGroup="root";parentTitle="Library";pageNo=0}
    fun back(){
        if(screen=="library"&&group!="root"){
            group=parentGroup;groupTitle=parentTitle;parentGroup="root";parentTitle="Library";pageNo=0
        }else screen="now"
    }
    BackHandler(screen!="now"&&!ambient){back()}
    LaunchedEffect(request){
        when(request.second){
            "now"->screen="now"
            "volume"->screen="volume"
            "queue"->{screen="queue";pageNo=(r.state.index.coerceAtLeast(0)/WatchWire.PAGE)}
            "recent","playlists"->{library();group=request.second;groupTitle=if(group=="recent")"Recently played" else "Playlists"}
        }
    }
    LaunchedEffect(screen,group,pageNo,r.connected,ambient){
        if(r.connected&&!ambient)when(screen){"library"->r.browse(group,pageNo);"queue"->r.queue(pageNo)}
    }
    // Success/failure notices are visible, but do not permanently cover transport.
    val notice=r.notice
    LaunchedEffect(notice){if(notice.isNotEmpty()){delay(3500);r.clearNotice()}}
    if(ambient){AmbientScreen(ambientTick);return}
    Box(Modifier.fillMaxSize()){
        when(screen){
            "now"->NowScreen(r,{screen="queue";pageNo=(r.state.index.coerceAtLeast(0)/WatchWire.PAGE)},{library()})
            "queue"->PageScreen(r,"Queue",pageNo,{pageNo=it},::back,{},onTrack={row->
                r.command("jump",JSONObject().put("key",row.key).put("index",row.index));screen="now"
            },queue=true)
            "library"->PageScreen(r,groupTitle,pageNo,{pageNo=it},::back,onFolder={row->
                parentGroup=group;parentTitle=groupTitle;group=row.key;groupTitle=row.title;pageNo=0
            },onTrack={row->
                r.command("playGroup",JSONObject().put("group",group).put("key",row.key));screen="now"
            },onPlayAll=if(group !in listOf("root","playlists","sources")){ {r.command("playGroup",JSONObject().put("group",group));screen="now"} }else null,
                localOptions=if(group=="root")listOf("Volume" to {screen="volume"},"Playback options" to {screen="options"},"Watch settings" to {screen="settings"},"DBG" to {screen="debug"})else emptyList())
            "volume"->VolumeScreen(r,::back)
            "options"->OptionScreen(r,::back)
            "settings"->WatchSettingsScreen(::back)
            "debug"->DebugScreen(r,::back)
        }
        if(notice.isNotBlank())Text(notice,Modifier.align(Alignment.BottomCenter).padding(horizontal=20.dp,vertical=5.dp)
            .clip(RoundedCornerShape(12.dp)).background(Color(0xFF283D34)).padding(horizontal=7.dp,vertical=4.dp),
            color=fg,fontSize=10.sp,textAlign=TextAlign.Center,maxLines=2)
    }
}

@Composable
private fun Control(icon:Int,label:String,onClick:()->Unit,modifier:Modifier=Modifier,size:Int=42,enabled:Boolean=true,active:Boolean=false,primary:Boolean=false){
    val color=when{primary&&enabled->mint;active&&enabled->Color(0xFF2C594B);else->surface}
    Box(modifier.size(size.dp).clip(CircleShape).background(color).clickable(enabled=enabled,role=Role.Button,onClick=onClick),contentAlignment=Alignment.Center){
        Icon(painterResource(icon),contentDescription=label,modifier=Modifier.size((if(primary)28 else 22).dp),tint=when{!enabled->inactive.copy(alpha=0.45f);primary->Color(0xFF163F32);active->mint;else->fg})
    }
}
@Composable
private fun Label(text:String,color:Color=fg,small:Boolean=false,modifier:Modifier=Modifier,maxLines:Int=1){
    Text(text,modifier,color=color,fontSize=(if(small)11 else 14).sp,fontWeight=if(small)FontWeight.Normal else FontWeight.Medium,
        textAlign=TextAlign.Center,maxLines=maxLines,overflow=TextOverflow.Ellipsis)
}
@Composable
private fun Pill(text:String,enabled:Boolean=true,onClick:()->Unit){
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(surface).clickable(enabled=enabled,onClick=onClick).padding(horizontal=10.dp,vertical=9.dp),contentAlignment=Alignment.Center){
        Label(text,if(enabled)fg else inactive,small=false,maxLines=2)
    }
}
private fun time(ms:Long):String{
    val sec=ms.coerceAtLeast(0)/1000
    return if(sec>=3600)String.format(Locale.ROOT,"%d:%02d:%02d",sec/3600,sec%3600/60,sec%60)else String.format(Locale.ROOT,"%d:%02d",sec/60,sec%60)
}
@Composable
private fun RotaryVolume(r:WatchRemote,content:@Composable (Modifier)->Unit){
    val focus=remember{FocusRequester()}
    var accumulated by remember{mutableFloatStateOf(0f)}
    var last by remember{mutableLongStateOf(0L)}
    var show by remember{mutableStateOf(false)}
    val view=LocalView.current
    LaunchedEffect(last){if(last>0){show=true;delay(1400);show=false}}
    val modifier=Modifier.focusRequester(focus).onRotaryScrollEvent{
        if(!r.connected)return@onRotaryScrollEvent false
        accumulated+=it.verticalScrollPixels
        val now=SystemClock.elapsedRealtime()
        if(abs(accumulated)>=20f&&now-last>=140){
            r.command("volume",JSONObject().put("delta",if(accumulated>0)1 else -1));accumulated=0f;last=now
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        true
    }.focusable()
    LaunchedEffect(Unit){focus.requestFocus()}
    Box(Modifier.fillMaxSize()){
        content(modifier)
        if(show&&r.connected&&r.state.maxVolume>0){
            val fraction=(r.state.volume.toFloat()/r.state.maxVolume).coerceIn(0f,1f)
            Canvas(Modifier.fillMaxSize().padding(5.dp)){
                val width=5.dp.toPx();val inset=width/2
                val pos=Offset(inset,inset);val arcSize=Size(size.width-width,size.height-width)
                drawArc(Color(0xFF344C43),135f,270f,false,pos,arcSize,style=Stroke(width,cap=StrokeCap.Round))
                if(fraction>0)drawArc(mint,135f,270f*fraction,false,pos,arcSize,style=Stroke(width,cap=StrokeCap.Round))
            }
            Text("Volume ${(fraction*100).toInt()}%",Modifier.align(Alignment.BottomCenter).padding(bottom=6.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF213E35)).padding(horizontal=10.dp,vertical=4.dp),fontSize=10.sp,color=fg)
        }
    }
}
/** One small precomputed image; retain no reference to the original bitmap. */
private object WatchBackground{
    private var key=""
    private var cached:Bitmap?=null
    fun clear(){key="";cached=null}
    fun blurred(hash:String,source:Bitmap):Bitmap?{
        if(hash.isBlank())return null
        if(key==hash)cached?.let{return it}
        val edge=WatchWire.ART_BLUR_EDGE
        val result=runCatching{
            val scaled=Bitmap.createScaledBitmap(source,edge,edge,true)
            val pixels=IntArray(edge*edge)
            try{scaled.getPixels(pixels,0,edge,0,0,edge,edge)}finally{if(scaled!==source)scaled.recycle()}
            WatchArtwork.blur(pixels,edge)
            Bitmap.createBitmap(pixels,edge,edge,Bitmap.Config.ARGB_8888)
        }.getOrNull()
        key=hash;cached=result
        return result
    }
}
@Composable
private fun NowScreen(r:WatchRemote,queue:()->Unit,library:()->Unit){
    val s=r.state
    val context=LocalContext.current
    val artworkMode=WatchSettings.artwork(context)
    val artwork=r.currentArtwork()
    // The blurred cache survives the ambient/interactive composition switch.
    // No continuous blur, extra artwork request, or GPU effect.
    val background=remember(artwork,artworkMode,s.artKey){
        if(artworkMode!=WatchSettings.ART_BLURRED)WatchBackground.clear()
        when(artworkMode){
            WatchSettings.ART_CLEAR->artwork
            WatchSettings.ART_BLURRED->artwork?.let{WatchBackground.blurred(s.artKey,it)}
            else->null
        }
    }
    var tick by remember{mutableLongStateOf(SystemClock.elapsedRealtime())}
    LaunchedEffect(s.received,s.advancing,r.connected){
        tick=SystemClock.elapsedRealtime()
        while(s.advancing&&r.connected){delay(500);tick=SystemClock.elapsedRealtime()}
    }
    val position=s.at(tick)
    var scrub by remember(s.key){mutableStateOf<Float?>(null)}
    RotaryVolume(r){rotary->
        BoxWithConstraints(Modifier.fillMaxSize().then(rotary),contentAlignment=Alignment.Center){
            val compact=maxHeight<210.dp
            if(background!=null&&r.connected&&s.key.isNotBlank()){
                Image(background.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=0.66f)))
            }
            val small=if(compact)38 else 44
            if(!r.connected||s.key.isBlank()){
                Column(Modifier.fillMaxWidth(0.77f).padding(vertical=12.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Image(painterResource(R.drawable.icon),"Replay",Modifier.size(42.dp).clip(CircleShape))
                    Label(if(!r.connected)r.status else if(!s.ready)"Open Replay on phone" else "Nothing playing",maxLines=3)
                    if(r.connected&&s.ready){Pill("Library",onClick=library);Pill("Resume recent"){r.command("resume")}}
                    else {Pill("Retry"){r.retry()};Pill("Menu & DBG",onClick=library)}
                }
            }else{
                Column(Modifier.fillMaxSize().padding(horizontal=10.dp,vertical=if(compact)7.dp else 12.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                    if(background!=null){
                        Column(Modifier.fillMaxWidth(0.82f),horizontalAlignment=Alignment.CenterHorizontally){
                            Text(s.title.ifBlank{"Unknown title"},color=fg,fontWeight=FontWeight.Bold,fontSize=if(compact)13.sp else 15.sp,maxLines=2,overflow=TextOverflow.Ellipsis,lineHeight=15.sp,textAlign=TextAlign.Center)
                            Text(s.artist,color=Color(0xFFBCD2CA),fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis,textAlign=TextAlign.Center)
                        }
                    }else Row(Modifier.fillMaxWidth(if(compact)0.78f else 0.86f),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        if(artwork!=null)Image(artwork.asImageBitmap(),"Album artwork",Modifier.size(if(compact)36.dp else 46.dp).clip(RoundedCornerShape(8.dp)))
                        else Image(painterResource(R.drawable.icon),"Replay",Modifier.size(if(compact)36.dp else 46.dp).clip(RoundedCornerShape(8.dp)))
                        Column(Modifier.weight(1f),horizontalAlignment=Alignment.Start){
                            Text(s.title.ifBlank{"Unknown title"},color=fg,fontWeight=FontWeight.Bold,fontSize=if(compact)13.sp else 15.sp,maxLines=2,overflow=TextOverflow.Ellipsis,lineHeight=15.sp)
                            Text(s.artist,color=inactive,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.height(if(compact)3.dp else 6.dp))
                    Row(horizontalArrangement=Arrangement.spacedBy(7.dp),verticalAlignment=Alignment.CenterVertically){
                        Control(R.drawable.ic_previous,"Previous",{r.command("previous")},size=small,enabled=s.previous)
                        Control(if(s.playing)R.drawable.ic_pause else R.drawable.ic_play,if(s.playing)"Pause" else "Play",{r.command(if(s.playing)"pause" else "play")},size=if(compact)49 else 56,primary=true)
                        Control(R.drawable.ic_next,"Next",{r.command("next")},size=small,enabled=s.next)
                    }
                    if(s.duration>0){
                        Slider(value=scrub?:((position.toDouble()/s.duration).toFloat().coerceIn(0f,1f)),
                            onValueChange={scrub=it},onValueChangeFinished={
                                scrub?.let{r.command("seek",JSONObject().put("key",s.key).put("position",(it*s.duration.toDouble()).toLong()))};scrub=null
                            },enabled=s.seek&&!s.buffering,modifier=Modifier.fillMaxWidth(0.77f).height(25.dp))
                    }else Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(0.78f),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                        Label(time(scrub?.let{(it*s.duration.toDouble()).toLong()}?:position),inactive,true)
                        Label(if(s.error.isNotBlank())"Error" else if(s.buffering)"Buffering" else s.format.ifBlank{"Replay"},mint,true)
                        Label(if(s.duration>0)time(s.duration) else "—",inactive,true)
                    }
                    Spacer(Modifier.height(3.dp))
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically){
                        Control(if(s.favorite)R.drawable.ic_heart else R.drawable.ic_heart_outline,if(s.favorite)"Remove favorite" else "Add favorite",{r.command("favorite",JSONObject().put("key",s.key).put("on",!s.favorite))},size=36,enabled=s.favoriteKnown,active=s.favorite)
                        Control(R.drawable.ic_queue,"Queue",queue,size=36)
                        Control(R.drawable.ic_library,"Library",library,size=36)
                    }
                }
            }
        }
    }
}

@Composable
private fun PageScreen(r:WatchRemote,title:String,page:Int,onPage:(Int)->Unit,back:()->Unit,onFolder:(RemoteRow)->Unit,onTrack:(RemoteRow)->Unit,
                       queue:Boolean=false,onPlayAll:(()->Unit)?=null,localOptions:List<Pair<String,()->Unit>> = emptyList()){
    val data=r.page
    val list=rememberScalingLazyListState(initialCenterItemIndex=0)
    val focus=remember{FocusRequester()};val scope=rememberCoroutineScope()
    LaunchedEffect(Unit){focus.requestFocus()}
    LaunchedEffect(page,title){list.scrollToItem(0)}
    ScalingLazyColumn(modifier=Modifier.fillMaxSize().focusRequester(focus).onRotaryScrollEvent{scope.launch{list.scrollBy(it.verticalScrollPixels)};true}.focusable(),
        state=list,contentPadding=PaddingValues(horizontal=16.dp,vertical=24.dp),autoCentering=null,
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)){
        item{Label(title,mint,maxLines=2)}
        item{Pill("Now playing",onClick=back)}
        if(!r.connected)item{Pill("Reconnect"){r.retry()}}
        else if(r.pageLoading)item{Label("Loading…",inactive,true)}
        else{
            if(onPlayAll!=null&&data.total>0)item{Pill("Play all",onClick=onPlayAll)}
            if(data.rows.isEmpty())item{Label("No items",inactive)}
            items(data.rows){row->
                val active=queue&&row.index==r.state.index&&row.key==r.state.key
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if(active)Color(0xFF28564A)else surface)
                    .clickable{if(row.folder)onFolder(row)else onTrack(row)}.padding(horizontal=10.dp,vertical=9.dp)){
                    Text(row.title.ifBlank{"Unknown title"},color=fg,fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                    if(row.sub.isNotBlank())Text(row.sub,color=inactive,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
            if(data.total>WatchWire.PAGE)item{
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    Control(R.drawable.ic_previous,"Previous page",{onPage(page-1)},enabled=page>0,size=38)
                    Label("${page+1}/${(data.total+WatchWire.PAGE-1)/WatchWire.PAGE}",inactive,true)
                    Control(R.drawable.ic_next,"Next page",{onPage(page+1)},enabled=(page+1)*WatchWire.PAGE<data.total,size=38)
                }
            }
        }
        items(localOptions){option->Pill(option.first,onClick=option.second)}
    }
}
@Composable
private fun VolumeScreen(r:WatchRemote,back:()->Unit){
    RotaryVolume(r){rotary->
        Column(Modifier.fillMaxSize().then(rotary).padding(horizontal=18.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
            Label("Phone volume",mint)
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically){
                Control(R.drawable.ic_minus,"Volume down",{r.command("volume",JSONObject().put("delta",-1))},enabled=r.connected,size=46)
                Label("${r.state.volume}/${r.state.maxVolume}")
                Control(R.drawable.ic_plus,"Volume up",{r.command("volume",JSONObject().put("delta",1))},enabled=r.connected,size=46)
            }
            Spacer(Modifier.height(10.dp));Label("Rotate bezel to adjust",inactive,true)
            Spacer(Modifier.height(10.dp));Pill("Back",onClick=back)
        }
    }
}
@Composable
private fun OptionScreen(r:WatchRemote,back:()->Unit){
    Column(Modifier.fillMaxSize().padding(horizontal=20.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(7.dp,Alignment.CenterVertically)){
        Label("Playback",mint)
        Pill(if(r.state.shuffle)"Shuffle: on" else "Shuffle: off",r.connected&&r.state.key.isNotBlank()){r.command("shuffle",JSONObject().put("on",!r.state.shuffle))}
        Pill("Repeat: "+listOf("off","one","all")[r.state.repeat],r.connected&&r.state.key.isNotBlank()){r.command("repeat",JSONObject().put("mode",(r.state.repeat+1)%3))}
        Pill("Back",onClick=back)
    }
}
@Composable
private fun WatchSettingsScreen(back:()->Unit){
    val ctx=LocalContext.current
    var aod by remember{mutableIntStateOf(WatchSettings.ambient(ctx))}
    var artwork by remember{mutableIntStateOf(WatchSettings.artwork(ctx))}
    var ongoing by remember{mutableStateOf(WatchSettings.ongoing(ctx))}
    ScalingLazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(horizontal=18.dp,vertical=24.dp),autoCentering=null,horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)){
        item{Label("Watch settings",mint)}
        item{Pill("AOD: "+listOf("off","playing","while open")[aod]){aod=(aod+1)%3;WatchSettings.setAmbient(ctx,aod)}}
        item{Pill("Artwork: "+listOf("black","blurred","clear")[artwork]){
            artwork=(artwork+1)%3;WatchSettings.setArtwork(ctx,artwork)
        }}
        item{Pill("Ongoing icon: "+if(ongoing)"on" else "off"){
            ongoing=!ongoing;WatchSettings.setOngoing(ctx,ongoing)
            if(ongoing&&Build.VERSION.SDK_INT>=33&&ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)(ctx as? WatchActivity)?.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),701)
        }}
        item{Label("AOD follows system settings",inactive,true,maxLines=2)}
        item{Pill("Back",onClick=back)}
    }
}
@Composable
private fun DebugScreen(r:WatchRemote,back:()->Unit){
    val d=r.debug
    var pss by remember{mutableLongStateOf(0L)}
    var cpu by remember{mutableIntStateOf(0)}
    LaunchedEffect(Unit){
        var last=SystemClock.elapsedRealtime();var used=android.os.Process.getElapsedCpuTime()
        while(true){
            delay(1500)
            val now=SystemClock.elapsedRealtime();val total=android.os.Process.getElapsedCpuTime()
            cpu=((total-used)*100L/(now-last).coerceAtLeast(1)).toInt()
            pss=android.os.Debug.getPss()/1024
            last=now;used=total
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal=16.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp,Alignment.CenterVertically)){
        Label("Replay Watch ${BuildConfig.VERSION_NAME}",mint,true)
        Label(if(r.connected)"Phone connected" else r.status,fg,true,maxLines=2)
        Label("TX ${d.sent}  RX ${d.received}  errors ${d.failed}",inactive,true)
        Label("Last RTT: ${if(d.lastRtt<0)"—" else "${d.lastRtt} ms"}",inactive,true)
        Label("In ${d.bytesIn/1024} KiB · Out ${d.bytesOut/1024} KiB",inactive,true)
        Label("PSS ${pss} MiB · CPU ${cpu}%",inactive,true)
        Label(SurfaceHub.debugLine(),inactive,true,maxLines=2)
        Pill("Back",onClick=back)
    }
}
