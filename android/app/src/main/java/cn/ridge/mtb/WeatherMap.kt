package cn.ridge.mtb

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlin.math.*

import androidx.activity.compose.BackHandler
import android.graphics.PathMeasure
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

private val temperatureRamp=listOf(Color(0xFF335FAC),Color(0xFF2C9CAA),Color(0xFF99C787),Color(0xFFEAB356),Color(0xFFE36853))
private val rainRamp=listOf(Color(0xFF496CA7),Color(0xFF2776F4),Color(0xFF7956DF),Color(0xFFBE54AF),Color(0xFFF2799E))
private val windRamp=listOf(Color(0xFF2159A2),Color(0xFF318CCC),Color(0xFF2FC0C4),Color(0xFF67CFBD),Color(0xFFCFDE86))

private fun WeatherMode.legend()=when(this){
    WeatherMode.Sky -> "气温分布"
    WeatherMode.Rain -> "降水分布"
    WeatherMode.Wind -> "风场"
}
private fun WeatherMode.ramp()=when(this){
    WeatherMode.Sky -> temperatureRamp
    WeatherMode.Rain -> rainRamp
    WeatherMode.Wind -> windRamp
}

@Composable
internal fun WeatherMapPanel(f:Forecast,mode:WeatherMode,hour:Int,expanded:Boolean,
                             setHour:(Int)->Unit,expand:()->Unit,mod:Modifier=Modifier,along:(()->Unit)?=null) {
    val h=f.next[hour]
    var playing by remember{mutableStateOf(false)}
    var scrubbing by remember{mutableStateOf(false)}
    val currentHour=rememberUpdatedState(hour)
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val visible=LocalWeatherMotion.current
    LaunchedEffect(playing,lifecycle,visible){
        if(!visible)playing=false
        if(playing) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            while(isActive){
                delay(1050)
                setHour((currentHour.value+1)%f.next.size)
            }
        }
    }
    ForecastShell(mod){
        Row(Modifier.fillMaxWidth().padding(start=15.dp,end=10.dp,top=5.dp,bottom=5.dp),verticalAlignment=V){
            SmallWeatherIcon(mode,18,ModeColor.getValue(mode));Gap(7)
            Label(mode.legend(),15,Snow,true,Modifier.weight(1f))
            if(along==null)Label("示例  ·  ${dayName(h.at,f.start)} ${h.hourText}",12,Ice)
            else Row(Modifier.heightIn(min=40.dp).touch("按里程查看沿途预报"){playing=false;along()},verticalAlignment=V){
                Row(Modifier.panel(16,GlassInk.copy(.72f)).padding(10.dp,6.dp),verticalAlignment=V){
                    Glyph(Ic.Map,15,Breeze);Gap(5);Label("沿途预报",13,Breeze,true);Gap(4);Glyph(Ic.Arrow,12,Breeze)
                }
            }
            RoundIcon(if(expanded)Ic.Close else Ic.Expand,if(expanded)"收起地图" else "全屏地图",tint=Snow,size=39,iconSize=19){
                playing=false;expand()
            }
        }
        val shape=RoundedCornerShape(14.dp)
        val map=Modifier.fillMaxWidth().padding(horizontal=10.dp).clip(shape)
        Box((if(expanded)map.weight(1f) else map.height(231.dp))
            .then(if(expanded) Modifier else Modifier.touch("放大天气地图"){playing=false;expand()})){
            Crossfade(mode,Modifier.matchParentSize().clip(shape),tween(190),label="Weather layer"){tab->
                WeatherLayer(f.trail,h,tab,f.location,f.start.hour+hour,scrubbing)
            }
            Row(Modifier.align(Alignment.BottomStart).padding(9.dp).panel(15,Night.copy(.64f)).padding(10.dp,6.dp),verticalAlignment=V){
                Label(if(mode==WeatherMode.Sky)"冷" else if(mode==WeatherMode.Rain)"弱" else "缓",10,Snow,true)
                Gap(6)
                Box(Modifier.size(81.dp,6.dp).clip(CircleShape).background(Brush.horizontalGradient(mode.ramp())))
                Gap(6)
                Label(if(mode==WeatherMode.Sky)"暖" else "强",10,Snow,true)
            }
            if(expanded){
                Label(f.trail.name+" · ${SampleWeather.locations(f.trail)[f.location]}",13,Snow,true,
                    Modifier.align(Alignment.TopStart).padding(12.dp).panel(15,Night.copy(.56f)).padding(9.dp,6.dp))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=9.dp,vertical=4.dp),verticalAlignment=V){
            RoundIcon(if(playing)Ic.Pause else Ic.Play,if(playing)"暂停逐小时播放" else "按小时播放",tint=Snow,filled=true,iconSize=17,size=40){
                playing=!playing
            }
            Label("现在",11,Ice)
            Slider(value=hour.toFloat(),onValueChange={playing=false;scrubbing=true;setHour(it.roundToInt().coerceIn(f.next.indices))},
                onValueChangeFinished={scrubbing=false},
                modifier=Modifier.weight(1f).desc("选择天气地图时间"),valueRange=0f..23f,steps=22,
                colors=SliderDefaults.colors(thumbColor=Snow,activeTrackColor=Drip,
                    inactiveTrackColor=Ice.copy(.22f),activeTickColor=Snow.copy(.16f),inactiveTickColor=Ice.copy(.12f)))
            Label("+23h",11,Ice)
            Gap(6)
        }
    }
}

