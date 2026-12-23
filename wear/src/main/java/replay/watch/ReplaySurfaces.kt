package replay.watch

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.util.Base64
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.UUID

/** A tile request can be repeated after a reload; persist a small consumed-ID ring. */
private object TileClicks {
    fun id(a:SurfaceAction)= "rw1:"+UUID.randomUUID()+":"+Base64.encodeToString(a.encode().toByteArray(Charsets.UTF_8),Base64.URL_SAFE or Base64.NO_WRAP)
    @Synchronized fun consume(c:Context,id:String):SurfaceAction?{
        if(!id.startsWith("rw1:")||id.length>2200)return null
        val parts=id.split(':',limit=3);if(parts.size!=3)return null
        val uuid=parts[1];if(runCatching{UUID.fromString(uuid).toString()==uuid}.getOrDefault(false).not())return null
        val a=runCatching{SurfaceAction.decode(String(Base64.decode(parts[2],Base64.URL_SAFE or Base64.NO_WRAP),Charsets.UTF_8))}.getOrNull()?:return null
        val prefs=c.getSharedPreferences("tile_clicks",Context.MODE_PRIVATE)
        val old=prefs.getString("consumed","").orEmpty().split(',').filter{it.isNotBlank()}
        if(uuid in old)return null
        // Record before executing; never replay a mutating command after a process restart.
        if(!prefs.edit().putString("consumed",(old+uuid).takeLast(32).joinToString(",")).commit())return null
        return a
    }
}

