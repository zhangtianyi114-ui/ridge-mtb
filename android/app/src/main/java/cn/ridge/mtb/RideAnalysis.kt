package cn.ridge.mtb

import android.graphics.PathMeasure
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlin.math.*

private val speedPalette=listOf(Color(0xFF76BAFE),Color(0xFF46DDD4),Color(0xFF9BF573),Lime,DarkColors.amber,Color(0xFFFF8255))

private fun speedColor(v:Double,top:Double):Color {
    val s=(v/top.coerceAtLeast(1.0)).coerceIn(0.0,.99999).toFloat()*speedPalette.lastIndex
    val index=s.toInt()
    return lerp(speedPalette[index],speedPalette[index+1],s-index)
}

private class ColoredLine(val points:List<RidePoint>,val shape:String?) {
    private val plot=if(shape==null)project(points.mapNotNull{it.gps}) else null
    val projected=plot?.nodes?:run {
        val measure=PathMeasure(path(requireNotNull(shape)),false)
        points.map{measure.position((it.meters/points.last().meters).toFloat())}
    }
    val x=projected.minOf{it.x}
    val y=projected.minOf{it.y}
    val width=projected.maxOf{it.x}-x
    val height=projected.maxOf{it.y}-y
    val origin=Offset(x+width/2,y+height/2)
    val peak=points.maxOf{it.kph}.coerceAtLeast(1.0)
    val colors=points.map{speedColor(it.kph,peak)}
    fun position(at:RidePoint):Offset {
        if(plot!=null && at.gps!=null)return plot.locate(at.gps)
        val d=at.meters
        var lo=0
        var hi=points.lastIndex
        while(lo<hi){
            val mid=(lo+hi+1) ushr 1
            if(points[mid].meters<=d)lo=mid else hi=mid-1
        }
        val a=points[lo]
        val b=points.getOrNull(lo+1)?:return projected.last()
        if(b.split || a.meters==b.meters)return projected[lo]
        return androidx.compose.ui.geometry.lerp(projected[lo],projected[lo+1],
            ((d-a.meters)/(b.meters-a.meters)).toFloat().coerceIn(0f,1f))
    }
}

