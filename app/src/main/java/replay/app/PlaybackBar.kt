package replay.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.util.Locale
import kotlin.math.roundToInt

private fun Context.dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
private val muted = Color.rgb(174, 174, 174)
private val accent = Color.rgb(64, 219, 129)
private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
    setColor(color); cornerRadius = radius
}

/** A normal accessible TextView badge, always visible even when the title is ellipsized. */
internal class FormatTitle(context: Context) : LinearLayout(context) {
    private val title = TextView(context).apply {
        textSize = 17f; setTextColor(Color.WHITE); setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
    }
    private val badge = TextView(context).apply {
        textSize = 11f; setTextColor(Color.rgb(226, 226, 226)); setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setSingleLine(true); gravity = Gravity.CENTER; includeFontPadding = false
        setPadding(context.dp(6), context.dp(3), context.dp(6), context.dp(3))
        background = rounded(Color.rgb(52, 52, 52), context.dp(5).toFloat())
    }
    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(8), context.dp(6), context.dp(8), 0)
        addView(title, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(badge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = context.dp(7) })
    }
    fun bind(name: String, format: String) { title.text = name; badge.text = format; badge.contentDescription = "Format: $format" }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        badge.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val limit = if (View.MeasureSpec.getMode(widthMeasureSpec) == View.MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else
            (View.MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - badge.measuredWidth - context.dp(7)).coerceAtLeast(0)
        if(title.maxWidth!=limit)title.maxWidth=limit
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** Small native transport glyphs; no font dependency, bitmap assets or external UI framework. */
private class TransportIcon(private val kind: String, private val tint: Int, private val size: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun draw(canvas: Canvas) {
        canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat()); canvas.scale(bounds.width()/24f, bounds.height()/24f)
        fun line(x: Float, y: Float, xx: Float, yy: Float) { paint.style = Paint.Style.STROKE; canvas.drawLine(x,y,xx,yy,paint) }
        fun path(vararg points: Float, fill: Boolean = false) {
            val p = Path(); p.moveTo(points[0],points[1]); for (i in 2 until points.size step 2) p.lineTo(points[i],points[i+1]); if(fill)p.close()
            paint.style = if(fill)Paint.Style.FILL else Paint.Style.STROKE; canvas.drawPath(p,paint)
        }
        fun rect(l: Float,t: Float,r: Float,b: Float) { paint.style=Paint.Style.FILL; canvas.drawRect(l,t,r,b,paint) }
        when (kind) {
            "play", "pause" -> {
                val alpha=paint.alpha; paint.style=Paint.Style.FILL; paint.color=Color.WHITE;paint.alpha=alpha;canvas.drawCircle(12f,12f,11.5f,paint)
                paint.color=Color.rgb(18,18,18);paint.alpha=alpha
                if(kind=="play")path(9.2f,6.8f,9.2f,17.2f,17.2f,12f,fill=true) else {rect(8f,7f,10.8f,17f);rect(13.2f,7f,16f,17f)}
                paint.color=tint;paint.alpha=alpha
            }
            "previous" -> { rect(4f,5f,6.4f,19f);path(18f,5f,7f,12f,18f,19f,fill=true) }
            "next" -> { rect(17.6f,5f,20f,19f);path(6f,5f,17f,12f,6f,19f,fill=true) }
            "shuffle" -> {
                path(3f,6f,6f,6f,17f,18f,21f,18f);path(18f,15f,21f,18f,18f,21f)
                path(3f,18f,6f,18f,10f,14f);path(14f,10f,17f,6f,21f,6f);path(18f,3f,21f,6f,18f,9f)
            }
            "repeat", "repeatOne" -> {
                path(4f,10f,4f,7f,6f,5f,20f,5f);path(17f,2f,20f,5f,17f,8f)
                path(20f,14f,20f,17f,18f,19f,4f,19f);path(7f,16f,4f,19f,7f,22f)
                if(kind=="repeatOne") { line(10.5f,10.5f,12.5f,9f);line(12.5f,9f,12.5f,15f) }
            }
        }
        canvas.restore()
    }
}

