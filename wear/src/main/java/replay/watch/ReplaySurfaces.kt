package replay.watch

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Icon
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

/** Glanceable launcher; it never wakes the phone merely because the tile is visible. */
class ReplayTile:TileService(){
    private fun text(value:String,size:Float,color:Int)=LayoutElementBuilders.Text.Builder()
        .setText(value)
        .setMaxLines(2)
        .setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(DimensionBuilders.sp(size)).setColor(ColorBuilders.argb(color)).build())
        .build()
    override fun onTileRequest(requestParams:RequestBuilders.TileRequest):ListenableFuture<TileBuilders.Tile>{
        val launch=ActionBuilders.LaunchAction.Builder().setAndroidActivity(
            ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(WatchActivity::class.java.name).build()).build()
        val clickable=ModifiersBuilders.Clickable.Builder().setId("replay-open").setOnClick(launch).build()
        val last=TileMemory.last
        val content=LayoutElementBuilders.Column.Builder()
            .setWidth(DimensionBuilders.dp(144f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(text("Replay Watch",18f,0xFFA2D4C5.toInt()))
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(9f)).build())
            .addContent(text(if(last.title.isNotBlank())"Last seen: "+last.title.take(48) else "Music on your phone",12f,Color.WHITE))
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(12f)).build())
            .addContent(LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.dp(138f)).setHeight(DimensionBuilders.dp(48f))
                .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(clickable)
                    .setBackground(ModifiersBuilders.Background.Builder().setColor(ColorBuilders.argb(0xFFA2D4C5.toInt()))
                        .setCorner(ModifiersBuilders.Corner.Builder().setRadius(DimensionBuilders.dp(24f)).build()).build()).build())
                .addContent(text("Open controls",14f,0xFF143D32.toInt())).build())
            .build()
        val root=LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(content).build()
        return Futures.immediateFuture(TileBuilders.Tile.Builder().setResourcesVersion("1")
            .setTileTimeline(TimelineBuilders.Timeline.Builder().addTimelineEntry(
                TimelineBuilders.TimelineEntry.Builder().setLayout(LayoutElementBuilders.Layout.Builder().setRoot(root).build()).build()).build())
            .build())
    }
    override fun onTileResourcesRequest(requestParams:RequestBuilders.ResourcesRequest):ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion("1").build())
}

/** Static icon/short-text complication, not a replacement for the system media indicator. */
class ReplayComplication:ComplicationDataSourceService(){
    private fun data(type:ComplicationType):ComplicationData?{
        val desc=PlainComplicationText.Builder("Open Replay Watch").build()
        val image=MonochromaticImage.Builder(Icon.createWithResource(this,R.drawable.complication)).build()
        val tap=PendingIntent.getActivity(this,0,Intent(this,WatchActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return when(type){
            ComplicationType.MONOCHROMATIC_IMAGE->MonochromaticImageComplicationData.Builder(image,desc).setTapAction(tap).build()
            ComplicationType.SHORT_TEXT->ShortTextComplicationData.Builder(PlainComplicationText.Builder("Replay").build(),desc)
                .setMonochromaticImage(image).setTapAction(tap).build()
            else->null
        }
    }
    override fun getPreviewData(type:ComplicationType)=data(type)
    override fun onComplicationRequest(request:ComplicationRequest,listener:ComplicationRequestListener){listener.onComplicationData(data(request.complicationType))}
}