@Composable
private fun RunMap(ride:Ride,data:List<RidePoint>,run:Int,at:RidePoint,playing:Boolean,toggle:()->Unit) {
    var onlineSelected by rememberSaveable(ride.id){mutableStateOf(false)}
    val db=LocalNav.current.store
    val online=db.mapAllowed(onlineSelected)
    var layers by remember{mutableStateOf(false)}
    if(layers)MapLayers(online,{layers=false},{onlineSelected=false}){onlineSelected=true}
    val mapAvailable=BuildConfig.MAPBOX_AVAILABLE && !ride.isDemo
    val shape=when{
        ride.id==EXAMPLE_ID && run>=0->RUN_SHAPE
        ride.isDemo->trails[ride.trail].path
        else->null
    }
    val cursor=rememberUpdatedState(at)
    val geometry=remember(data){if(mapAvailable)TrackGeometry(data.mapNotNull{it.gps}) else null}
    Column {
        Box(Modifier.fillMaxWidth().height(220.dp).panel(21,Color(0xFF14201F))){
            if(online && geometry!=null){
                TrackSurface(geometry,true,Modifier.fillMaxSize(),position=at.gps)
                RoundIcon(Ic.Layers,"切换地图图层",Modifier.align(Alignment.BottomEnd).padding(10.dp,32.dp),Snow,Night.copy(.88f)){layers=true}
            }
            else {
                val line=remember(data,shape){ColoredLine(data,shape)}
                if(ride.isDemo)Thumb(R.drawable.night,Modifier.fillMaxSize().graphicsLayer{alpha=.82f})
                Spacer(Modifier.matchParentSize().desc("速度着色轨迹，沿途位置与曲线同步").drawWithCache {
                    val scale=min((size.width-55.dp.toPx())/line.width.coerceAtLeast(1f),
                        (size.height-100.dp.toPx())/line.height.coerceAtLeast(1f))
                    val offset=size.center-Offset(0f,2.dp.toPx())
                    fun screen(node:Offset)=offset+(node-line.origin)*scale
                    val screenPoints=line.projected.map{screen(it)}
                    val outline=Path()
                    val strokes=mutableListOf<Pair<Path,Color>>()
                    var colorIndex=-1
                    var stroke=Path()
                    screenPoints.forEachIndexed{i,p->
                        if(i==0 || data[i].split) {
                            outline.moveTo(p.x,p.y)
                            colorIndex=-1
                        }else{
                            outline.lineTo(p.x,p.y)
                            val c=(data[i].kph/line.peak*31).roundToInt()
                            if(c!=colorIndex){
                                colorIndex=c
                                stroke=Path().apply{moveTo(screenPoints[i-1].x,screenPoints[i-1].y)}
                                strokes.add(stroke to line.colors[i])
                            }
                            stroke.lineTo(p.x,p.y)
                        }
                    }
                    val strokeStyle=Stroke(4.3.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round)
                    val casing=Stroke(7.6.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round)
                    onDrawBehind {
                        if(!ride.isDemo){
                            val step=30.dp.toPx()
                            for(i in 0..(size.width/step).toInt())drawLine(DarkColors.title.copy(.06f),Offset(i*step,0f),Offset(i*step,size.height))
                            for(i in 0..(size.height/step).toInt())drawLine(DarkColors.title.copy(.06f),Offset(0f,i*step),Offset(size.width,i*step))
                        }
                        drawPath(outline,Night.copy(.78f),style=casing)
                        strokes.forEach{(path,c)->drawPath(path,c,style=strokeStyle)}
                        drawCircle(Ink,6.dp.toPx(),screenPoints.first())
                        drawCircle(Lime,4.dp.toPx(),screenPoints.first())
                        drawCircle(Ink,6.dp.toPx(),screenPoints.last())
                        drawCircle(DarkColors.title,4.dp.toPx(),screenPoints.last())
                        val p=screen(line.position(cursor.value))
                        val ink=speedColor(cursor.value.kph,line.peak)
                        drawCircle(ink.copy(.25f),14.dp.toPx(),p)
                        drawCircle(Night,8.dp.toPx(),p)
                        drawCircle(DarkColors.title,6.9.dp.toPx(),p)
                        drawCircle(ink,4.7.dp.toPx(),p)
                    }
                })
                Label(if(ride.isDemo)"示意轨迹" else "北向轨迹",11,DarkColors.body,true,
                    Modifier.align(Alignment.TopStart).padding(10.dp).panel(13,Night.copy(.75f)).padding(10.dp,5.dp))
                Label("${decimal(at.kph)} km/h",13,DarkColors.title,true,
                    Modifier.align(Alignment.TopEnd).padding(10.dp).panel(14,Night.copy(.8f)).padding(10.dp,5.dp))
                Row(Modifier.align(Alignment.BottomStart).padding(10.dp).panel(13,Night.copy(.76f)).padding(10.dp,5.dp),verticalAlignment=V){
                    Label("慢",11,DarkColors.body);Gap(6)
                    Box(Modifier.size(75.dp,5.dp).background(Brush.horizontalGradient(speedPalette)))
                    Gap(6);Label("快",11,DarkColors.body)
                }
                RoundIcon(if(playing)Ic.Pause else Ic.Play,if(playing)"暂停回放" else "播放轨迹",
                    Modifier.align(Alignment.BottomEnd).padding(6.dp),Lime,Night.copy(.88f),true,20,43,toggle)
            }
        }
        if(mapAvailable)Row(Modifier.fillMaxWidth(),verticalAlignment=V) {
            Row(Modifier.height(43.dp).touch{if(db.mapAllowed())onlineSelected=!online else layers=true},verticalAlignment=V) {
                Glyph(if(online)Ic.Trail else Ic.Map,17,Accent)
                Gap(7);Label(if(online)"按速度显示轨迹" else "查看在线地图",13,Accent,true)
            }
            Spacer(Modifier.weight(1f))
            if(online)RoundIcon(if(playing)Ic.Pause else Ic.Play,if(playing)"暂停回放" else "播放轨迹",tint=Accent,filled=true,action=toggle)
        }
    }
}

private fun Modifier.dragProfile(progress:Float,seek:(Float)->Unit):Modifier = systemGestureExclusion().semantics {
    progressBarRangeInfo=ProgressBarRangeInfo(progress,0f..1f)
    setProgress { seek(it.coerceIn(0f,1f));true }
}.pointerInput(Unit){
    awaitEachGesture{
        val down=awaitFirstDown(false)
        var dragging=false
        val pad=8.dp.toPx()
        fun update(p:Offset)=seek(((p.x-pad)/(size.width-2*pad).coerceAtLeast(1f)).coerceIn(0f,1f))
        while(true){
            val change=awaitPointerEvent().changes.firstOrNull{it.id==down.id}?:break
            if(change.isConsumed)break
            val delta=change.position-down.position
            if(!dragging && abs(delta.y)>viewConfiguration.touchSlop && abs(delta.y)>abs(delta.x))break
            if(!change.pressed || abs(delta.x)>viewConfiguration.touchSlop)dragging=true
            if(dragging){
                update(change.position)
                change.consume()
            }
            if(!change.pressed)break
        }
    }
}