@UnstableApi
internal class PlaybackBar(context: Context, private val player: () -> Player?) : LinearLayout(context) {
    private val title = TextView(context).apply { textSize=16f;setTextColor(Color.WHITE);setTypeface(Typeface.DEFAULT,Typeface.BOLD);setSingleLine(true);ellipsize=TextUtils.TruncateAt.END }
    private val artist = TextView(context).apply { textSize=12f;setTextColor(muted);setSingleLine(true);ellipsize=TextUtils.TruncateAt.END }
    private val elapsed = timeLabel()
    private val total = timeLabel()
    private val seek = SeekBar(context).apply {
        max=10000;contentDescription="Playback position";progressTintList=ColorStateList.valueOf(Color.WHITE)
        progressBackgroundTintList=ColorStateList.valueOf(Color.rgb(70,70,70));secondaryProgressTintList=ColorStateList.valueOf(Color.rgb(120,120,120));thumbTintList=ColorStateList.valueOf(Color.WHITE)
        splitTrack=false; setPadding(context.dp(10),0,context.dp(10),0)
    }
    private val shuffle = control("Shuffle") { player()?.let { if(it.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))it.shuffleModeEnabled=!it.shuffleModeEnabled } }
    private val previous = control("Previous track") { player()?.let { if(it.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))it.seekToPreviousMediaItem() } }
    private val playPause = control("Play") { player()?.let { p -> if(p.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) { if(p.playWhenReady && p.playbackState!=Player.STATE_ENDED)p.pause() else { if(p.playbackState==Player.STATE_ENDED && p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))p.seekTo(0);p.play() } } } }
    private val next = control("Next track") { player()?.let { if(it.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))it.seekToNextMediaItem() } }
    private val repeat = control("Repeat off") { player()?.let { if(it.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))it.repeatMode=when(it.repeatMode){Player.REPEAT_MODE_OFF->Player.REPEAT_MODE_ALL;Player.REPEAT_MODE_ALL->Player.REPEAT_MODE_ONE;else->Player.REPEAT_MODE_OFF} } }
    private var dragging=false
    private var dragKey:String?=null
    private var shownKey:String?=null

    init {
        orientation=VERTICAL;setPadding(context.dp(10),context.dp(8),context.dp(10),context.dp(4))
        background=rounded(Color.rgb(27,27,27),context.dp(10).toFloat())
        addView(title);addView(artist)
        val transport=LinearLayout(context).apply { orientation=HORIZONTAL;gravity=Gravity.CENTER }
        for (button in listOf(shuffle,previous,playPause,next,repeat)) transport.addView(button,LayoutParams(context.dp(48),context.dp(48)))
        addView(transport,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
        val times=LinearLayout(context).apply { orientation=HORIZONTAL;gravity=Gravity.CENTER_VERTICAL }
        times.addView(elapsed);times.addView(seek,LayoutParams(0,context.dp(36),1f));times.addView(total)
        addView(times,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
        seek.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar:SeekBar) { dragging=true;dragKey=player()?.currentMediaItem?.mediaId }
            override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean) {
                if(!fromUser)return
                val p=player()?:return;val duration=p.duration.takeIf{it>0}?:return
                elapsed.text=clock(position(value,duration))
                // Native accessibility and keyboard adjustments do not produce touch start/stop.
                if(!dragging&&p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))p.seekTo(position(value,duration))
            }
            override fun onStopTrackingTouch(bar:SeekBar) {
                val p=player();if(dragging&&p!=null&&dragKey==p.currentMediaItem?.mediaId&&p.duration>0&&p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))p.seekTo(position(bar.progress,p.duration))
                dragging=false;dragKey=null;refresh()
            }
        })
        refresh()
    }
    private fun timeLabel() = TextView(context).apply { textSize=11f;setTextColor(muted);text="0:00";setSingleLine(true);gravity=Gravity.CENTER;minWidth=context.dp(34) }
    private fun control(description:String, action:()->Unit) = ImageButton(context).apply {
        contentDescription=description;isFocusable=true;isClickable=true;scaleType=ImageView.ScaleType.CENTER;setPadding(0,0,0,0)
        val attr=TypedValue();if(context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,attr,true)&&attr.resourceId!=0)setBackgroundResource(attr.resourceId)
        setOnClickListener{action();refresh()}
    }
    private fun update(button:ImageButton, kind:String, description:String, active:Boolean, enabled:Boolean, large:Boolean=false) {
        val color=if(!enabled)Color.rgb(91,91,91) else if(active)accent else muted
        val key="$kind/$color/$large"
        if(button.tag!=key){button.setImageDrawable(TransportIcon(kind,color,context.dp(if(large)36 else 22)));button.tag=key}
        if(button.contentDescription!=description)button.contentDescription=description
        button.isEnabled=enabled;button.alpha=if(large&&!enabled).35f else 1f
    }
    fun refresh() {
        val p=player();val key=p?.currentMediaItem?.mediaId;val has=key!=null
        if(shownKey!=key){shownKey=key;dragging=false;dragKey=null}
        val name=if(has)p?.mediaMetadata?.title?.toString().orEmpty().ifBlank{"Unknown title"} else "Nothing playing"
        val subtitle=if(has) { val a=p?.mediaMetadata?.artist?.toString().orEmpty();if(p?.playbackState==Player.STATE_BUFFERING)listOf("Buffering",a).filter{it.isNotBlank()}.joinToString(" · ") else a } else ""
        if(title.text.toString()!=name)title.text=name;if(artist.text.toString()!=subtitle)artist.text=subtitle
        artist.visibility=if(subtitle.isEmpty())View.GONE else View.VISIBLE
        fun can(command:Int)=has&&p?.isCommandAvailable(command)==true
        val playing=p!=null&&p.playWhenReady&&p.playbackState!=Player.STATE_ENDED
        val shuffled=p?.shuffleModeEnabled==true;val mode=p?.repeatMode?:Player.REPEAT_MODE_OFF
        update(shuffle,"shuffle",if(shuffled)"Shuffle on" else "Shuffle off",shuffled,can(Player.COMMAND_SET_SHUFFLE_MODE))
        update(previous,"previous","Previous track",false,can(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
        update(playPause,if(playing)"pause" else "play",if(playing)"Pause" else "Play",false,can(Player.COMMAND_PLAY_PAUSE),true)
        update(next,"next","Next track",false,can(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        update(repeat,if(mode==Player.REPEAT_MODE_ONE)"repeatOne" else "repeat",when(mode){Player.REPEAT_MODE_ONE->"Repeat one";Player.REPEAT_MODE_ALL->"Repeat all";else->"Repeat off"},mode!=Player.REPEAT_MODE_OFF,can(Player.COMMAND_SET_REPEAT_MODE))
        val duration=p?.duration?.takeIf{it>0}?:0L
        seek.isEnabled=duration>0&&can(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        total.text=if(duration>0)clock(duration) else "—"
        if(!dragging){val current=p?.currentPosition?.coerceAtLeast(0L)?:0L;elapsed.text=clock(current);seek.progress=scale(current,duration)}
        seek.secondaryProgress=scale(p?.bufferedPosition?:0L,duration)
    }
    private fun scale(value:Long,duration:Long)=if(duration<=0)0 else (value.coerceIn(0L,duration).toDouble()/duration*10000).roundToInt()
    private fun position(value:Int,duration:Long)=(value.coerceIn(0,10000)/10000.0*duration).toLong()
    private fun clock(ms:Long):String {val s=ms.coerceAtLeast(0)/1000;return if(s>=3600)String.format(Locale.US,"%d:%02d:%02d",s/3600,s/60%60,s%60)else String.format(Locale.US,"%d:%02d",s/60,s%60)}
}
