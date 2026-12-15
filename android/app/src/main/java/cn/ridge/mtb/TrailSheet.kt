package cn.ridge.mtb

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlin.math.*

internal fun sheetStops(height:Float,width:Float,header:Float,controls:Float):List<Float> {
    val expanded=min(height*.245f,237f).coerceAtLeast(min(114f,height*.27f))
    // The folded sheet keeps the title and grade. Stats are available one stop up.
    val collapsed=(height-min(header,79f)-controls-6).coerceIn(expanded,height*.86f)
    // Leave the summary visible without a thin sliver of the next card.
    val normal=(height-header-controls-11).coerceAtLeast(height*.54f)
    val middle=minOf(height*(if(width<height).71f else .52f),normal,collapsed-68f)
    return listOf(expanded,middle.coerceIn(expanded,collapsed),collapsed).distinct()
}

internal fun targetStop(y:Float,velocity:Float,stops:List<Float>):Int {
    val predicted=y+velocity.coerceIn(-2250f,2250f)*.11f
    val next=stops.indices.minBy{abs(stops[it]-predicted)}
    return when {
        velocity>500f -> max(next,stops.indexOfFirst{it>y+6f}.let{if(it<0)stops.lastIndex else it})
        velocity< -500f -> min(next,stops.indexOfLast{it<y-6f}.coerceAtLeast(0))
        else->next
    }
}

@Stable
private class TrailSheetState(val stops:List<Float>,index:Int,val density:Float,
                              private val scope:CoroutineScope,val saved:(Int)->Unit) {
    var top by mutableFloatStateOf(stops[index.coerceAtMost(stops.lastIndex)])
    private var animation:Job?=null
    private var moved=false
    fun drag(delta:Float):Float {
        animation?.cancel()
        val old=top
        top=(top+delta/density).coerceIn(stops.first(),stops.last())
        if(old!=top)moved=true
        return (top-old)*density
    }
    fun settle(velocity:Float=0f,at:Int=targetStop(top,velocity/density,stops)) {
        animation?.cancel()
        moved=false
        saved(at)
        animation=scope.launch {
            animate(top,stops[at],initialVelocity=(velocity/density).coerceIn(-1800f,1800f),
                animationSpec=spring(.87f,565f)){y,_-> top=y.coerceIn(stops.first(),stops.last()) }
            top=stops[at]
        }
    }
    fun toggle() {
        val now=stops.indices.minBy{abs(stops[it]-top)}
        settle(at=if(now==stops.lastIndex)(now-1).coerceAtLeast(0) else stops.lastIndex)
    }
    val scroll=object:NestedScrollConnection{
        override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset {
            if(source!=NestedScrollSource.UserInput || available.y>=0f || top<=stops.first())return Offset.Zero
            return Offset(0f,drag(available.y))
        }
        override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset {
            if(source!=NestedScrollSource.UserInput || available.y<=0f)return Offset.Zero
            return Offset(0f,drag(available.y))
        }
        override suspend fun onPreFling(available:Velocity):Velocity {
            if(!moved)return Velocity.Zero
            val passed=top==stops.first() && available.y<0f
            settle(available.y)
            return if(passed)Velocity.Zero else Velocity(0f,available.y)
        }
    }
}

// The visible frame follows the sheet. The native map keeps one texture size.
// Only the clipping frame and controls need to move while dragging.
@Composable
internal fun TrailSheet(t:Trail,selected:Float?,scroll:ScrollState,
                        header:@Composable ColumnScope.()->Unit,
                        body:@Composable ColumnScope.()->Unit){
    val density=LocalDensity.current
    val scope=rememberCoroutineScope()
    var stop by rememberSaveable(t.id){mutableIntStateOf(1)}
    var headerHeight by remember{mutableFloatStateOf(168f)}
    val controls=LocalDockSpace.current.value+82f
    BoxWithConstraints(Modifier.fillMaxSize()){
        val stops=sheetStops(maxHeight.value,maxWidth.value,headerHeight,controls)
        val state=remember(stops,density){
            TrailSheetState(stops,stop,density.density,scope){stop=it}
        }
        Layout(modifier=Modifier.fillMaxSize(),content={
            if(t.mapped)GeographicMap(t,Modifier.fillMaxSize(),selected=selected,
                surfaceHeight=((stops.last()+28f)*density.density).roundToInt())
            else RouteMap(t,Modifier.fillMaxSize(),selected=selected)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart=26.dp,topEnd=26.dp))
                .background(Brush.verticalGradient(listOf(Near,Base))).nestedScroll(state.scroll)){
                Box(Modifier.fillMaxWidth().height(30.dp)
                    .draggable(rememberDraggableState{state.drag(it)},Orientation.Vertical,
                        onDragStopped={state.settle(it)})
                    .desc(if(stop==stops.lastIndex)"展开路线详情" else "收起路线详情").touch{
                        if(scroll.value>0)scope.launch{scroll.scrollTo(0)}
                        state.toggle()
                    },contentAlignment=Alignment.Center){
                    Box(Modifier.size(42.dp,4.dp).panel(4,Muted.copy(.60f)))
                    Glyph(Ic.Down,18,Muted,mod=Modifier.align(Alignment.CenterEnd).padding(end=22.dp)
                        .graphicsLayer{rotationZ=if(stop==stops.lastIndex)180f else 0f})
                }
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal=21.dp)){
                    Column(Modifier.fillMaxWidth().onSizeChanged{headerHeight=it.height/density.density+30f},content=header)
                    body()
                }
            }
        }) { children,limits->
            val top=(state.top*density.density).roundToInt()
            val map=children[0].measure(Constraints.fixed(limits.maxWidth,top+28.dp.roundToPx()))
            val panel=children[1].measure(Constraints.fixed(limits.maxWidth,limits.maxHeight-(stops.first()*density.density).roundToInt()))
            layout(limits.maxWidth,limits.maxHeight) {
                map.place(0,0)
                panel.place(0,top)
            }
        }
    }
}
