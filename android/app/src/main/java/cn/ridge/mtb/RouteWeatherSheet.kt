package cn.ridge.mtb

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import android.content.Intent
import android.net.Uri
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt


// Use the actual hourly code. A generic cloud would hide a night sky,
// snowfall or a thunderstorm when the route card is collapsed.
@Composable
internal fun RouteHourIcon(hour:RouteHour,n:Int){
    val sky=hour.sky
    if(sky!=null){
        Box(Modifier.clearAndSetSemantics { contentDescription=hour.condition }){
            WeatherGlyph(sky,hour.night==true,n)
        }
        return
    }
    val bolt=remember{Path().apply{
        moveTo(18f,2f);lineTo(5f,18f);lineTo(14f,18f);lineTo(11f,30f)
        lineTo(27f,12f);lineTo(18f,12f);lineTo(21f,2f);close()
    }}
    Canvas(Modifier.size(n.dp).desc(hour.condition)){
        scale(size.width/32f,size.height/32f,Offset.Zero){
            fun line(x:Float,y:Float,x2:Float,y2:Float)=
                drawLine(Snow,Offset(x,y),Offset(x2,y2),2.3f,StrokeCap.Round)
            when(hour.code){
                95,96,99->drawPath(bolt,Color(0xffffd351))
                45,48->for(j in 0..3){
                    val x=if(j%2==0)3f else 7f
                    val y=7f+6f*j
                    line(x,y,x+22f,y)
                }
                71,73,75,77,85,86->repeat(6){i->
                    rotate(60f*i,Offset(16f,16f)){
                        line(16f,16f,16f,3f)
                        line(12f,5f,16f,9f)
                        line(20f,5f,16f,9f)
                    }
                }
                else->line(8f,16f,24f,16f)
            }
        }
    }
}


// A discreet, accessible link beside the readings retains the attribution
// required for this non-commercial preview without a separate source banner.
@Composable
internal fun ForecastInfo(){
    val ctx=LocalContext.current
    var show by remember{mutableStateOf(false)}
    RoundIcon(Ic.Info,"天气说明",iconSize=19,tint=Snow){show=true}
    if(show)Sheet("天气说明",{show=false}){
        Column(Modifier.padding(horizontal=18.dp)){
            TextBlock("气温和风速取自时段起点。降水量、降水概率和最大阵风对应所选的一小时。路线图上方为北。流线仅表示选点的风向和相对风速，降水动画表示该时段的累计降水量。时间已换算为当地时间，图表和数值经过取整。等高线是背景示意，色彩根据预报点数值绘制，不代表雷达回波。沿途预报按路线参考用时和里程估算到达时间。",Body,14)
            Gap(12)
            fun visit(url:String){
                runCatching{ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}
                    .onFailure{ctx.hint("无法打开浏览器")}
            }
            Label("Open-Meteo ↗",15,Accent,true,Modifier.touch{visit("https://open-meteo.com/")}.padding(vertical=13.dp))
            Label("CC BY 4.0 ↗",15,Accent,true,Modifier.touch{visit("https://creativecommons.org/licenses/by/4.0/")}.padding(vertical=13.dp))
        }
    }
}

@Composable
internal fun weatherAvailable():Boolean{
    if(!BuildConfig.PREVIEW_WEATHER || !currentFeatures().weather)return false
    val until=RouteWeatherApi.retryAfter
    if(until==0L)return true
    LaunchedEffect(until){
        delay((until-android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        RouteWeatherApi.resumeAfter(until)
    }
    return until<=android.os.SystemClock.elapsedRealtime()
}

@Composable
internal fun weatherAction(open:()->Unit):()->Unit {
    val ctx=LocalContext.current
    return if(weatherAvailable())open else { {ctx.hint(weatherMaintenance)} }
}

// Capture only the fix selected at the tap. Continuing to ride cannot change
// the disclosed coordinates underneath the confirmation or start a new query.
@Composable
internal fun RideWeatherButton(position:Fix?,modifier:Modifier=Modifier){
    val ctx=LocalContext.current
    var snapshot by remember{mutableStateOf<TrackGeometry?>(null)}
    Box(modifier.size(44.dp).panel(22,Color.Transparent)
        .desc("查看骑行位置天气").touch(action=weatherAction{
            val fix=position.freshMapFix(android.os.SystemClock.elapsedRealtime())
            if(fix==null)ctx.hint("定位后可以查看附近天气")
            else snapshot=TrackGeometry(listOf(fix))
        }),contentAlignment=Alignment.Center){
        SmallWeatherIcon(WeatherMode.Sky,21,if(position==null)Muted else Paper)
    }
    snapshot?.let{point->
        RouteWeatherSheet(point,0f,false,current=true){snapshot=null}
    }
}