abstract class ReplayBaseTile:TileService(){
    protected abstract val mode:String
    private val mint=0xFFA2D4C5.toInt()
    private val dark=0xFF20352F.toInt()
    private val muted=0xFF9AAFA5.toInt()
    private fun text(value:String,size:Float,color:Int=Color.WHITE,lines:Int=1)=LayoutElementBuilders.Text.Builder()
        .setText(value).setMaxLines(lines)
        .setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(DimensionBuilders.sp(size)).setColor(ColorBuilders.argb(color)).build()).build()
    private fun gap(h:Float)=LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(h)).build()
    private fun space(w:Float)=LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(w)).build()
    private fun launch(screen:String):ModifiersBuilders.Clickable{
        val a=ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(WatchActivity::class.java.name)
            .addKeyToExtraMapping("screen",ActionBuilders.AndroidStringExtra.Builder().setValue(screen).build()).build()
        return ModifiersBuilders.Clickable.Builder().setId("open-$screen").setOnClick(ActionBuilders.LaunchAction.Builder().setAndroidActivity(a).build()).build()
    }
    private fun action(a:SurfaceAction?)=a?.let{ModifiersBuilders.Clickable.Builder().setId(TileClicks.id(it)).setOnClick(ActionBuilders.LoadAction.Builder().build()).build()}
    private fun button(label:String,width:Float,height:Float,click:ModifiersBuilders.Clickable?,primary:Boolean=false,image:String?=null):LayoutElementBuilders.Box{
        val modifiers=ModifiersBuilders.Modifiers.Builder().setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(label).build()).setBackground(ModifiersBuilders.Background.Builder()
            .setColor(ColorBuilders.argb(if(primary&&click!=null)mint else dark)).setCorner(ModifiersBuilders.Corner.Builder().setRadius(DimensionBuilders.dp(height/2)).build()).build())
        if(click!=null)modifiers.setClickable(click)
        val tint=if(primary&&click!=null)0xFF133C31.toInt()else if(click!=null)Color.WHITE else muted
        val b=LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.dp(width)).setHeight(DimensionBuilders.dp(height)).setModifiers(modifiers.build())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
        // Primary transport uses graphite-on-mint resources; secondary icons are white.
        if(image!=null)b.addContent(LayoutElementBuilders.Image.Builder().setResourceId(image).setWidth(DimensionBuilders.dp(22f)).setHeight(DimensionBuilders.dp(22f)).build())
        else b.addContent(text(label,if(primary)17f else 12f,tint))
        return b.build()
    }
    private fun artwork(s:SurfaceSnapshot):LayoutElementBuilders.Box{
        val id=if(SurfaceHub.imageBytes(s.artKey)!=null)"art-${s.artKey}" else "logo"
        return LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.dp(42f)).setHeight(DimensionBuilders.dp(42f))
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(launch("now")).build())
            .addContent(LayoutElementBuilders.Image.Builder().setResourceId(id).setWidth(DimensionBuilders.dp(42f)).setHeight(DimensionBuilders.dp(42f)).build()).build()
    }
    private fun buildTile(result:String=""):TileBuilders.Tile{
        val s=SurfaceHub.snapshot()
        val c=LayoutElementBuilders.Column.Builder().setWidth(DimensionBuilders.dp(148f)).setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        when(mode){
            "now"->{
                c.addContent(text("Now playing",11f,mint)).addContent(gap(2f))
                if(s.key.isNotBlank()){
                    val meta=LayoutElementBuilders.Column.Builder().setWidth(DimensionBuilders.dp(99f)).setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
                        .addContent(text(s.title.ifBlank{"Replay"}.take(42),13f,Color.WHITE,2)).addContent(text(s.artist.take(25),10f,muted)).build()
                    c.addContent(LayoutElementBuilders.Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER).addContent(artwork(s)).addContent(space(5f)).addContent(meta).build()).addContent(gap(5f))
                    c.addContent(LayoutElementBuilders.Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                        .addContent(button("Previous",46f,48f,action(s.transport("previous")),image="prev"))
                        .addContent(space(3f)).addContent(button(if(s.playing)"Pause" else "Play",48f,48f,action(s.transport(if(s.playing)"pause" else "play")),true,if(s.playing)"pause-dark" else "play-dark"))
                        .addContent(space(3f)).addContent(button("Next",46f,48f,action(s.transport("next")),image="next")).build())
                    c.addContent(gap(3f)).addContent(button(if(s.favorite)"♥  Favorite" else "♡  Favorite",122f,44f,action(s.transport("favorite"))))
                }else{c.addContent(gap(8f)).addContent(text(if(s.ready)"Nothing playing" else "Phone unavailable",13f,muted,2)).addContent(gap(9f))
                    .addContent(button("Resume",132f,40f,action(s.resume()),true)).addContent(gap(4f)).addContent(button("Open Replay",132f,40f,launch("now")))}
            }
            "quick"->{
                c.addContent(text("Quick play",13f,mint)).addContent(gap(3f))
                c.addContent(LayoutElementBuilders.Row.Builder().addContent(button("Shuffle",70f,52f,action(s.group("all",shuffle=true)))).addContent(space(6f)).addContent(button("Favorites",70f,52f,action(s.group("favorites")))).build()).addContent(gap(6f))
                c.addContent(LayoutElementBuilders.Row.Builder().addContent(button("Resume",70f,52f,action(s.resume()))).addContent(space(6f)).addContent(button("Playlists",70f,52f,launch("playlists"))).build())
            }
            else->{
                val queue=mode=="queue";val rows=if(queue)s.queue else s.recent
                c.addContent(text(if(queue)"Up next" else "Recently played",13f,mint)).addContent(gap(5f))
                if(rows.isEmpty())c.addContent(text(if(s.node.isBlank())"Phone unavailable" else "No items",13f,muted,2)).addContent(gap(12f))
                for(r in rows.take(2)){
                    val click=action(if(queue)s.jump(r)else s.group("recent",r.key))
                    c.addContent(button(r.title.take(32),144f,44f,click)).addContent(gap(4f))
                }
                c.addContent(button(if(queue)"Open queue" else "History",126f,44f,launch(if(queue)"queue" else "recent")))
            }
        }
        if(result.isNotBlank())c.addContent(text(result,10f,muted))
        val root=LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER).addContent(c.build()).build()
        val version=if(mode=="now"&&SurfaceHub.imageBytes(s.artKey)!=null)"art-${s.artKey}" else "base"
        return TileBuilders.Tile.Builder().setResourcesVersion(version).setTileTimeline(TimelineBuilders.Timeline.Builder().addTimelineEntry(
            TimelineBuilders.TimelineEntry.Builder().setLayout(LayoutElementBuilders.Layout.Builder().setRoot(root).build()).build()).build()).build()
    }
    override fun onTileRequest(requestParams:RequestBuilders.TileRequest):ListenableFuture<TileBuilders.Tile>{
        val a=TileClicks.consume(this,requestParams.currentState.lastClickableId)
        if(a==null)return Futures.immediateFuture(buildTile())
        val future=SettableFuture.create<TileBuilders.Tile>()
        SurfaceHub.execute(a){ok->future.set(buildTile(if(ok)"" else "Try again"))}
        return future
    }
    override fun onTileResourcesRequest(requestParams:RequestBuilders.ResourcesRequest):ListenableFuture<ResourceBuilders.Resources>{
        val builder=ResourceBuilders.Resources.Builder().setVersion(requestParams.version)
        fun resource(id:String,res:Int){builder.addIdToImageMapping(id,ResourceBuilders.ImageResource.Builder().setAndroidResourceByResId(ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(res).build()).build())}
        resource("logo",R.drawable.icon);resource("prev",R.drawable.ic_previous);resource("next",R.drawable.ic_next);resource("pause-dark",R.drawable.ic_pause_dark);resource("play-dark",R.drawable.ic_play_dark)
        val hash=requestParams.version.removePrefix("art-")
        if(requestParams.version.startsWith("art-")){
            val bytes=SurfaceHub.imageBytes(hash)
            if(bytes!=null)builder.addIdToImageMapping("art-$hash",ResourceBuilders.ImageResource.Builder().setInlineResource(ResourceBuilders.InlineImageResource.Builder().setData(bytes).build()).build())
            else resource("art-$hash",R.drawable.icon)
        }
        return Futures.immediateFuture(builder.build())
    }
}
class ReplayTile:ReplayBaseTile(){override val mode="now"}
class ReplayQuickTile:ReplayBaseTile(){override val mode="quick"}
class ReplayQueueTile:ReplayBaseTile(){override val mode="queue"}
class ReplayRecentTile:ReplayBaseTile(){override val mode="recent"}

