package replay.app

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.graphics.Color
import androidx.media3.common.util.UnstableApi
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class WidgetPreset(val group:String,val label:String,val account:Long=0) {
    companion object {
        val defaults=listOf(WidgetPreset("continue","Continue"),WidgetPreset("favorites","Favorites"),
            WidgetPreset("smart","Smart shuffle"),WidgetPreset("podcasts","Podcasts"))
    }
    fun display(accountId:Long)=if(account==0L||account==accountId)label else "Custom preset"
}

internal data class WidgetSettings(
    val token:String="default",
    val background:String="solid", // solid, blur, amoled, transparent
    val scheme:String="system", // system, artwork, custom
    val color:Int=0xff4c9f83.toInt(),
    val opacity:Int=100,
    val radius:Int=20,
    val format:Boolean=true,
    val favorite:Boolean=true,
    val shuffle:Boolean=true,
    val repeat:Boolean=true,
    val presets:List<WidgetPreset> = WidgetPreset.defaults
)

internal object WidgetStore {
    private fun prefs(c:Context)=c.getSharedPreferences("launcher-widgets",Context.MODE_PRIVATE)
    fun defaults(kind:WidgetPolicy.Kind)=WidgetSettings(background=if(kind==WidgetPolicy.Kind.PLAYER)"blur" else "solid")
    fun read(c:Context,id:Int,kind:WidgetPolicy.Kind):WidgetSettings {
        val fallback=defaults(kind)
        return runCatching {
            val raw=prefs(c).getString("widget.$id",null)?:run{save(c,id,fallback);prefs(c).getString("widget.$id",null)?:return fallback}
            require(raw.length<=8192)
            val j=JSONObject(raw)
            val targets=j.optJSONArray("presets")
            val presets=WidgetPreset.defaults.mapIndexed { i,default ->
                val t=targets?.optJSONObject(i)
                val group=t?.optString("group").orEmpty()
                val a=t?.optLong("account")?:0L
                if(WidgetPolicy.validPreset(group,a)){
                    WidgetPreset.defaults.firstOrNull{it.group==group}?:WidgetPreset(group,t?.optString("label").orEmpty().take(80).ifBlank{"Custom preset"},a)
                }else default
            }
            WidgetSettings(j.optString("token","default").take(40),
                j.optString("background").takeIf{it in listOf("solid","blur","amoled","transparent")}?:fallback.background,
                j.optString("scheme").takeIf{it in listOf("system","artwork","custom")}?:fallback.scheme,
                j.optInt("color",fallback.color) or 0xff000000.toInt(),
                j.optInt("opacity",100).coerceIn(0,100),j.optInt("radius",20).coerceIn(0,28),
                j.optBoolean("format",true),j.optBoolean("favorite",true),j.optBoolean("shuffle",true),j.optBoolean("repeat",true),presets)
        }.getOrDefault(fallback)
    }
    fun save(c:Context,id:Int,settings:WidgetSettings) {
        val j=JSONObject().put("token",UUID.randomUUID().toString()).put("background",settings.background)
            .put("scheme",settings.scheme).put("color",settings.color).put("opacity",settings.opacity).put("radius",settings.radius)
            .put("format",settings.format).put("favorite",settings.favorite).put("shuffle",settings.shuffle).put("repeat",settings.repeat)
            .put("presets",JSONArray(settings.presets.map{JSONObject().put("group",it.group).put("label",it.label.take(80)).put("account",it.account)}))
        prefs(c).edit().putString("widget.$id",j.toString()).apply()
    }
    fun delete(c:Context,ids:IntArray){val e=prefs(c).edit();ids.forEach{e.remove("widget.$it")};e.apply()}
}

internal object WidgetProviders {
    val kinds=mapOf(
        WidgetPolicy.Kind.MINI to MiniWidget::class.java, WidgetPolicy.Kind.COMPACT to CompactWidget::class.java,
        WidgetPolicy.Kind.PLAYER to PlayerWidget::class.java, WidgetPolicy.Kind.QUICK to QuickWidget::class.java,
        WidgetPolicy.Kind.QUEUE to QueueWidget::class.java)
    fun installed(c:Context):Map<Int,WidgetPolicy.Kind> {
        val manager=AppWidgetManager.getInstance(c)
        return buildMap{for((kind,cls) in kinds)for(id in manager.getAppWidgetIds(ComponentName(c,cls)))put(id,kind)}
    }
    fun kind(c:Context,id:Int):WidgetPolicy.Kind? {
        if(id<=AppWidgetManager.INVALID_APPWIDGET_ID)return null
        val component=AppWidgetManager.getInstance(c).getAppWidgetInfo(id)?.provider?:return null
        return kinds.entries.firstOrNull{component==ComponentName(c,it.value)}?.key
    }
    fun label(kind:WidgetPolicy.Kind)=when(kind){
        WidgetPolicy.Kind.MINI->"Mini Player"
        WidgetPolicy.Kind.COMPACT->"Compact Player"
        WidgetPolicy.Kind.PLAYER->"Now Playing"
        WidgetPolicy.Kind.QUICK->"Quick Play"
        WidgetPolicy.Kind.QUEUE->"Up Next"
    }
    fun configureIntent(c:Context,id:Int)=Intent(c,WidgetConfigActivity::class.java)
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,id)
        .setData(android.net.Uri.parse("replaywidget://configure/$id"))
    fun configurePlaced(activity:Activity){
        val items=installed(activity).entries.sortedBy{it.key}
        if(items.isEmpty()){
            AlertDialog.Builder(activity).setTitle("Launcher widgets").setMessage("Add a Replay widget from your launcher first.").setPositiveButton("OK",null).show()
            return
        }
        AlertDialog.Builder(activity).setTitle("Configure widget")
            .setItems(items.map{"${label(it.value)} · #${it.key}"}.toTypedArray()){_,i->activity.startActivity(configureIntent(activity,items[i].key))}.show()
    }
}

/** Provider updates, resizing and removal never bind a playback service. */
@UnstableApi
abstract class ReplayWidgetProvider:AppWidgetProvider(){
    override fun onUpdate(c:Context,manager:AppWidgetManager,ids:IntArray){WidgetHub.refresh(ids.toSet())}
    override fun onAppWidgetOptionsChanged(c:Context,manager:AppWidgetManager,id:Int,options:Bundle){WidgetHub.refresh(setOf(id))}
    override fun onDeleted(c:Context,ids:IntArray){WidgetStore.delete(c,ids);WidgetHub.refresh()}
    override fun onDisabled(c:Context){WidgetHub.refresh()}
    override fun onRestored(c:Context,oldWidgetIds:IntArray,newWidgetIds:IntArray){
        // App backup is disabled; don't copy stale account-bound targets to a new host.
        WidgetStore.delete(c,oldWidgetIds);WidgetHub.refresh(newWidgetIds.toSet())
    }
}
@UnstableApi class MiniWidget:ReplayWidgetProvider()
@UnstableApi class CompactWidget:ReplayWidgetProvider()
@UnstableApi class PlayerWidget:ReplayWidgetProvider()
@UnstableApi class QuickWidget:ReplayWidgetProvider()
@UnstableApi class QueueWidget:ReplayWidgetProvider()
