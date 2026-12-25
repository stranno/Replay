package replay.app

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.*
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.Executors

/** Local settings per placement. The picker reads the existing offline index on demand. */
@UnstableApi
class WidgetConfigActivity:Activity(){
    private var widgetId=AppWidgetManager.INVALID_APPWIDGET_ID
    private lateinit var kind:WidgetPolicy.Kind
    private lateinit var presets:MutableList<WidgetPreset>
    private var loading=false
    private val worker=Executors.newSingleThreadExecutor()
    private fun dp(value:Int)=(value*resources.displayMetrics.density+.5f).toInt()
    private fun label(text:String)=TextView(this).apply{this.text=text;textSize=14f;setPadding(0,dp(9),0,dp(3))}
    private fun button(text:String,onClick:()->Unit)=Button(this).apply{this.text=text;isAllCaps=false;setOnClickListener{onClick()}}
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        widgetId=intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,AppWidgetManager.INVALID_APPWIDGET_ID)
        val result=Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,widgetId)
        setResult(RESULT_CANCELED,result)
        kind=WidgetProviders.kind(this,widgetId)?:run{finish();return}
        val settings=WidgetStore.read(this,widgetId,kind)
        presets=settings.presets.toMutableList()
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(12),dp(18),dp(20))}
        setContentView(ScrollView(this).apply{addView(root)})
        root.addView(label(WidgetProviders.label(kind)).apply{textSize=24f})
        fun spinner(name:String,values:List<String>,selected:Int):Spinner{
            root.addView(label(name))
            return Spinner(this).apply{
                adapter=ArrayAdapter(this@WidgetConfigActivity,android.R.layout.simple_spinner_dropdown_item,values)
                setSelection(selected.coerceAtLeast(0));root.addView(this)
            }
        }
        val backgrounds=listOf("solid","blur","amoled","transparent")
        val schemes=listOf("system","artwork","custom")
        val background=spinner("Background",listOf("Solid","Blurred artwork","AMOLED black","Transparent"),backgrounds.indexOf(settings.background))
        val scheme=spinner("Colors",listOf("System colors","From artwork","Custom accent"),schemes.indexOf(settings.scheme))
        root.addView(label("Custom accent (#RRGGBB)"))
        val color=EditText(this).apply{setSingleLine(true);setText("#%06X".format(settings.color and 0xffffff));root.addView(this)}
        fun slider(name:String,max:Int,initial:Int,suffix:String):SeekBar{
            val caption=label("$name: $initial$suffix");root.addView(caption)
            return SeekBar(this).apply{
                this.max=max;progress=initial
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                    override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean){caption.text="$name: $value$suffix"}
                    override fun onStartTrackingTouch(bar:SeekBar){}
                    override fun onStopTrackingTouch(bar:SeekBar){}
                });root.addView(this)
            }
        }
        val opacity=slider("Background opacity",100,settings.opacity,"%")
        val radius=slider("Corner radius",28,settings.radius," dp")
        fun check(name:String,value:Boolean)=CheckBox(this).apply{text=name;isChecked=value;root.addView(this)}
        val format=check("Audio format",settings.format)
        val favorite=check("Favorite button",settings.favorite)
        val shuffle=check("Shuffle button",settings.shuffle)
        val repeat=check("Repeat button",settings.repeat)
        if(kind==WidgetPolicy.Kind.QUICK||kind==WidgetPolicy.Kind.QUEUE)format.visibility=View.GONE
        if(kind==WidgetPolicy.Kind.QUICK||kind==WidgetPolicy.Kind.QUEUE){listOf(favorite,shuffle,repeat).forEach{it.visibility=View.GONE}}
        if(kind==WidgetPolicy.Kind.QUICK){
            root.addView(label("Playback shortcuts"))
            for(i in 0..3){
                val b=Button(this).apply{isAllCaps=false}
                fun update(){b.text="${i+1}. ${presets[i].display(Telegram.accountId.takeIf{Telegram.isReady()}?:0L)}"}
                update()
                b.setOnClickListener{choose(i){update()}}
                root.addView(b)
            }
        }
        root.addView(button("Save widget"){
            val parsed=runCatching{Color.parseColor(color.text.toString())}.getOrNull()
            if(scheme.selectedItemPosition==2&&(parsed==null||!color.text.toString().matches(Regex("#[0-9a-fA-F]{6}")))){
                color.error="Use #RRGGBB";return@button
            }
            if(WidgetProviders.kind(this,widgetId)!=kind){finish();return@button}
            WidgetStore.save(this,widgetId,settings.copy(background=backgrounds[background.selectedItemPosition],scheme=schemes[scheme.selectedItemPosition],
                color=parsed?:settings.color,opacity=opacity.progress,radius=radius.progress,format=format.isChecked,favorite=favorite.isChecked,
                shuffle=shuffle.isChecked,repeat=repeat.isChecked,presets=presets.toList()))
            WidgetHub.refresh(setOf(widgetId));setResult(RESULT_OK,result);finish()
        })
        root.addView(button("Cancel"){finish()})
    }
    private fun choose(index:Int,updated:()->Unit){
        val choices=WidgetPreset.defaults.map{it.label}+"Choose from library…"
        AlertDialog.Builder(this).setTitle("Shortcut ${index+1}").setItems(choices.toTypedArray()){_,i->
            if(i<WidgetPreset.defaults.size){presets[index]=WidgetPreset.defaults[i];updated()}
            else {
                val categories=listOf("Albums" to "albums","Artists" to "artists","Genres" to "genres","Playlists" to "saved","Topics" to "topics","Sources" to "sources")
                AlertDialog.Builder(this).setTitle("Choose collection").setItems(categories.map{it.first}.toTypedArray()){_,j->pick(index,categories[j].second,updated)}.show()
            }
        }.show()
    }
    private data class Choice(val preset:WidgetPreset,val visible:String){override fun toString()=visible}
    private fun pick(index:Int,category:String,updated:()->Unit){
        if(loading)return
        val account=Telegram.accountId
        if(account==0L||!Telegram.isReady()){Toast.makeText(this,"Open Replay and connect your account first.",Toast.LENGTH_SHORT).show();return}
        loading=true
        worker.execute{
            val choices=runCatching{
                val m=CarLibrary(account,RecordingCatalog(Library.tracks(account),RecordingCatalog.saver()),Library.sources(account),Library.prefs().getBoolean("albumsByTitle",false))
                m.groups(category,m.view()).orEmpty().filter{it.rows.isNotEmpty()}.map{
                    Choice(WidgetPreset(it.id,it.title.take(80),account),listOf(it.title,it.subtitle,"${it.rows.size} tracks").filter{v->v.isNotBlank()}.joinToString(" · "))
                }
            }.getOrDefault(emptyList())
            runOnUiThread{
                loading=false
                if(isFinishing||isDestroyed||!Telegram.isReady()||account!=Telegram.accountId)return@runOnUiThread
                if(choices.isEmpty()){Toast.makeText(this,"No indexed collections available.",Toast.LENGTH_SHORT).show();return@runOnUiThread}
                val contents=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
                val search=EditText(this).apply{hint="Search";setSingleLine(true)}
                val list=ListView(this)
                val adapter=ArrayAdapter(this,android.R.layout.simple_list_item_1,choices.toMutableList())
                list.adapter=adapter;contents.addView(search);contents.addView(list,LinearLayout.LayoutParams(-1,dp(320)))
                val dialog=AlertDialog.Builder(this).setTitle("Choose collection").setView(contents).setNegativeButton("Cancel",null).create()
                search.addTextChangedListener(object:TextWatcher{
                    override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                    override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){adapter.filter.filter(s)}
                    override fun afterTextChanged(s:Editable?){}
                })
                list.setOnItemClickListener{_,_,position,_->
                    adapter.getItem(position)?.let{if(Telegram.isReady()&&Telegram.accountId==account){presets[index]=it.preset;updated()}}
                    dialog.dismiss()
                }
                dialog.show()
            }
        }
    }
    override fun onDestroy(){worker.shutdownNow();super.onDestroy()}
}
