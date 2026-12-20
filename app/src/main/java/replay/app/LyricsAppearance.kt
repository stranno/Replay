package replay.app

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

internal data class LyricsLook(
    val size:Int=LyricsAppearancePolicy.DEFAULT_SIZE,
    val font:Int=0,
    val align:Int=0,
    val width:Int=LyricsAppearancePolicy.DEFAULT_WIDTH,
    val spacing:Int=1
){
    fun style(base:TextStyle,active:Boolean):TextStyle{
        val spSize=size+if(active)4 else 0
        val ratio=when(spacing){0->1.18f;2->1.6f;else->1.35f}
        return base.copy(
            fontSize=spSize.sp,lineHeight=(spSize*ratio).sp,
            fontFamily=when(font){1->FontFamily.Serif;2->FontFamily.Monospace;else->FontFamily.Default},
            textAlign=when(align){1->TextAlign.Center;2->TextAlign.End;3->TextAlign.Justify;else->TextAlign.Start},
            fontWeight=if(active)FontWeight.Bold else FontWeight.Medium
        )
    }
    fun gap(tabletop:Boolean)=when(spacing){0->8;2->32;else->24}.let{if(tabletop)(it/2).dp else it.dp}
    fun save(context:Context){
        context.getSharedPreferences("lyrics-appearance",Context.MODE_PRIVATE).edit()
            .putInt("size",size).putInt("font",font).putInt("align",align).putInt("width",width).putInt("spacing",spacing).apply()
    }
    companion object{
        fun load(context:Context):LyricsLook{
            val p=context.getSharedPreferences("lyrics-appearance",Context.MODE_PRIVATE)
            return LyricsLook(
                LyricsAppearancePolicy.size(p.getInt("size",LyricsAppearancePolicy.DEFAULT_SIZE)),
                LyricsAppearancePolicy.font(p.getInt("font",0)),
                LyricsAppearancePolicy.align(p.getInt("align",0)),
                LyricsAppearancePolicy.width(p.getInt("width",LyricsAppearancePolicy.DEFAULT_WIDTH)),
                LyricsAppearancePolicy.spacing(p.getInt("spacing",1))
            )
        }
    }
}

@Composable
private fun AppearanceChoices(label:String,choices:List<String>,selected:Int,onSelect:(Int)->Unit){
    Text(label,style=MaterialTheme.typography.labelLarge)
    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        itemsIndexed(choices){i,value->FilterChip(selected=selected==i,onClick={onSelect(i)},label={Text(value)})}
    }
}

@Composable
internal fun LyricsAppearanceDialog(initial:LyricsLook,onClose:()->Unit,onApply:(LyricsLook)->Unit){
    var draft by remember(initial){mutableStateOf(initial)}
    AlertDialog(
        onDismissRequest=onClose,title={Text("Lyrics appearance")},
        text={
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Surface(color=MaterialTheme.colorScheme.surfaceVariant,shape=MaterialTheme.shapes.medium){
                    Column(Modifier.fillMaxWidth().padding(12.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Text("Follow the music",Modifier.fillMaxWidth(draft.width/100f),
                            style=draft.style(MaterialTheme.typography.headlineSmall,true),color=MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(draft.gap(false)))
                        Text("And let the words flow",Modifier.fillMaxWidth(draft.width/100f),
                            style=draft.style(MaterialTheme.typography.headlineSmall,false))
                    }
                }
                Text("Text size · ${draft.size} sp",style=MaterialTheme.typography.labelLarge)
                Slider(value=draft.size.toFloat(),onValueChange={draft=draft.copy(size=it.roundToInt())},
                    valueRange=LyricsAppearancePolicy.MIN_SIZE.toFloat()..LyricsAppearancePolicy.MAX_SIZE.toFloat(),steps=11)
                AppearanceChoices("Font",listOf("System","Serif","Monospace"),draft.font){draft=draft.copy(font=it)}
                AppearanceChoices("Alignment",listOf("Start","Center","End","Justified"),draft.align){draft=draft.copy(align=it)}
                Text("Text block width · ${draft.width}%",style=MaterialTheme.typography.labelLarge)
                Slider(value=draft.width.toFloat(),onValueChange={draft=draft.copy(width=it.roundToInt())},
                    valueRange=LyricsAppearancePolicy.MIN_WIDTH.toFloat()..LyricsAppearancePolicy.MAX_WIDTH.toFloat(),steps=7)
                AppearanceChoices("Line spacing",listOf("Compact","Normal","Wide"),draft.spacing){draft=draft.copy(spacing=it)}
                TextButton(onClick={draft=LyricsLook()}){Text("Restore defaults")}
            }
        },
        confirmButton={TextButton(onClick={onApply(draft)}){Text("Apply")}},
        dismissButton={TextButton(onClick=onClose){Text("Cancel")}}
    )
}