@Composable
internal fun FullWeatherMap(f:Forecast,mode:WeatherMode,hour:Int,setHour:(Int)->Unit,modeChange:(WeatherMode)->Unit,close:()->Unit){
    BackHandler(onBack=close)
    val h=f.next[hour]
    BoxWithConstraints(Modifier.fillMaxSize().background(Ocean).statusBarsPadding().navigationBarsPadding()){
        // Reserve the actual readout height before sizing the map, even at large font sizes.
        val minHeight=440.dp+with(LocalDensity.current){100.sp.toDp()}
        val sizing=if(maxHeight<minHeight) Modifier.verticalScroll(rememberScrollState()).height(minHeight)
            else Modifier.fillMaxHeight()
        Column(sizing.fillMaxWidth().padding(horizontal=12.dp,vertical=5.dp)){
        WeatherSwitch(mode,modeChange)
        WeatherMapPanel(f,mode,hour,true,setHour,close,Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=15.dp),verticalAlignment=V){
            WeatherGlyph(h.state,h.night,26);Gap(10)
            TextBlock(when(mode){
                WeatherMode.Sky->"${h.condition}  ${h.temp}°   ·   体感 ${h.apparent}°"
                WeatherMode.Rain->"降水量 ${rainText(h.mm)} 毫米   ·   概率 ${h.probability}%"
                WeatherMode.Wind->"${h.direction} ${h.speed} km/h    阵风 ${h.gust} km/h"
            },Snow,15)
        }
        Label("模拟天气图层，仅供体验",12,Ice,mod=Modifier.align(H))
        }
    }
}

private fun DrawScope.band(spot:Offset,r:Float,colors:List<Color>,power:Float) {
    drawCircle(Brush.radialGradient(colors.mapIndexed{i,c->c.copy(alpha=(1-i.toFloat()/colors.size)*power)}+
        colors.last().copy(alpha=0f),spot,r),r,spot)
}

private fun DrawScope.rain(h:HourlyWeather,phase:Float,strength:Float) {
    val p=Offset(size.width*(.88f-.48f*strength+.20f*sin(phase)),size.height*(.40f+.20f*cos(phase)))
    drawRect(Color(0xFF273345).copy(.33f))
    val radius=size.maxDimension*(.28f+.38f*strength)
    val shades=when {
        strength>.80f->rainRamp.reversed()
        strength>.42f->rainRamp.take(4).reversed()
        else->rainRamp.take(2).reversed()
    }
    val presence=.38f+strength*.55f
    // Overlapping cells move with forecast time, over the same elevation texture as the route.
    for(i in 0..7){
        val y=(i-3.5f)*.18f*radius
        val x=sin(phase*.6f+i*1.1f)*radius*.26f-y*.48f
        band(p+Offset(x,y),radius*(.69f+.22f*cos(i*1.8f)),shades,presence)
    }
    if(h.mm>0.0)band(center,size.maxDimension*.43f,shades,.53f)
}

