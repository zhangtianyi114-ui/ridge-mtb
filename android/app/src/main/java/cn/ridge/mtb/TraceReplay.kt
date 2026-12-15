package cn.ridge.mtb

import android.graphics.Path as AndroidPath
import android.graphics.PathMeasure
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.unit.*
import kotlin.math.*

internal fun distancesAlong(nodes:List<Offset>,splits:Set<Int>):DoubleArray {
    val result=DoubleArray(nodes.size)
    for(i in 1 until nodes.size) {
        val segment=if(i in splits)0.0 else (nodes[i]-nodes[i-1]).getDistance().toDouble()
        result[i]=result[i-1]+segment
    }
    return result
}

internal fun Plot.visibleEnd(progress:Float):Pair<Int,Offset>? {
    val index=cumulative.indexAt(progress)
    if(index<0)return null
    return index to positionAt(index,cumulative.fractionAt(index,progress))
}

/** Cache complete spans in screen pixels. Scrubbing a large local GPX
 * rebuilds only the active span, including its interpolated endpoint. */
internal class TracePathCache(private val plot:Plot) {
    private val parts=ArrayList<Path>()
    private val tip=Path()
    private var count=0
    private var scale=0f
    private var center=Offset.Zero
    private var origin=Offset.Zero

    private fun screen(p:Offset)=center+(p-origin)*scale
    private fun pathTo(path:Path,start:Int,end:Int){
        for(i in start..end){
            val p=screen(plot.nodes[i])
            if(i==start || i in plot.splits)path.moveTo(p.x,p.y) else path.lineTo(p.x,p.y)
        }
    }
    fun prepare(index:Int,position:Offset,zoom:Float,mid:Offset,anchor:Offset) {
        if(zoom!=scale || mid!=center || anchor!=origin) {
            parts.clear()
            scale=zoom
            center=mid
            origin=anchor
        }
        val span=512
        count=index/span
        while(parts.size<count) {
            val start=parts.size*span
            val path=Path()
            pathTo(path,start,start+span)
            parts.add(path)
        }
        tip.reset()
        pathTo(tip,count*span,index)
        if(position!=plot.nodes[index]){
            val pt=screen(position)
            tip.lineTo(pt.x,pt.y)
        }
    }
    fun forEachVisible(draw:(Path)->Unit){
        for(i in 0 until count)draw(parts[i])
        draw(tip)
    }
}

@Composable
private fun DemoPath(t:Trail,progress:State<Float>) {
    val route=remember(t.id){path(t.path)}
    val measure=remember(route){PathMeasure(route,false)}
    val partial=remember(route){AndroidPath()}
    val outline=remember{stroke(Ink,9.5f)}
    val ink=remember{stroke(Lime,5.1f)}
    val roads=remember{listOf(path(Terrain.road),path(Terrain.trails),path(Terrain.streets))}
    val lines=remember{stroke(DarkColors.title.copy(.36f),1.65f)}
    Canvas(Modifier.fillMaxSize().desc("${t.name} · 模拟路线轮廓")) {
        val c=drawContext.canvas.nativeCanvas
        val scale=min(size.width/375f,size.height/338f)
        c.save()
        c.translate(center.x,center.y)
        c.scale(scale,scale)
        c.translate(-200f,-233f)
        roads.forEach{c.drawPath(it,lines)}
        partial.rewind()
        val at=progress.value.coerceIn(0f,1f)
        measure.getSegment(0f,measure.length*at,partial,true)
        c.drawPath(partial,outline);c.drawPath(partial,ink)
        val start=measure.position(0f)
        c.drawCircle(start.x,start.y,11f,fill(DarkColors.title));c.drawCircle(start.x,start.y,8f,fill(Ink))
        val tip=measure.position(at)
        c.drawCircle(tip.x,tip.y,17f,fill(Lime.copy(.25f)))
        c.drawCircle(tip.x,tip.y,8f,fill(Ink));c.drawCircle(tip.x,tip.y,5.6f,fill(Lime))
        c.restore()
    }
}

/** All visual feedback derives from a committed ride. Dummy loops and
 * recorded tracks use different data sources and never share geometry. */
