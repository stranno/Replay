package replay.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.io.File

internal data class WidgetRow(val index:Int,val key:String,val title:String,val artist:String)
internal data class WidgetDetail(val key:String,val canonical:String,val aliases:List<String>,val format:String,val art:Bitmap?)
internal data class WidgetSnapshot(
    val account:Long=0,val key:String="",val title:String="Replay",val artist:String="Continue listening",
    val playing:Boolean=false,val buffering:Boolean=false,val previous:Boolean=false,val next:Boolean=false,
    val shuffle:Boolean=false,val repeat:Int=0,val favorite:Boolean=false,val detail:WidgetDetail?=null,
    val position:Long=0,val duration:Long=0,val rows:List<WidgetRow> = emptyList()
)

internal object WidgetArtwork {
    fun decode(file:File?):Bitmap?=runCatching{
        if(file==null)return@runCatching null
        val b=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.path,b)
        if(b.outWidth<=0||b.outHeight<=0||b.outWidth.toLong()*b.outHeight>100_000_000L)return@runCatching null
        var sample=1
        while(maxOf(b.outWidth,b.outHeight)/sample>WidgetPolicy.ART_EDGE*2)sample*=2
        val image=BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888})?:return@runCatching null
        val edge=maxOf(image.width,image.height)
        if(edge<=WidgetPolicy.ART_EDGE)image else Bitmap.createScaledBitmap(image,(image.width*WidgetPolicy.ART_EDGE/edge).coerceAtLeast(1),(image.height*WidgetPolicy.ART_EDGE/edge).coerceAtLeast(1),true).also{if(it!==image)image.recycle()}
    }.getOrNull()
    data class Palette(val background:Int,val foreground:Int,val muted:Int,val accent:Int)
    fun palette(c:Context,settings:WidgetSettings,art:Bitmap?):Palette{
        val dark=(c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES||settings.background in listOf("blur","amoled","transparent")||settings.opacity<85
        val fallback=if(dark)0xffa5ddc8.toInt() else 0xff286d59.toInt()
        val system=if(Build.VERSION.SDK_INT>=31)c.getColor(if(dark)android.R.color.system_accent1_100 else android.R.color.system_accent1_700) else fallback
        val hsv=FloatArray(3)
        val sampled=if(settings.scheme=="artwork"&&art!=null){
            val small=Bitmap.createScaledBitmap(art,1,1,true)
            small.getPixel(0,0).also{if(small!==art)small.recycle()}
        }else settings.color
        Color.colorToHSV(sampled,hsv)
        val accent=if(settings.scheme=="system"||settings.scheme=="artwork"&&art==null)system else Color.HSVToColor(floatArrayOf(hsv[0],hsv[1].coerceIn(.18f,.75f),if(dark).91f else .40f))
        val bg=when{
            settings.background=="amoled"->Color.BLACK
            settings.scheme=="artwork"&&art!=null->Color.HSVToColor(floatArrayOf(hsv[0],.25f,if(dark).14f else .96f))
            Build.VERSION.SDK_INT>=31->c.getColor(if(dark)android.R.color.system_neutral1_900 else android.R.color.system_neutral1_50)
            dark->0xff18231f.toInt()
            else->0xfff0f5f2.toInt()
        }
        return Palette(bg,if(dark)0xfff3f5f4.toInt() else 0xff17211d.toInt(),if(dark)0xffc1ceca.toInt() else 0xff485c55.toInt(),accent)
    }
    fun background(width:Int,height:Int,s:WidgetSettings,p:Palette,art:Bitmap?):Bitmap{
        val scale=WidgetPolicy.BG_EDGE.toFloat()/maxOf(width,height,1)
        val w=(width*scale).toInt().coerceIn(1,WidgetPolicy.BG_EDGE)
        val h=(height*scale).toInt().coerceIn(1,WidgetPolicy.BG_EDGE)
        val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        if(s.background=="transparent"||s.opacity==0)return bitmap
        val canvas=Canvas(bitmap);val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val r=RectF(0f,0f,w.toFloat(),h.toFloat())
        canvas.saveLayerAlpha(r,(s.opacity*255/100))
        val radius=s.radius*scale
        canvas.clipPath(Path().apply{addRoundRect(r,radius,radius,Path.Direction.CW)})
        canvas.drawColor(p.background)
        if(s.background=="blur"&&art!=null){
            val small=Bitmap.createScaledBitmap(art,12,12,true)
            canvas.drawBitmap(small,null,r,paint)
            if(small!==art)small.recycle()
            canvas.drawColor(0xb9000000.toInt())
        }
        canvas.restore()
        return bitmap
    }
}

