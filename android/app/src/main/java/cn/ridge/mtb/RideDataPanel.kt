package cn.ridge.mtb

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// The three stops expose the speed/time row, the trip summary, and the lap row.
// Keep the physical pause buttons outside the drag surface and always on screen.
internal fun ridePanelStops(available:Float,scale:Float):List<Float>{
    val line=scale.coerceIn(1f,1.5f)
    val peek=26f+54*line
    val trip=peek+13+52*line
    val full=trip+13+53*line
    val cap=(available-148).coerceAtLeast(peek).coerceAtMost(available.coerceAtLeast(0f))
    return listOf(peek,trip,full).filter{it<=cap}.ifEmpty{listOf(cap)}
}

internal fun ridePanelTarget(stops:List<Float>,height:Float,velocity:Float):Int {
    val projected=height+velocity.coerceIn(-1700f,1700f)*.075f
    // If the hand never left the nearest stop, a flick should advance just one row.
    return when {
        velocity>480f->stops.indexOfFirst{it>height+4}.let{if(it<0)stops.lastIndex else it}
        velocity< -480f->stops.indexOfLast{it<height-4}.coerceAtLeast(0)
        else->stops.indices.minBy{abs(stops[it]-projected)}
    }
}

@Stable
private class RideSheet(val stops:List<Float>,start:Int,val density:Float,
                        val scope:CoroutineScope,val selected:(Int)->Unit){
    var height by mutableFloatStateOf(stops[start.coerceIn(stops.indices)])
    var target by mutableIntStateOf(start.coerceIn(stops.indices))
    private var springJob:Job?=null
    fun drag(px:Float){
        springJob?.cancel()
        height=(height-px/density).coerceIn(stops.first(),stops.last())
    }
    fun settle(velocity:Float=0f,to:Int=ridePanelTarget(stops,height,-velocity/density)){
        springJob?.cancel()
        val stop=to.coerceIn(stops.indices)
        if(stop!=target)selected(stop)
        target=stop
        springJob=scope.launch{
            animate(height,stops[stop],(-velocity/density).coerceIn(-1500f,1500f),spring(.92f,590f)){v,_->
                height=v.coerceIn(stops.first(),stops.last())
            }
            height=stops[stop]
        }
    }
    fun toggle(){settle(to=if(target==0)1 else 0)}
    fun cancel(){springJob?.cancel()}
}

@Composable
internal fun RideMapSheet(r:Ride,lap:LiveLap,speed:Double?,locked:Boolean,paused:Boolean,
                          visible:Boolean,showLaps:()->Unit,cockpit:()->Unit,
                          map:@Composable (Boolean,Int,(() -> Unit)?)->Unit) {
    val density=LocalDensity.current
    val scope=rememberCoroutineScope()
    val haptic=LocalHapticFeedback.current
    var stop by rememberSaveable(r.id){mutableIntStateOf(if(r.setup.guideRoute==null)1 else 0)}
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()){
        val stops=ridePanelStops(maxHeight.value,density.fontScale)
        val sheet=remember(stops,density,r.id) {
            RideSheet(stops,stop,density.density,scope){
                stop=it
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
        DisposableEffect(sheet){onDispose{sheet.cancel()}}
        val collapsed=sheet.target==0
        var horizontal by remember{ mutableFloatStateOf(0f) }
        androidx.activity.compose.BackHandler(enabled=visible && collapsed && !locked && stops.size>1){sheet.toggle()}
        val surfaceHeight=(constraints.maxHeight-with(density){stops.first().dp.roundToPx()}).coerceAtLeast(1)
        Layout(modifier=Modifier.fillMaxSize(),content={
            Box(Modifier.fillMaxSize().clipToBounds()){map(collapsed,surfaceHeight,if(stops.size>1)sheet::toggle else null)}
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart=21.dp,topEnd=21.dp))
                .background(Base).draggable(rememberDraggableState{sheet.drag(it)},Orientation.Vertical,
                    enabled=!locked && stops.size>1,onDragStopped={sheet.settle(it)})
                .draggable(rememberDraggableState{horizontal+=it},Orientation.Horizontal,enabled=!locked,
                    onDragStarted={horizontal=0f},onDragStopped={speedX->
                        if(horizontal < -44f*density.density || speedX < -540f*density.density)cockpit()
                    })
                .semantics{
                    stateDescription=when(sheet.target){0->"速度和时间";1->"行程数据";else->"分趟和海拔"}
                    if(!locked){
                        if(sheet.target<stops.lastIndex)expand{sheet.settle(to=sheet.target+1);true}
                        if(sheet.target>0)collapse{sheet.settle(to=sheet.target-1);true}
                    }
                }.padding(horizontal=17.dp)){
                val tap=when{
                    locked->Modifier
                    stops.size==1->Modifier.touch("打开码表",cockpit)
                    else->Modifier.touch(if(collapsed)"展开骑行数据" else "收起骑行数据",sheet::toggle)
                }
                Column(Modifier.fillMaxWidth().height(stops.first().dp).then(tap)){
                    Box(Modifier.fillMaxWidth().height(20.dp),contentAlignment=Alignment.Center){
                        if(!locked && stops.size>1)Box(Modifier.size(38.dp,4.dp).panel(3,Muted.copy(.52f)))
                    }
                    Row(Modifier.fillMaxWidth().weight(1f),verticalAlignment=V){
                        Column(Modifier.weight(1.06f)){
                            Label("实时速度 · km/h",12,Muted,true)
                            Num(speed?.let{decimal(it)}?:"—",33,c=Accent)
                        }
                        Column(Modifier.weight(1f),horizontalAlignment=Alignment.End){
                            Label(if(paused)"已暂停" else "骑行时间",12,if(paused)Sunny else Muted,true)
                            Num(hms(r.seconds),29,Modifier.ridgeElement("ride-clock",order=3f))
                        }
                    }
                }
                @Composable fun RowScope.metric(title:String,value:String) {
                    Column(Modifier.weight(1f)){
                        Label(title,12,Muted)
                        Num(value,24)
                    }
                }
                if(stops.size>1){
                    Gap(6);RuleLine()
                    Row(Modifier.fillMaxWidth().height((stops[1]-stops[0]-7f).dp),
                        verticalAlignment=V,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                        metric("距离 · km",r.kmText)
                        metric("累计${r.verticalName} · m",r.verticalText)
                        metric("均速 · km/h",if(r.movingMs>0)decimal(r.movingAvg) else "—")
                    }
                }
                if(stops.size>2){
                    Gap(6);RuleLine()
                    Row(Modifier.fillMaxWidth().height((stops[2]-stops[1]-7f).dp).then(
                        if(locked)Modifier else Modifier.touch("查看分趟成绩",showLaps)),
                        verticalAlignment=V,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        metric("海拔 · m",lap.altitude?.roundToInt()?.toString()?:"—")
                        metric("最高 · km/h",r.peakText)
                        metric(if(lap.active)"本趟用时" else "已完成分趟",if(lap.active)lapTime(lap.ms) else r.laps.size.toString())
                        if(!locked)Glyph(Ic.Arrow,14,Muted)
                    }
                }
            }
        }){children,limits->
            val top=(limits.maxHeight-(sheet.height*density.density).roundToInt()).coerceAtLeast(0)
            val viewport=children[0].measure(Constraints.fixed(limits.maxWidth,top))
            val data=children[1].measure(Constraints.fixed(limits.maxWidth,(stops.last()*density.density).roundToInt()))
            layout(limits.maxWidth,limits.maxHeight){
                viewport.place(0,0)
                data.place(0,top)
            }
        }
    }
}