private data class WindSeed(val x:Float,val y:Float,val factor:Float)
@Composable
private fun WeatherLayer(t:Trail,h:HourlyWeather,mode:WeatherMode,location:Int,localHour:Int,scrubbing:Boolean) {
    val route=remember(t.id){path(t.path)}
    val shape=remember(t.id){route.asComposePath()}
    val sampled=remember(route){PathMeasure(route,false)}
    val roads=remember { listOf(
        path(Terrain.road) to stroke(Snow.copy(.38f),2.1f),
        path(Terrain.streets) to stroke(Snow.copy(.30f),1.65f),
        path(Terrain.water) to stroke(Drip.copy(.47f),2.5f),
        path(Terrain.trails) to stroke(Ice.copy(.41f),1.1f)
    ) }
    val phase by animateFloatAsState(localHour*(PI/12).toFloat(),if(scrubbing)snap() else tween(150),label="Weather time")
    val strength by animateFloatAsState((h.probability*.005f+h.mm.toFloat()*.21f).coerceAtMost(1f),
        if(scrubbing)snap() else tween(150),label="Rain band")
    val vector=remember{Animatable(h.from.toFloat())}
    LaunchedEffect(h.from,scrubbing){
        val target=vector.value+bearingDelta(vector.value,h.from.toFloat())
        if(scrubbing)vector.snapTo(target) else vector.animateTo(target,tween(150))
    }
    val wind=mode==WeatherMode.Wind
    val motion=wind && LocalWeatherMotion.current && !LocalNav.current.store.flag("contrast")
    val seeds=remember{
        val rng=kotlin.random.Random(36)
        List(212){WindSeed(rng.nextFloat(),rng.nextFloat(),.55f+rng.nextFloat()*.59f)}
    }
    val time=if(motion)rememberInfiniteTransition(label="Wind field").animateFloat(0f,1f,
        infiniteRepeatable(tween(7000,easing=LinearEasing)),label="Flow") else null
    val mark=when(location){1->.18f;2->.41f;else->.015f}
    Box(Modifier.fillMaxSize().background(GlassInk).clipToBounds()){
        Thumb(R.drawable.night,Modifier.fillMaxSize())
        Canvas(Modifier.matchParentSize().desc("${mode.legend()}示意图")){
            val k=min(size.width/385f,size.height/328f)
            val origin=Offset(size.width*.50f,size.height*.5f)-Offset(201f,232f)*k
            val c=drawContext.canvas.nativeCanvas
            c.save()
            c.translate(origin.x,origin.y);c.scale(k,k)
            roads.forEach{(line,paint)->c.drawPath(line,paint)}
            c.restore()
            when(mode){
                WeatherMode.Sky->{
                    drawRect(Brush.linearGradient(listOf(temperatureRamp[0].copy(.53f),temperatureRamp[1].copy(.4f),
                        temperatureRamp[2].copy(.56f),temperatureRamp[3].copy(.59f))))
                    band(Offset(size.width*.23f,size.height*(.49f+.27f*cos(phase))),size.width*.57f,temperatureRamp.take(2),.69f)
                    band(Offset(size.width*(.74f+.24f*sin(phase)),size.height*.77f),size.width*.6f,temperatureRamp.takeLast(3).reversed(),.56f)
                }
                WeatherMode.Rain -> rain(h,phase,strength)
                WeatherMode.Wind -> {
                    drawRect(Brush.linearGradient(listOf(windRamp[0].copy(.80f),windRamp[1].copy(.73f),windRamp[2].copy(.63f))))
                    band(center,size.width*.63f,windRamp.takeLast(2).reversed(),.18f+h.speed*.009f)
                }
            }
            translate(origin.x,origin.y){
                scale(k,k,Offset.Zero) {
                    drawPath(shape,Ink.copy(.68f),style=Stroke(5.5f,join=StrokeJoin.Round))
                    drawPath(shape,Lime,style=Stroke(3.05f,join=StrokeJoin.Round))
                }
            }
            val nameA=t.hints[1];val nameB=t.hints[3]
            c.mapText(nameA,size.width*.27f,size.height*.27f,12.dp.toPx(),Snow,Ocean.copy(.66f),2.dp.toPx())
            c.mapText(nameB,size.width*.74f,size.height*.77f,12.dp.toPx(),Snow,Ocean.copy(.66f),2.dp.toPx())
        }
        if(wind)Canvas(Modifier.matchParentSize()){
            val t0=time?.value?:0f
            val theta=(vector.value+90)*PI.toFloat()/180f
            val dx=cos(theta);val dy=sin(theta)
            val w=size.width;val ht=size.height
            seeds.forEach{p->
                val age=(t0*if(p.factor<.8f)3f else 4f)+p.y
                val fraction=age.mod(1f)
                val offset=(fraction-.5f)*(h.speed+20)*5.dp.toPx()
                val x=p.x*w+dx*offset
                val y=p.y*ht+dy*offset
                val shift=sin((p.x+p.y)*14f)*.33f+sin(fraction*3.14f)*.13f
                val alpha=sin(PI.toFloat()*fraction)*.77f
                val len=p.factor*(9f+h.speed*.27f).dp.toPx()
                val start=Offset(x,y)
                val end=start+Offset(cos(theta+shift),sin(theta+shift))*len
                drawLine(Snow.copy(alpha*.42f),start,end,1.dp.toPx(),StrokeCap.Round)
                drawLine(Snow.copy(alpha),start+(end-start)*.68f,end,1.2.dp.toPx(),StrokeCap.Round)
            }
        }
        Canvas(Modifier.matchParentSize()){
            val k=min(size.width/385f,size.height/328f)
            val point=center+(sampled.position(mark)-Offset(201f,232f))*k
            val text=when(mode){
                WeatherMode.Sky -> "${h.temp}°"
                WeatherMode.Rain -> "${h.probability}%"
                WeatherMode.Wind -> "${h.speed}"
            }
            val radius=if(mode==WeatherMode.Rain)21.dp.toPx() else 18.dp.toPx()
            drawCircle(Ocean.copy(.26f),radius*1.28f,point)
            drawCircle(Snow,radius,point)
            drawCircle(Ocean,radius-1.6.dp.toPx(),point)
            drawContext.canvas.nativeCanvas.mapText(text,point.x,point.y+4.dp.toPx(),12.dp.toPx(),Snow,Ocean)
        }
    }
}