@UnstableApi
internal object WidgetRenderer {
    private val layouts=mapOf(WidgetPolicy.Layout.MINI to R.layout.widget_mini,WidgetPolicy.Layout.STRIP to R.layout.widget_strip,
        WidgetPolicy.Layout.PLAYER to R.layout.widget_player,WidgetPolicy.Layout.TALL to R.layout.widget_tall,
        WidgetPolicy.Layout.QUICK to R.layout.widget_quick,WidgetPolicy.Layout.QUEUE to R.layout.widget_queue)
    fun open(c:Context,id:Int,queue:Boolean=false):PendingIntent{
        val intent=Intent(c,MainActivity::class.java).setAction(if(queue)"replay.app.widget.OPEN_QUEUE" else "replay.app.widget.OPEN_PLAYER")
            .setData(Uri.parse("replaywidget://open/$id/${if(queue)"queue" else "player"}")).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(c,id,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
    private fun action(c:Context,id:Int,settings:WidgetSettings,name:String,account:Long,key:String="",index:Int=-1):PendingIntent{
        val data=Uri.Builder().scheme("replaywidget").authority("action").appendPath("$id").appendPath(settings.token).appendPath(name)
            .appendPath("$account").appendPath(key).appendPath("$index").build()
        return PendingIntent.getBroadcast(c,0,Intent(c,WidgetActionReceiver::class.java).setAction("replay.app.widget.ACTION").setData(data)
            .putExtra("id",id).putExtra("token",settings.token).putExtra("command",name).putExtra("account",account).putExtra("key",key).putExtra("index",index),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
    private fun icon(c:Context,v:RemoteViews,id:Int,res:Int,color:Int,description:String?=null){
        v.setImageViewIcon(id,Icon.createWithResource(c,res).setTint(color))
        if(description!=null)v.setContentDescription(id,description)
    }
    private fun text(v:RemoteViews,id:Int,value:String,color:Int){v.setTextViewText(id,value.take(180));v.setTextColor(id,color)}
    private fun clock(ms:Long):String{val sec=ms.coerceAtLeast(0)/1000;return if(sec>=3600)"%d:%02d:%02d".format(sec/3600,sec/60%60,sec%60)else "%d:%02d".format(sec/60,sec%60)}
    fun progress(c:Context,layout:WidgetPolicy.Layout,s:WidgetSnapshot)=RemoteViews(c.packageName,layouts.getValue(layout)).also{applyProgress(it,s)}
    private fun applyProgress(v:RemoteViews,s:WidgetSnapshot){
        v.setProgressBar(R.id.widget_progress,1000,WidgetPolicy.permille(s.position,s.duration),false)
        v.setTextViewText(R.id.widget_time,"${clock(s.position)} / ${clock(s.duration)}")
    }
    fun full(c:Context,id:Int,settings:WidgetSettings,layout:WidgetPolicy.Layout,width:Int,height:Int,s:WidgetSnapshot):RemoteViews{
        val v=RemoteViews(c.packageName,layouts.getValue(layout))
        val palette=WidgetArtwork.palette(c,settings,s.detail?.art)
        val (_,fg,muted,accent)=palette
        v.setImageViewBitmap(R.id.widget_background,WidgetArtwork.background(width,height,settings,palette,s.detail?.art))
        fun tap(view:Int,command:String,enabled:Boolean=true,key:String=s.key,index:Int=-1,account:Long=s.account){
            v.setOnClickPendingIntent(view,if(enabled)action(c,id,settings,command,account,key,index)else null)
        }
        fun control(view:Int,resource:Int,command:String,description:String,enabled:Boolean=true,active:Boolean=false){
            icon(c,v,view,resource,if(!enabled)(muted and 0x00ffffff) or 0x55000000 else if(active)accent else fg,description);tap(view,command,enabled)
        }
        when(layout){
            WidgetPolicy.Layout.QUICK->{
                val cells=intArrayOf(R.id.widget_preset_0,R.id.widget_preset_1,R.id.widget_preset_2,R.id.widget_preset_3)
                val icons=intArrayOf(R.id.widget_preset_icon_0,R.id.widget_preset_icon_1,R.id.widget_preset_icon_2,R.id.widget_preset_icon_3)
                val labels=intArrayOf(R.id.widget_preset_label_0,R.id.widget_preset_label_1,R.id.widget_preset_label_2,R.id.widget_preset_label_3)
                settings.presets.forEachIndexed{i,preset->
                    val label=preset.display(s.account)
                    text(v,labels[i],label,fg)
                    val res=when(preset.group.substringBefore('/')){"continue"->R.drawable.car_play;"favorites"->R.drawable.car_heart;"smart"->R.drawable.car_shuffle;"podcasts"->R.drawable.car_podcast;"album"->R.drawable.car_album;"artist"->R.drawable.car_artist;"genre"->R.drawable.car_genre;"playlist"->R.drawable.car_playlist;else->R.drawable.car_folder}
                    icon(c,v,icons[i],res,accent);v.setContentDescription(cells[i],label)
                    val click=action(c,id,settings,"preset",if(preset.account!=0L)preset.account else s.account,"",i)
                    // Some launchers route a click to the child rather than its cell.
                    listOf(cells[i],icons[i],labels[i]).forEach{v.setOnClickPendingIntent(it,click)}
                }
            }
            WidgetPolicy.Layout.QUEUE->{
                text(v,R.id.widget_queue_title,"Up next",fg)
                icon(c,v,R.id.widget_queue_open,R.drawable.car_playlist,accent,"Open queue")
                v.setOnClickPendingIntent(R.id.widget_queue_header,open(c,id,true))
                v.setOnClickPendingIntent(R.id.widget_queue_open,open(c,id,true))
                val rows=intArrayOf(R.id.widget_queue_row_0,R.id.widget_queue_row_1,R.id.widget_queue_row_2,R.id.widget_queue_row_3,R.id.widget_queue_row_4)
                val icons=intArrayOf(R.id.widget_queue_icon_0,R.id.widget_queue_icon_1,R.id.widget_queue_icon_2,R.id.widget_queue_icon_3,R.id.widget_queue_icon_4)
                val titles=intArrayOf(R.id.widget_queue_name_0,R.id.widget_queue_name_1,R.id.widget_queue_name_2,R.id.widget_queue_name_3,R.id.widget_queue_name_4)
                val artists=intArrayOf(R.id.widget_queue_artist_0,R.id.widget_queue_artist_1,R.id.widget_queue_artist_2,R.id.widget_queue_artist_3,R.id.widget_queue_artist_4)
                val plays=intArrayOf(R.id.widget_queue_play_0,R.id.widget_queue_play_1,R.id.widget_queue_play_2,R.id.widget_queue_play_3,R.id.widget_queue_play_4)
                rows.forEachIndexed{i,rowId->
                    val row=s.rows.getOrNull(i)?.takeIf{i<WidgetPolicy.queueRows(height)}
                    v.setViewVisibility(rowId,if(row==null)View.GONE else View.VISIBLE)
                    if(row!=null){text(v,titles[i],row.title,fg);text(v,artists[i],row.artist,muted)
                        icon(c,v,icons[i],R.drawable.car_music,muted);icon(c,v,plays[i],R.drawable.car_play,accent)
                        tap(rowId,"jump",true,row.key,row.index)}
                }
                v.setViewVisibility(R.id.widget_queue_empty,if(s.rows.isEmpty())View.VISIBLE else View.GONE)
                text(v,R.id.widget_queue_empty,if(s.key.isBlank())"Start playback in Replay" else "No upcoming tracks",muted)
                v.setOnClickPendingIntent(R.id.widget_queue_empty,open(c,id,true))
            }
            else->{
                if(s.detail?.art!=null)v.setImageViewBitmap(R.id.widget_art,s.detail.art)else icon(c,v,R.id.widget_art,R.drawable.car_album_placeholder,muted)
                text(v,R.id.widget_title,s.title,fg)
                val format=s.detail?.format.orEmpty().takeIf{settings.format}.orEmpty()
                val subtitle=listOf(s.artist,format.takeUnless{layout==WidgetPolicy.Layout.TALL}.orEmpty()).filter{it.isNotBlank()}.joinToString(" · ")
                text(v,R.id.widget_subtitle,subtitle,muted)
                listOf(R.id.widget_art,R.id.widget_title,R.id.widget_subtitle).forEach{v.setOnClickPendingIntent(it,open(c,id))}
                control(R.id.widget_play,if(s.playing)R.drawable.widget_pause else R.drawable.car_play,if(s.playing)"pause" else "play",if(s.playing)"Pause" else "Play",active=true)
                control(R.id.widget_previous,R.drawable.widget_previous,"previous","Previous",s.previous)
                control(R.id.widget_next,R.drawable.widget_next,"next","Next",s.next)
                if(WidgetPolicy.progress(layout)){
                    applyProgress(v,s);v.setTextColor(R.id.widget_time,muted)
                    if(Build.VERSION.SDK_INT>=31)v.setColorStateList(R.id.widget_progress,"setProgressTintList",android.content.res.ColorStateList.valueOf(accent))
                    control(R.id.widget_favorite,if(s.favorite)R.drawable.car_heart else R.drawable.car_heart_off,if(s.favorite)"unfavorite" else "favorite","Favorite",s.detail!=null,s.favorite)
                    control(R.id.widget_shuffle,if(s.shuffle)R.drawable.car_shuffle else R.drawable.car_shuffle_off,"shuffle","Shuffle",s.key.isNotBlank(),s.shuffle)
                    control(R.id.widget_repeat,when(s.repeat){Player.REPEAT_MODE_ONE->R.drawable.car_repeat_one;Player.REPEAT_MODE_ALL->R.drawable.car_repeat;else->R.drawable.car_repeat_off},"repeat","Repeat",s.key.isNotBlank(),s.repeat!=0)
                    listOf(R.id.widget_favorite to settings.favorite,R.id.widget_shuffle to settings.shuffle,R.id.widget_repeat to settings.repeat).forEach{(view,show)->v.setViewVisibility(view,if(show)View.VISIBLE else View.GONE)}
                }
                if(layout==WidgetPolicy.Layout.TALL){text(v,R.id.widget_format,format,accent);v.setViewVisibility(R.id.widget_format,if(format.isBlank())View.GONE else View.VISIBLE)}
            }
        }
        return v
    }
}
