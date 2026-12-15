package cn.ridge.mtb

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.shape.RoundedCornerShape
import java.time.Instant
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import kotlin.math.*

// The source gives meteorological bearings (where wind comes from).
// Both compass and particles use the direction of travel, with north up.
internal fun RouteHour.windDrift():Offset? {
    val a=Math.toRadians((downwindDegrees?:return null).toDouble())
    return Offset(sin(a).toFloat(),-cos(a).toFloat())
}

@Composable
private fun BoxScope.FlowField(h:RouteHour,mode:WeatherMode,big:Boolean){
    val wind=h.windDrift()
    val rain=mode==WeatherMode.Rain
    val active=if(rain)(h.rain?:0.0)>0 else wind!=null
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val resumed by lifecycle.currentStateFlow.collectAsState()
    val animate=active && resumed==Lifecycle.State.RESUMED && ValueAnimator.areAnimatorsEnabled() &&
        !LocalNav.current.store.flag("contrast") && LocalWeatherMotion.current
    val phase=remember{mutableFloatStateOf(0f)}
    // Limit the field to 30 Hz. Only the particle canvas reads the clock.
    val rate=if(rain)145f else 14f+min(h.wind?.toFloat()?:0f,55f)*2.4f
    LaunchedEffect(animate,rate){
        if(animate){
            var prev=withFrameNanos{it}
            while(isActive) {
                val now=withFrameNanos{it}
                if(now-prev>=32_000_000L){
                    phase.floatValue=(phase.floatValue+min(70_000_000L,now-prev)*1e-9f*rate)%4096f
                    prev=now
                }
            }
        }
    }
    val angle=remember{Animatable(h.downwindDegrees?.toFloat()?:0f)}
    LaunchedEffect(h.downwindDegrees){
        val a=h.downwindDegrees?:return@LaunchedEffect
        angle.animateTo(angle.value+bearingDelta(angle.value,a.toFloat()),tween(270,easing=FastOutSlowInEasing))
    }
    val tint=if(rain)Drip else Breeze
    val seeds=remember{
        val rng=kotlin.random.Random(8273)
        List(200){Offset(rng.nextFloat(),rng.nextFloat())}
    }
    if(active)Canvas(Modifier.matchParentSize().graphicsLayer{clip=true}){
            val a=Math.toRadians(angle.value.toDouble())
            val dir=if(rain)Offset(0f,1f) else Offset(sin(a).toFloat(),-cos(a).toFloat())
            val shift=phase.floatValue.dp.toPx()
            val margin=24.dp.toPx()
            val w=size.width+margin*2
            val height=size.height+margin*2
            val count=if(rain)min(98,20+((h.rain?:0.0)*10).toInt()) else if(big)152 else 104
            repeat(count){i->
                val depth=(i*31%17)/17f
                val step=shift*(.72f+.44f*depth)
                val x=(seeds[i].x*w+dir.x*step).mod(w)-margin
                val y=(seeds[i].y*height+dir.y*step).mod(height)-margin
                val ripple=if(rain)0f else sin((x+y)*.005f+depth)*.10f
                val tip=Offset(x-dir.y*ripple*9f,y+dir.x*ripple*9f)
                val tail=tip-dir*(if(rain)8.dp.toPx() else (10f+depth*19f).dp.toPx())
                val middle=(tip+tail)*.5f
                drawLine(tint,tail,middle,.8.dp.toPx(),StrokeCap.Round,alpha=.18f)
                drawLine(tint,middle,tip,1.15.dp.toPx(),StrokeCap.Round,alpha=.34f+depth*.38f)
            }
        }
}

// The contour texture is decorative. Values and dots are attached only to
// sampled GPX positions. There is no radar or interpolated weather grid here.
private data class WeatherPin(val progress:Float,val point:Offset,val hour:RouteHour?,val selected:Boolean)
private val ink=Color(0xff112126)
private val chartreuse=Color(0xffcaff55)
private fun weatherWash(h:RouteHour?,mode:WeatherMode):Color?=when(mode){
    WeatherMode.Sky->h?.temperature?.let{
        val cold=Color(0xff397ccc)
        val mild=Color(0xff5ccbbb)
        val warm=Color(0xffffa658)
        if(it<14)lerp(cold,mild,((it+8)/22).toFloat().coerceIn(0f,1f))
        else lerp(mild,warm,((it-14)/20).toFloat().coerceIn(0f,1f))
    }
    WeatherMode.Rain->h?.rain?.takeIf{it>0}?.let{
        lerp(Color(0xff35a0ff),Color(0xff5ff6bd),(it/4).toFloat().coerceIn(0f,1f))
    }
    WeatherMode.Wind->null
}

