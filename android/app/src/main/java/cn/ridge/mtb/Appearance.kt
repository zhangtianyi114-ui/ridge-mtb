package cn.ridge.mtb

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal enum class Appearance(val title:String){
    DARK("深色"), LIGHT("浅色"), SYSTEM("跟随系统");

    fun light(systemDark:Boolean)=this==LIGHT || (this==SYSTEM && !systemDark)

    companion object {
        fun read(store:Store)=entries.firstOrNull{it.name==store.str("appearance")}?:DARK
    }
}

// Surfaces and typography respond to the theme. Photo overlays, route strokes
// and filled primary controls have fixed, paired foreground/background colors.
@Immutable
internal data class RidgeColors(
    val light:Boolean,val base:Color,val tile:Color,val soft:Color,val rule:Color,
    val muted:Color,val title:Color,val body:Color,val accent:Color,val moss:Color,
    val alert:Color,val amber:Color,val blue:Color
)
internal val DarkColors=RidgeColors(false,Color(0xff0e0f11),Color(0xff1c1d20),
    Color(0xff2b2c30),Color(0xff38393e),Color(0xffaeafb6),Color(0xfff7f7f9),
    Color(0xffd7d8dc),Color(0xffbffa4d),Color(0xff28361f),Color(0xffff735f),
    Color(0xffffcc4a),Color(0xff7dc4ff))
internal val LightColors=RidgeColors(true,Color(0xfff6f5f0),Color(0xfffffefa),
    Color(0xffeeeee7),Color(0xffdbdcd3),Color(0xff555c54),Color(0xff1c211e),
    Color(0xff343a33),Color(0xff23533d),Color(0xffe4eddf),Color(0xffa33628),
    Color(0xff805012),Color(0xff235983))

internal fun ridgeColors(light:Boolean,contrast:Boolean):RidgeColors {
    val c=if(light) LightColors else DarkColors
    if(!contrast)return c
    return c.copy(muted=c.title,body=c.title,rule=c.muted,
        accent=if(light)Color(0xff133523) else Lime)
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
val PrimaryFill @Composable @ReadOnlyComposable get()=if(Daylight)Accent else Lime
val OnPrimaryFill @Composable @ReadOnlyComposable get()=if(Daylight)Color.White else Ink
val Alert @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.alert
val Sunny @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.amber
val Blue @Composable @ReadOnlyComposable get()=LocalRidgeColors.current.blue

@Composable
internal fun AppearancePicker(store:Store,close:()->Unit){
    val mode=Appearance.read(store)
    val systemDark=isSystemInDarkTheme()
    Sheet("外观",close){
        Appearance.entries.forEach{item->
            val swatch=ridgeColors(item.light(systemDark),false)
            val active=item==mode
            Row(Modifier.fillMaxWidth().touch(item.title){ store.set("appearance",item.name);close() }
                .padding(horizontal=18.dp,vertical=11.dp),verticalAlignment=V){
                Column(Modifier.size(48.dp,54.dp).panel(11,swatch.base).padding(6.dp),
                    verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Box(Modifier.fillMaxWidth(.68f).height(4.dp).panel(2,swatch.title))
                    Box(Modifier.fillMaxWidth().weight(1f).panel(4,swatch.soft))
                    Box(Modifier.fillMaxWidth().height(7.dp).panel(4,swatch.accent))
                }
                Gap(14)
                Column(Modifier.weight(1f)){
                    Label(item.title,16,if(active)Accent else Paper,true)
                    if(item==Appearance.SYSTEM)Label(if(systemDark)"系统当前为深色" else "系统当前为浅色",12,Muted)
                }
                if(active)Glyph(Ic.Check,22,Accent)
            }
        }
    }
}
