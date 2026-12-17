package cn.ridge.mtb

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal enum class DockStyle(val title:String) {
    SOLID("简约蓝"), BLUE("通透蓝"), SILVER("银灰");

    companion object {
        fun read(name:String)=entries.firstOrNull{it.name==name} ?: SOLID
    }
}

internal var Store.dockStyle:DockStyle
    get()=DockStyle.read(str("dock-style"))
    set(value)=set("dock-style",value.name)

// Solid navigation owns its space. Glass overlays the page, so only that
// style needs extra scroll clearance under the last item.
@Immutable
internal class DockLayout(style:DockStyle,systemBottom:Dp,labelHeight:Dp) {
    val solid=style==DockStyle.SOLID
    val height=maxOf(64.dp,44.dp+labelHeight)
    val reserved=if(solid)height+systemBottom else 0.dp
    val miniBottom=if(solid)height+8.dp else 91.dp
    private val end=if(solid)8.dp else systemBottom+96.dp
    fun clearance(mini:Boolean)=if(mini)end+56.dp else end
}

internal fun RidgeColors.dockBackground()=when {
    highContrast -> if(light)Color.White else Color.Black
    light -> Color.White
    else -> Color(0xff121316)
}

@Composable
internal fun SolidDock(height:Dp,mod:Modifier) {
    val nav=LocalNav.current
    val motion=rememberDockMotion(nav)
    val colors=LocalRidgeColors.current
    val active=colors.accent
    val count=Tab.entries.size
    val edge=if(colors.highContrast)1.dp else .5.dp
    Row(mod.fillMaxWidth().background(colors.dockBackground()).navigationBarsPadding()
        .height(height).selectableGroup().dockGestures(motion,nav,select=nav::selectTab)
        .drawBehind {
            drawRect(colors.rule,size=Size(size.width,edge.toPx()))
            // The indicator and touch slots share the same four-dp inset.
            val inset=4.dp.toPx()
            val step=(size.width-2*inset)/count
            val x=inset+step*(motion.x.value+.5f)
            val width=minOf(30.dp.toPx(),step*.5f)
            drawRoundRect(active,Offset(x-width/2,0f),Size(width,3.dp.toPx()),CornerRadius(2.dp.toPx()))
        }.padding(horizontal=4.dp)) {
        Tab.entries.forEach { tab ->
            val selected=nav.tab==tab
            val tint by animateColorAsState(if(selected)active else colors.muted,tween(145),label="Tab color")
            Column(Modifier.weight(1f).fillMaxHeight()
                .selectable(selected,role=Role.Tab,interactionSource=remember{MutableInteractionSource()},
                    indication=null){nav.selectTab(tab.ordinal)},
                verticalArrangement=Arrangement.Center,horizontalAlignment=H) {
                Glyph(tab.icon,23,tint,stroke=if(selected)2.25f else 1.85f,mod=Modifier.graphicsLayer {
                    val press=motion.lift.value*lensCoverage(motion.x.value-tab.ordinal)
                    scaleX=1f+.08f*press
                    scaleY=scaleX
                })
                Gap(3)
                Label(tab.label,12,tint,selected)
            }
        }
    }
}
