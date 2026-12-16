package cn.ridge.mtb

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape

// Keep secondary actions easy to hit without enlarging the symbol.
@Composable
internal fun ToolbarButton(icon:Ic, name:String, onClick:()->Unit){
    Box(Modifier.size(46.dp).clip(CircleShape).desc(name).touch(action=onClick),
        contentAlignment=androidx.compose.ui.Alignment.Center){
        Box(Modifier.size(38.dp).background(Near,CircleShape),
            contentAlignment=androidx.compose.ui.Alignment.Center){
            Glyph(icon,21,Paper,stroke=1.8f)
        }
    }
}

@Composable
internal fun GroupSymbol(icon:Ic){
    val tint=when(icon){
        Ic.Cloud, Ic.Clock, Ic.Layers -> Color(0xff087af0)
        Ic.Bike, Ic.Badge, Ic.Trail -> Color(0xff199957)
        Ic.Save, Ic.Flag -> Color(0xffff8500)
        Ic.Download, Ic.File -> Color(0xff5756d6)
        Ic.Chart -> Color(0xffed3e5a)
        Ic.Edit, Ic.Pin -> Color(0xffab45cf)
        Ic.Map, Ic.Team -> Color(0xff008b9e)
        else -> Color(0xff71717c)
    }
    Box(Modifier.size(29.dp).panel(8,tint),contentAlignment=androidx.compose.ui.Alignment.Center){
        Glyph(icon,18,Color.White,stroke=if(icon==Ic.Chart)2.7f else 1.9f)
    }
}

@Composable
internal fun GroupDivider() = RuleLine(Modifier.padding(start=56.dp))

@Composable
internal fun GroupRow(icon:Ic,title:String,value:String="",note:String="",action:()->Unit) {
    Row(Modifier.fillMaxWidth().touch(action=action).heightIn(min=53.dp)
        .padding(horizontal=14.dp,vertical=10.dp),verticalAlignment=V) {
        GroupSymbol(icon)
        Gap(13)
        Column(Modifier.weight(1f)){
            Label(title,16,Paper,lines=2)
            if(note.isNotBlank()){
                Gap(2)
                Label(note,13,Muted,lines=3)
            }
        }
        if(value.isNotBlank()){
            Gap(7)
            Label(value,14,Muted,mod=Modifier.widthIn(max=134.dp),lines=2,align=TextAlign.End)
        }
        Gap(6)
        Glyph(Ic.Arrow,15,Muted.copy(if(LocalRidgeColors.current.highContrast)1f else .72f),stroke=2.3f)
    }
}

// A single selection in each group, including accessibility and keyboard activation.
@Composable
internal fun SegmentControl(items:List<String>,selected:Int,choose:(Int)->Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup().panel(14,Soft).padding(3.dp),
        horizontalArrangement=Arrangement.spacedBy(2.dp)){
        items.forEachIndexed { index, title ->
            val on=selected==index
            val shape=RoundedCornerShape(11.dp)
            val fill=if(Daylight)Color.White else Color(0xff55555b)
            Box(Modifier.weight(1f).heightIn(min=44.dp)
                .then(if(on) Modifier.shadow(2.dp,shape).background(fill,shape) else Modifier)
                .clip(shape).selectable(on,role=Role.Tab,onClick={choose(index)})
                .padding(horizontal=4.dp,vertical=5.dp),contentAlignment=androidx.compose.ui.Alignment.Center){
                Label(title,14,if(on)Paper else Body,on,lines=2,align=TextAlign.Center)
            }
        }
    }
}