@Composable
private fun ProfileChart(
    data:List<RidePoint>,other:List<RidePoint>?,at:RidePoint,altitude:Boolean,progress:Float,seek:(Float)->Unit
) {
    val grid=Paper
    val tint=if(altitude)Blue else Accent
    val current=rememberUpdatedState(at)
    val change=rememberUpdatedState(seek)
    val label=if(altitude)"海拔" else "速度"
    val span=data.last().meters
    fun value(p:RidePoint):Double?=if(altitude)p.height else p.kph
    val values=remember(data,other,altitude) {
        data.mapNotNull(::value)+other.orEmpty().mapNotNull(::value)
    }
    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=V) {
        Label(label,13,tint,true);Gap(9)
        if(other!=null) {
            Box(Modifier.size(17.dp,1.dp).background(Paper.copy(.6f)))
            Gap(5)
            Label(if(at.meters>other.last().meters)"上趟 —" else "上趟 "+decimal(other.valueAt(at.meters).kph),12,Muted)
        }
        Spacer(Modifier.weight(1f))
        Label(if(altitude)at.height?.let{"${it.roundToInt()} m"}?:"无海拔" else "${decimal(at.kph)} km/h",15,Paper,true)
    }
    if(values.isEmpty()){
        TextBlock("该路段没有有效海拔样本。",Muted,12,Modifier.padding(vertical=12.dp));return
    }
    Spacer(Modifier.fillMaxWidth().height(87.dp).desc("拖动${label}曲线查看沿途位置")
        // Put the end dots inside a hittable gutter, including a drag
        // that starts exactly on the final sample near the system edge.
        .dragProfile(progress){change.value(it)}.padding(horizontal=8.dp)
        .drawWithCache{
            val low=values.min()
            val range=(values.max()-low).coerceAtLeast(1.0)
            val pad=8.dp.toPx()
            fun y(v:Double)=size.height-pad-((v-low)/range).toFloat()*(size.height-2*pad)
            val tracks=mutableListOf<Pair<Path,Path?>>()
            fun lines(points:List<RidePoint>,shaded:Boolean){
                var path:Path?=null
                var first=0f
                var last=0f
                fun flush(){
                    val edge=path?:return
                    val shade=if(!shaded)null else Path().apply {
                        addPath(edge)
                        lineTo(last,size.height)
                        lineTo(first,size.height)
                        close()
                    }
                    tracks.add(edge to shade)
                    path=null
                }
                for(p in points){
                    val v=value(p)
                    if(p.split || v==null)flush()
                    if(p.meters>span+.001)break
                    if(v==null)continue
                    val x=(p.meters/span).toFloat()*size.width
                    val line=path
                    if(line==null){
                        first=x
                        path=Path().apply{moveTo(x,y(v))}
                    }else line.lineTo(x,y(v))
                    last=x
                }
                flush()
            }
            lines(data,true)
            if(other!=null)lines(other,false)
            val dash=PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(),3.dp.toPx()))
            val brush=Brush.verticalGradient(listOf(tint.copy(.32f),tint.copy(.015f)))
            onDrawBehind{
                for(i in 0..2){
                    val y=pad+(size.height-2*pad)*i/2
                    drawLine(grid.copy(.11f),Offset(0f,y),Offset(size.width,y),1.dp.toPx(),pathEffect=dash)
                }
                tracks.forEach{(edge,fill)->
                    if(fill!=null) {
                        drawPath(fill,brush)
                        drawPath(edge,tint,style=Stroke(1.65.dp.toPx(),join=StrokeJoin.Round))
                    }else drawPath(edge,grid.copy(.75f),style=Stroke(1.35.dp.toPx(),pathEffect=dash))
                }
                val point=current.value
                val x=(point.meters/span).toFloat()*size.width
                drawLine(grid.copy(.7f),Offset(x,0f),Offset(x,size.height),1.dp.toPx())
                value(point)?.let{v->
                    drawCircle(Night,5.dp.toPx(),Offset(x,y(v)))
                    drawCircle(tint,3.5.dp.toPx(),Offset(x,y(v)))
                }
            }
        })
}