@Composable
internal fun ForecastFlow(track:TrackGeometry,progress:Float,h:RouteHour?,mode:WeatherMode,
                          big:Boolean,sites:List<Float>,forecasts:Map<ForecastCell,RouteForecast>,
                          passage:WeatherPassage?=null,height:Int=if(big)365 else 215,choose:(Float)->Unit) {
    val marker=remember(track,progress){track.cursor(progress)}
    val path by produceState<Plot?>(null,track){
        if(track.meters>0)value=withContext(Dispatchers.Default){project(track.fixes)}
    }
    val trace=path
    val along=passage!=null
    val tint=when(mode){
        WeatherMode.Sky->Color(0xffffdbaa)
        WeatherMode.Rain->Color(0xff9edaff)
        WeatherMode.Wind->Color(0xffaaeee2)
    }
    val terrain=rememberRideBitmap(R.drawable.wx_relief)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=if(along)0.dp else 9.dp)
        .height(height.dp).panel(16,ink)){
        val density=LocalDensity.current
        val w=with(density){maxWidth.toPx()}
        val ht=with(density){maxHeight.toPx()}
        val mid=if(trace==null)Offset.Zero else Offset((trace.left+trace.right)/2,(trace.top+trace.bottom)/2)
        val factor=if(trace==null)1f else min(w*.71f/(trace.right-trace.left).coerceAtLeast(1f),
            ht*(if(along).69f else .81f)/(trace.bottom-trace.top).coerceAtLeast(1f))
        fun point(v:Offset)=Offset(w*.5f,ht*.49f)+(v-mid)*factor
        val focus=if(trace!=null && marker!=null)point(trace.locate(marker)) else Offset(w/2,ht/2)
        val pins=buildList {
            if(marker!=null)add(WeatherPin(progress,focus,h,true))
            if(trace!=null)for(site in sites){
                if(abs(site-progress)<.025f)continue
                val fix=track.cursor(site)?:continue
                val grid=forecasts[fix.forecastCell()]?.remaining(Instant.now())
                val value=if(passage!=null)passage.at(grid,site) else h?.let{grid?.hourAt(it.at.toInstant())}
                if(value!=null)add(WeatherPin(site,point(trace.locate(fix)),value,false))
            }
        }
        if(terrain!=null)Image(remember(terrain){terrain.asImageBitmap()},null,Modifier.matchParentSize(),contentScale=ContentScale.Crop)
        if(!along)Spacer(Modifier.matchParentSize().drawWithCache{
            val radius=size.minDimension*.7f
            val glows=pins.mapNotNull{pin->weatherWash(pin.hour,mode)?.let{color->
                pin.point to Brush.radialGradient(listOf(color.copy(.68f),color.copy(.26f),color.copy(0f)),pin.point,radius)
            }}
            onDrawBehind{glows.forEach{(pt,glow)->drawCircle(glow,radius,pt)}}
        })
        if(h!=null && mode!=WeatherMode.Sky)FlowField(h,mode,big)
        val outline=remember(trace,w,ht,along){
            Path().apply{
                var last=Offset.Unspecified
                trace?.nodes?.forEachIndexed{i,node->
                    val pt=point(node)
                    if(i==0 || i in trace.splits)moveTo(pt.x,pt.y)
                    else if(i==trace.nodes.lastIndex || i+1 in trace.splits || (last-pt).getDistanceSquared()>.6f)lineTo(pt.x,pt.y)
                    else return@forEachIndexed
                    last=pt
                }
            }
        }
        Canvas(Modifier.matchParentSize()){
            drawPath(outline,ink,style=Stroke((if(along)7 else 5).dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
            drawPath(outline,chartreuse,style=Stroke((if(along)3.5f else 2.5f).dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
            pins.forEach{pin->
                drawCircle(Snow,4.dp.toPx(),pin.point)
                drawCircle(ink,2.4.dp.toPx(),pin.point)
            }
            drawCircle(chartreuse.copy(.22f),14.dp.toPx(),focus)
            drawCircle(Snow,7.dp.toPx(),focus)
            drawCircle(ink,5.dp.toPx(),focus)
            drawCircle(chartreuse,3.dp.toPx(),focus)
        }
        if(along){
            // Score possible labels against the shape of this particular track.
            // A bounded set of actual points keeps the work independent of GPX size.
            val samples=remember(trace,w,ht){
                val nodes=trace?.nodes.orEmpty()
                if(nodes.isEmpty())emptyList() else List(minOf(nodes.size,128)){i->
                    point(nodes[i*nodes.size/minOf(nodes.size,128)])
                }
            }
            val occupied=mutableListOf<Offset>()
            val dw=with(density){(if(mode==WeatherMode.Wind)87 else 66).dp.toPx()}
            val dh=with(density){46.dp.toPx()}
            for(pin in pins){
                val spot=pin.point
                val side=if(spot.x<w/2)-1f else 1f
                val up=if(spot.y<ht/2)-1f else 1f
                val candidates=listOf(
                    Offset(side*.72f,up*.38f),Offset(side*.68f,-up*.64f),Offset(0f,up*.91f),
                    Offset(0f,-up*.91f),Offset(-side*.78f,0f),Offset(side*1.15f,up*1.32f),
                    Offset(side*.83f,up*1.57f),Offset(side*.83f,-up*1.57f),Offset(-side*.75f,up*1.1f),
                    Offset(-side*.75f,-up*1.1f),Offset(0f,up*1.7f),Offset(0f,-up*1.7f))
                val center=candidates.map{
                    Offset((spot.x+it.x*dw).coerceIn(dw*.57f,max(dw*.57f,w-dw*.57f)),
                        (spot.y+it.y*dh).coerceIn(dh*.58f,max(dh*.58f,ht-dh*1.14f)))
                }.filter{pt->
                    occupied.none{abs(it.x-pt.x)<dw*1.03f && abs(it.y-pt.y)<dh*1.08f} &&
                    pins.none{abs(it.point.x-pt.x)<dw*.58f && abs(it.point.y-pt.y)<dh*.65f}
                }.minByOrNull{pt->
                    val crossed=samples.count{abs(it.x-pt.x)<dw*.54f && abs(it.y-pt.y)<dh*.58f}
                    crossed*5f+(pt-spot).getDistanceSquared()/(dw*dw)
                }?:continue
                occupied.add(center)
                val place=pinName(track,pin.progress)
                val label=pin.hour.mapReading(mode,true)
                Canvas(Modifier.matchParentSize()){
                    drawLine(Snow.copy(.76f),spot,center,1.dp.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(6f,5f)))
                }
                Column(Modifier.offset{IntOffset((center.x-dw/2).roundToInt(),(center.y-dh/2).roundToInt())}
                    .size(with(density){dw.toDp()},46.dp).panel(12,ink.copy(.92f))
                    .border(if(pin.selected)1.dp else .6.dp,if(pin.selected)chartreuse else Snow.copy(.27f),RoundedCornerShape(12.dp))
                    .touch("查看$place 的天气"){choose(pin.progress)},
                    verticalArrangement=Arrangement.Center,horizontalAlignment=H){
                    Label(place,12,Snow)
                    Row(verticalAlignment=V){
                        val dir=pin.hour?.downwindDegrees
                        if(mode==WeatherMode.Wind && dir!=null)SmallWeatherIcon(mode,13,tint,dir.toFloat())
                        Label(label,12,tint,true)
                    }
                }
            }
        }else {
            // A tap requests the weather at a marked location, never at a
            // guessed map coordinate. Private positions have no sample list.
            pins.filterNot{it.selected}.forEach{pin->
                val r=with(density){20.dp.toPx()}
                Box(Modifier.offset{IntOffset((pin.point.x-r).roundToInt(),(pin.point.y-r).roundToInt())}
                    .size(40.dp).desc("查看"+pinName(track,pin.progress)+"天气").touch{choose(pin.progress)})
            }
            val here=if(track.meters>0)pinName(track,progress)+"  " else ""
            Label(here+(h?.label?:"—"),12,Snow,true,Modifier.align(Alignment.TopStart).padding(9.dp)
                .panel(14,ink.copy(.82f)).padding(10.dp,5.dp))
            if(mode==WeatherMode.Wind && h?.downwindDegrees!=null)
                Column(Modifier.align(Alignment.TopEnd).padding(9.dp).panel(22,ink.copy(.8f)).padding(10.dp,4.dp),horizontalAlignment=H){
                    Label("北",10,Ice)
                    SmallWeatherIcon(mode,22,Breeze,h.downwindDegrees!!.toFloat())
                }
        }
        val caption=when(mode){
            WeatherMode.Wind->if(along)"阵风 · 箭头为去向" else h?.let{it.direction+" "+it.mapReading(mode,false)}?:"风速"
            WeatherMode.Rain->if(along)"降水概率" else h?.rain?.let{"小时降水 "+rainText(it)+" mm"}?:"暂无降水量"
            WeatherMode.Sky->if(along)"气温" else "气温 "+h.mapReading(mode,false)
        }
        Label(caption,11,Snow,true,Modifier.align(Alignment.BottomStart).padding(8.dp)
            .panel(12,ink.copy(.81f)).padding(8.dp,4.dp))
        if(track.meters>0)Label("路线示意",11,Snow,mod=Modifier.align(Alignment.BottomEnd).padding(8.dp)
            .panel(12,ink.copy(.81f)).padding(8.dp,4.dp))
    }
}
internal fun pinName(track:TrackGeometry,f:Float)=when{
    f<=0f->"起点"
    f>=1f->"终点"
    else->decimal(track.meters*f/1000,1)+" km"
}