@Composable
internal fun ReportMap(ride:Ride,fixes:List<Fix>?,expanded:Boolean,resize:()->Unit) {
    val n=LocalNav.current
    val saved=remember(ride.id){n.savedRide==ride.id}
    val source=remember(ride.id){if(saved)n.saveOrigin else null}
    val demo=trails.getOrNull(ride.trail)
    val pending=fixes==null && demo==null && ride.fixes>0
    val plot=remember(fixes){fixes?.let(::project)}
    val valid=demo!=null || (plot?.cumulative?.lastOrNull()?:0.0)>0.0
    val transfer=remember{Animatable(if(source==null)1f else 0f)}
    val reveal=remember{Animatable(if(saved)0f else 1f)}
    var replay by remember{mutableIntStateOf(0)}
    var offset by remember{mutableStateOf(Offset.Zero)}
    var ready by remember{mutableStateOf(false)}
    val height by animateDpAsState(if(expanded)385.dp else 259.dp,spring(.92f,550f),label="Report map")
    LaunchedEffect(ride.id){
        if(saved){
            n.savedRide=null
            n.saveOrigin=null
        }
    }
    LaunchedEffect(ready,pending,replay){
        if(pending || !ready || (!saved && replay==0))return@LaunchedEffect
        if(replay==0 && source!=null)transfer.animateTo(1f,tween(238,easing=RidgeEase))
        if(valid){
            reveal.snapTo(0f)
            reveal.animateTo(1f,tween(if(replay==0)445 else 1050,easing=CubicBezierEasing(.3f,.08f,.26f,1f)))
        }
    }
    if(!pending && !valid){
        if(saved)Tag("骑行已保存")
        Gap(9)
        TextBlock(when{
            ride.fixes==0->"这次骑行没有收到可用的 GPS 点，仅保存了计时。"
            fixes.isNullOrEmpty()->"未能读取轨迹，仍可查看骑行统计。"
            else->"仅有孤立的定位点，无法绘制连续轨迹。"
        },Sunny,14,Modifier.padding(vertical=9.dp))
        return
    }
    Box(Modifier.fillMaxWidth().height(height).onGloballyPositioned{
        offset=it.positionInWindow()
        ready=true
    }){
        Box(Modifier.fillMaxSize().panel(20).touch("重播轨迹"){if(valid)replay++}){
            if(demo!=null){
                Thumb(R.drawable.night,Modifier.fillMaxSize())
                DemoPath(demo,reveal.asState())
            }else if(fixes!=null)TracePlot(fixes,Modifier.fillMaxSize(),playback=reveal.asState(),reportPlot=plot)
            Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=V){
                Label(if(demo!=null)"完整路线示意 · 模拟" else "↑ N   ·   ${ride.fixes} 个轨迹点",
                    12,DarkColors.title,true,Modifier.panel(14,Night.copy(.68f)).padding(11.dp,6.dp))
                Spacer(Modifier.weight(1f))
                RoundIcon(if(expanded)Ic.Minus else Ic.Expand,"切换轨迹大小",bg=Night.copy(.80f),tint=Snow,action=resize)
            }
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),verticalAlignment=V){
                Row(Modifier.panel(16,Night.copy(.86f)).touch("重播轨迹"){if(valid)replay++}
                    .padding(12.dp,8.dp),verticalAlignment=V){
                    Glyph(Ic.Play,15,Lime,true);Gap(6);Label("重播",13,DarkColors.title,true)
                }
                Spacer(Modifier.weight(1f))
                if(saved)Row(Modifier.panel(16,Moss.copy(.93f)).padding(10.dp,7.dp),verticalAlignment=V){
                    Glyph(Ic.Check,16,Accent);Gap(5)
                    Label(if(demo!=null)"模拟骑行已保存" else "骑行已保存",12,Accent,true)
                }
            }
        }
        if(source!=null)Canvas(Modifier.matchParentSize()){
            val v=transfer.value
            if(v>=1f || !valid)return@Canvas
            val destination=if(demo!=null) {
                val start=PathMeasure(path(demo.path),false).position(0f)
                center+(start-Offset(200f,233f))*min(size.width/375f,size.height/338f)
            }else if(plot!=null){
                val pad=42.dp.toPx()
                val k=min((size.width-2*pad)/max(plot.right-plot.left,65f),(size.height-126.dp.toPx())/max(plot.bottom-plot.top,65f))
                center+(plot.nodes.first()-Offset((plot.left+plot.right)/2,(plot.top+plot.bottom)/2))*k
            }else center
            val spot=lerp(source-offset,destination,v)+Offset(sin(v*PI.toFloat())*36.dp.toPx(),0f)
            val radius=(5f+(1f-v)*18f).dp.toPx()
            drawCircle(Lime.copy(.23f),radius*1.8f,spot)
            drawCircle(Lime,radius,spot)
        }
    }
}
