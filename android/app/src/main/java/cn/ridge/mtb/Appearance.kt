package cn.ridge.mtb

import androidx.compose.foundation.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal enum class Appearance(val title:String){
    DARK("深色"), LIGHT("浅色"), SYSTEM("跟随系统");

    fun light(systemDark:Boolean)=this==LIGHT || (this==SYSTEM && !systemDark)

    companion object {
        fun read(store:Store)=entries.firstOrNull{it.name==store.str("appearance")}?:SYSTEM
    }
}

// Surfaces and typography respond to the theme. Photo overlays, route strokes
// and filled primary controls have fixed, paired foreground/background colors.
@Immutable
internal data class RidgeColors(
    val light:Boolean,val base:Color,val tile:Color,val soft:Color,val rule:Color,
    val muted:Color,val title:Color,val body:Color,val accent:Color,val moss:Color,
    val alert:Color,val amber:Color,val blue:Color,val highContrast:Boolean=false
)
// Grouped surfaces, inset controls, and link tints have different contrast needs.
// Preserve the fixed greens used over photographs and on the live trail.
internal val DarkColors=RidgeColors(false,Color(0xff000000),Color(0xff1c1c1e),
    Color(0xff2c2c2e),Color(0xff3a3a3c),Color(0xffb3b3bb),Color.White,
    Color(0xffe5e5ea),Color(0xff69b1ff),Color(0xff112c49),Color(0xffff827c),
    Color(0xffffc660),Color(0xff83d4ff))
internal val LightColors=RidgeColors(true,Color(0xfff2f2f7),Color.White,
    Color(0xffe5e5ea),Color(0xffd9d9df),Color(0xff616168),Color(0xff101014),
    Color(0xff343439),Color(0xff0059c8),Color(0xffe4efff),Color(0xffb22932),
    Color(0xff925400),Color(0xff006680))

internal fun ridgeColors(light:Boolean,contrast:Boolean):RidgeColors {
    val c=if(light) LightColors else DarkColors
    if(!contrast)return c
    return c.copy(highContrast=true,muted=c.title,body=c.title,rule=c.muted,
        accent=if(light)Color(0xff00387c) else Color(0xffb8dcff))
}

internal val LocalRidgeColors=staticCompositionLocalOf{DarkColors}
internal val Daylight @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.light
val Base @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.base
val Near @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.tile
val Soft @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.soft
val Rule @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.rule
val Muted @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.muted
val Paper @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.title
val Body @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.body
val Accent @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.accent
val Moss @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.moss
internal fun RidgeColors.buttonFill()=when {
    highContrast -> accent
    light -> Color(0xff006be6)
    else -> Color(0xff0869e8)
}
internal fun RidgeColors.buttonInk()=if(!light && highContrast) Ink else Color.White
val PrimaryFill @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.buttonFill()
val OnPrimaryFill @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.buttonInk()
val Alert @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.alert
val Sunny @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.amber
val Blue @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.blue

@Composable
private fun AppearanceSample(mode:Appearance, selected:Boolean, systemDark:Boolean, choose:()->Unit) {
    val palette=ridgeColors(mode.light(systemDark),false)
    Column(Modifier.widthIn(min=76.dp).clip(RoundedCornerShape(16.dp))
        .selectable(selected,role=Role.RadioButton,onClick=choose).padding(vertical=8.dp),
        horizontalAlignment=H) {
        Column(Modifier.width(76.dp).height(108.dp)
            .border(if(selected)2.dp else 1.dp,if(selected)Accent else Rule,RoundedCornerShape(16.dp))
            .panel(16,palette.base).padding(9.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Box(Modifier.align(H).size(18.dp,4.dp).panel(5,palette.title))
            Gap(1)
            Box(Modifier.fillMaxWidth(.60f).height(6.dp).panel(3,palette.title))
            Column(Modifier.fillMaxWidth().weight(1f).panel(7,palette.tile).padding(5.dp),
                verticalArrangement=Arrangement.SpaceEvenly){
                listOf(palette.accent,Color(0xff34c759),Color(0xffff9500)).forEach { c->
                    Row(verticalAlignment=V){
                        Box(Modifier.size(7.dp).panel(2,c)); Gap(4)
                        Box(Modifier.fillMaxWidth(.8f).height(3.dp).panel(3,palette.muted.copy(.6f)))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(10.dp).panel(6,palette.buttonFill()))
        }
        Gap(10)
        Label(mode.title,14,if(selected)Accent else Paper,selected,align=TextAlign.Center)
        Gap(7)
        Box(Modifier.size(22.dp).clip(CircleShape)
            .background(if(selected)PrimaryFill else Color.Transparent)
            .border(1.4.dp,if(selected)PrimaryFill else Muted,CircleShape),contentAlignment=androidx.compose.ui.Alignment.Center){
            if(selected)Glyph(Ic.Check,14,OnPrimaryFill,stroke=2.6f)
        }
    }
}

@Composable
internal fun AppearancePicker(store:Store,close:()->Unit){
    val mode=Appearance.read(store)
    val systemDark=isSystemInDarkTheme()
    Sheet("外观",close){
        Row(Modifier.fillMaxWidth().selectableGroup().padding(horizontal=12.dp),
            horizontalArrangement=Arrangement.SpaceEvenly) {
            listOf(Appearance.LIGHT, Appearance.DARK, Appearance.SYSTEM).forEach { item ->
                AppearanceSample(item,item==mode,systemDark) {
                    store.set("appearance",item.name)
                    close()
                }
            }
        }
        Label("系统当前为"+if(systemDark)"深色" else "浅色",13,Muted,
            mod=Modifier.fillMaxWidth().padding(top=8.dp),align=TextAlign.Center)
    }
}