abstract class ReplayBaseComplication:ComplicationDataSourceService(){
    protected abstract val mode:String
    private fun data(type:ComplicationType,preview:Boolean):ComplicationData?{
        val s=if(preview)SurfaceSnapshot(title="Replay song",artist="Artist",playing=true,favorite=true,volume=5,maxVolume=10)else SurfaceHub.snapshot()
        val label=when(mode){"play"->if(s.playing)"Pause" else "Play";"next"->"Next";"previous"->"Prev";"favorite"->if(s.favorite)"Liked" else "Like";"now"->s.title.ifBlank{"Replay"};"volume"->if(s.maxVolume>0)"${s.volume}/${s.maxVolume}" else "Vol";else->"Replay"}
        val res=when(mode){"play"->if(s.playing)R.drawable.ic_pause else R.drawable.ic_play;"next"->R.drawable.ic_next;"previous"->R.drawable.ic_previous;"favorite"->if(s.favorite)R.drawable.ic_heart else R.drawable.ic_heart_outline;"volume"->R.drawable.ic_volume;else->R.drawable.complication}
        val desc=PlainComplicationText.Builder(if(mode=="now")"Now playing: $label" else "Replay $label").build()
        val image=MonochromaticImage.Builder(Icon.createWithResource(this,res)).build()
        val a=when(mode){"play"->s.transport(if(s.playing)"pause" else "play");"next","previous","favorite"->s.transport(mode);else->null}
        val tap=if(preview)null else if(a!=null){
            val encoded=a.encode()
            PendingIntent.getBroadcast(this,mode.hashCode(),Intent(this,WatchSurfaceActionReceiver::class.java).setData(Uri.parse("replay-watch://action/$mode/${s.seq}")).putExtra("action",encoded),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }else PendingIntent.getActivity(this,mode.hashCode(),Intent(this,WatchActivity::class.java).setData(Uri.parse("replay-watch://open/$mode")).putExtra("screen",if(mode=="volume")"volume" else "now"),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return when(type){
            ComplicationType.MONOCHROMATIC_IMAGE->MonochromaticImageComplicationData.Builder(image,desc).apply{if(tap!=null)setTapAction(tap)}.build()
            ComplicationType.SHORT_TEXT->ShortTextComplicationData.Builder(PlainComplicationText.Builder(label.take(7)).build(),desc).setMonochromaticImage(image).apply{if(tap!=null)setTapAction(tap)}.build()
            ComplicationType.LONG_TEXT->LongTextComplicationData.Builder(PlainComplicationText.Builder(label.take(100)).build(),desc).setTitle(PlainComplicationText.Builder(s.artist.take(60)).build()).setMonochromaticImage(image).apply{if(tap!=null)setTapAction(tap)}.build()
            ComplicationType.SMALL_IMAGE->{val bitmap=SurfaceHub.artwork(s.artKey);val ic=if(bitmap!=null)Icon.createWithBitmap(bitmap)else Icon.createWithResource(this,R.drawable.icon);SmallImageComplicationData.Builder(SmallImage.Builder(ic,SmallImageType.PHOTO).build(),desc).apply{if(tap!=null)setTapAction(tap)}.build()}
            ComplicationType.RANGED_VALUE->RangedValueComplicationData.Builder(s.volume.coerceIn(0,s.maxVolume.coerceAtLeast(1)).toFloat(),0f,s.maxVolume.coerceAtLeast(1).toFloat(),desc).setText(PlainComplicationText.Builder(label).build()).setMonochromaticImage(image).apply{if(tap!=null)setTapAction(tap)}.build()
            else->null
        }
    }
    override fun getPreviewData(type:ComplicationType)=data(type,true)
    override fun onComplicationRequest(request:ComplicationRequest,listener:ComplicationRequestListener){listener.onComplicationData(data(request.complicationType,false))}
}
class ReplayComplication:ReplayBaseComplication(){override val mode="open"}
class ReplayPlayComplication:ReplayBaseComplication(){override val mode="play"}
class ReplayNextComplication:ReplayBaseComplication(){override val mode="next"}
class ReplayPreviousComplication:ReplayBaseComplication(){override val mode="previous"}
class ReplayFavoriteComplication:ReplayBaseComplication(){override val mode="favorite"}
class ReplayNowComplication:ReplayBaseComplication(){override val mode="now"}
class ReplayVolumeComplication:ReplayBaseComplication(){override val mode="volume"}