@Composable
internal fun RideAnalysis(ride:Ride,series:List<RidePoint>,selected:Int,onSelect:(Int)->Unit) {
    val lap=ride.laps.getOrNull(selected)
    val data=remember(series,lap){
        val sliced=series.sliceLap(lap)
        if(ride.isDemo)sliced else displayAnalysis(sliced)
    }
    val previous=ride.laps.getOrNull(selected-1)
    val comparable=remember(lap,previous){lap!=null && previous!=null && lap.comparableTo(previous)}
    val other=remember(comparable,series,previous){
        if(!comparable)emptyList() else {
            val sliced=series.sliceLap(previous)
            if(ride.isDemo)sliced else displayAnalysis(sliced)
        }
    }
    var compare by rememberSaveable(ride.id,selected){ mutableStateOf(false) }
    var seekProgress by rememberSaveable(ride.id,selected){mutableFloatStateOf(.54f)}
    var replayTime by rememberSaveable(ride.id,selected){mutableStateOf<Long?>(null)}
    var playing by remember(ride.id,selected){mutableStateOf(false)}
    if(ride.laps.isNotEmpty()){
        val scroll=rememberScrollState()
        LaunchedEffect(selected){if(selected==ride.laps.lastIndex)scroll.scrollTo(scroll.maxValue)}
        Row(Modifier.horizontalScroll(scroll),horizontalArrangement=Arrangement.spacedBy(7.dp)){
            Chip("全程",selected<0){onSelect(-1)}
            ride.laps.indices.forEach{i->Chip("第 ${i+1} 趟",selected==i){onSelect(i)}}
        }
        Gap(8)
    }
    if(data.size<2 || data.last().meters<.05) {
        Empty(Ic.Map,"没有可分析的轨迹","需要至少两个连续且有位移的轨迹点。")
        return
    }
    val length=data.last().meters
    val at=data.replayAt(replayTime,seekProgress)
    val p=(at.meters/length).toFloat().coerceIn(0f,1f)
    LaunchedEffect(playing,data){
        if(!playing)return@LaunchedEffect
        val first=data.first().ms
        val end=data.last().ms
        val current=replayTime?:at.ms
        val start=if(current>=end)first else current.coerceAtLeast(first)
        val duration=(end-first).coerceAtLeast(1L)
        replayTime=start
        animate(0f,1f,animationSpec=tween(
            ((end-start)*14500/duration).toInt().coerceIn(350,14500),easing=LinearEasing)){
                value,_->replayTime=start+((end-start).toDouble()*value).toLong()
        }
        replayTime=end
        playing=false
    }
    RunMap(ride,data,selected,at,playing){playing=!playing}
    Gap(11)
    Row(Modifier.fillMaxWidth()) {
        DataPair("已骑距离",decimal(at.meters/1000,2),22,"km",Modifier.weight(1f))
        DataPair(if(lap==null)"骑行用时" else "本趟计时",lapTime(at.ms),22,mod=Modifier.weight(1f))
        DataPair("当前坡度",gradeText(at.grade),22,mod=Modifier.weight(.91f))
    }
    Gap(9)
    if(other.isNotEmpty()) {
        val gap=at.ms-other.valueAt(at.meters).ms
        Row(Modifier.fillMaxWidth(),verticalAlignment=V){
            Label(if(!compare)"按相同距离对齐" else if(at.meters>other.last().meters)"已超出上趟距离"
                else if(abs(gap)<50)"与上趟持平" else (if(gap<0)"领先" else "落后")+"上趟 ${decimal(abs(gap)/1000.0)} 秒",
                13,if(!compare)Muted else if(gap<=0)Accent else Sunny,true,Modifier.weight(1f))
            Chip(if(compare)"对比中 · 第 $selected 趟" else "与上一趟对比",compare){compare=!compare}
        }
    } else if(selected>0)Label("两趟轨迹不同或不连续，无法同路段对比。",12,Muted,lines=2)
    Gap(7)
    Column(Modifier.fillMaxWidth().panel(19).padding(horizontal=6.dp,vertical=12.dp)) {
        val seek:(Float)->Unit={playing=false;replayTime=null;seekProgress=it}
        ProfileChart(data,if(compare)other.takeIf{it.isNotEmpty()} else null,at,false,p,seek)
        Gap(10)
        ProfileChart(data,null,at,true,p,seek)
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),horizontalArrangement=Arrangement.SpaceBetween){
            Label("0",11,Muted);Label(decimal(length/2000,2),11,Muted);Label("${decimal(length/1000,2)} km",11,Muted)
        }
    }
    Gap(7)
    TextBlock("拖动任一曲线，同步查看地图位置、时间和坡度。"+if(compare)"虚线为上趟速度，仅对比相同距离范围。" else "",Muted,12)
    if(other.isNotEmpty() && previous!=null && lap!=null && !lap.matches(previous)){
        Gap(5)
        TextBlock("两趟的起终点或里程有偏差，对比仅供参考，不计入个人最佳。",Sunny,12)
    }
}
