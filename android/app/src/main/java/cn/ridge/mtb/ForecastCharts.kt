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

import java.time.LocalDateTime

private val thermometer=listOf(Color(0xFF65C6FC),Color(0xFF68E3BD),Color(0xFFDAED7A),Color(0xFFFFD45E),Color(0xFFFF9A50))
private fun DrawScope.curve(values:List<Float>,max:Float,min:Float,color:Color,width:Float){
    val span=(max-min).coerceAtLeast(.01f)
    val delta=size.width/(values.size-1)
    val y=values.map{size.height*(1f-(it-min)/span)}
    val line=Path().apply{
        moveTo(0f,y[0])
        for(i in 1..values.lastIndex){
            val middle=delta*(i-.5f)
            cubicTo(middle,y[i-1],middle,y[i],delta*i,y[i])
        }
    }
    drawPath(line,color,style=Stroke(width,cap=StrokeCap.Round,join=StrokeJoin.Round))
}

@Composable
internal fun DailyPanel(f:Forecast,mode:WeatherMode,open:(Int)->Unit){
    ForecastShell{
        Row(Modifier.fillMaxWidth().padding(horizontal=15.dp,vertical=13.dp),verticalAlignment=V){
            SmallWeatherIcon(mode,17,Ice);Gap(7)
            Label("10 天预报",14,Ice,true,Modifier.weight(1f))
            Label(when(mode){
                WeatherMode.Sky->"最低 / 最高"
                WeatherMode.Rain->"降水量 / 概率"
                WeatherMode.Wind->"风速范围 · km/h"
            },12,Ice)
        }
        f.days.forEachIndexed{index,day->
            ThinRule()
            Row(Modifier.fillMaxWidth().touch("查看${day.date.monthValue}月${day.date.dayOfMonth}日逐小时预报"){open(index)}
                .padding(horizontal=15.dp).heightIn(min=52.dp),verticalAlignment=V){
                Label(dayName(day.date,f.start),16,Snow,true,Modifier.width(52.dp))
                Crossfade(mode,Modifier.weight(1f),animationSpec=tween(215),label="Forecast range"){tab->
                    when(tab) {
                        WeatherMode.Sky->DailySky(day,f,index)
                        WeatherMode.Rain->DailyRain(day)
                        WeatherMode.Wind->DailyWind(day)
                    }
                }
            }
        }
    }
}

@Composable
private fun DailySky(day:DailyWeather,f:Forecast,ix:Int){
    Row(Modifier.fillMaxWidth(),verticalAlignment=V){
        Column(Modifier.width(41.dp),horizontalAlignment=H){
            WeatherGlyph(day.symbol,false,22)
            if(day.chance>=35)Label("${day.chance}%",11,Drip,true)
        }
        Label("${day.low}°",16,Ice,true,Modifier.width(43.dp),align=TextAlign.End)
        Gap(11)
        Canvas(Modifier.weight(1f).height(15.dp)){
            val h=size.height/2
            val span=(f.high-f.low).coerceAtLeast(1)
            fun x(value:Int)=size.width*(value-f.low)/span
            val width=5.dp.toPx()
            drawLine(Night.copy(.42f),Offset(0f,h),Offset(size.width,h),width,StrokeCap.Round)
            drawLine(Brush.horizontalGradient(thermometer),Offset(x(day.low),h),Offset(x(day.high),h),width,StrokeCap.Round)
            if(ix==0){
                drawCircle(Ocean,4.2.dp.toPx(),Offset(x(f.now.temp),h))
                drawCircle(Snow,2.8.dp.toPx(),Offset(x(f.now.temp),h))
            }
        }
        Gap(10)
        Label("${day.high}°",16,Snow,true,Modifier.width(40.dp),align=TextAlign.End)
    }
}

@Composable
private fun DailyRain(day:DailyWeather){
    Row(Modifier.fillMaxWidth(),verticalAlignment=V){
        Canvas(Modifier.weight(1f).height(23.dp).padding(horizontal=4.dp)){
            val step=size.width/12
            day.hours.chunked(2).forEachIndexed{i,bucket->
                val water=bucket.maxOf{it.mm}.toFloat()/3.6f
                val x=(i+.5f)*step
                val thickness=min(5.dp.toPx(),step*.58f)
                drawLine(Snow.copy(.088f),Offset(x,0f),Offset(x,size.height),thickness,StrokeCap.Round)
                if(water>0)drawLine(Drip,Offset(x,size.height),Offset(x,size.height*(1-water.coerceIn(.07f,1f))),thickness,StrokeCap.Round)
            }
        }
        Label(rainText(day.amount)+" mm",14,if(day.amount>0)Snow else Fade,true,Modifier.width(78.dp),align=TextAlign.End)
        Row(Modifier.width(63.dp),verticalAlignment=V,horizontalArrangement=Arrangement.End){
            SmallWeatherIcon(WeatherMode.Rain,13,if(day.amount>0)Drip else Fade);Gap(2)
            Label("${day.chance}%",13,Ice,true)
        }
    }
}

@Composable
private fun DailyWind(day:DailyWeather){
    Row(Modifier.fillMaxWidth(),verticalAlignment=V){
        SmallWeatherIcon(WeatherMode.Wind,19,Breeze,day.hours[12].from+180f)
        Canvas(Modifier.weight(1f).height(27.dp).padding(horizontal=12.dp)){
            drawRoundRect(Snow.copy(.06f),Offset(size.width*.27f,0f),Size(size.width*.43f,size.height),CornerRadius(6.dp.toPx()))
            curve(day.hours.map{it.gust.toFloat()},40f,0f,Breeze.copy(.28f),1.1.dp.toPx())
            curve(day.hours.map{it.speed.toFloat()},40f,0f,Breeze,2.dp.toPx())
        }
        Label("${day.minWind} – ${day.maxWind}",15,Snow,true,Modifier.width(77.dp),align=TextAlign.End)
    }
}

@Composable
internal fun DayDetails(day:DailyWeather,initial:WeatherMode,start:LocalDateTime,close:()->Unit) {
    var mode by rememberSaveable{mutableStateOf(initial)}
    var i by rememberSaveable{mutableIntStateOf(if(day.date.toLocalDate()==start.toLocalDate())start.hour else 9)}
    val list=rememberLazyListState(maxOf(0,i-2))
    val h=day.hours[i]
    val color=ModeColor.getValue(mode)
    val scope=rememberCoroutineScope()
    val label="${day.date.monthValue}月${day.date.dayOfMonth}日 · ${dayName(day.date,start)}"
    Sheet(label,close){
        Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=10.dp)){
            ForecastShell{
                WeatherSwitch(mode){mode=it}
                ThinRule()
                Column(Modifier.fillMaxWidth().padding(15.dp,12.dp)){
                    Label("示例  ·  ${h.hourText}",13,Ice,true)
                    Gap(5)
                    Label(when(mode){
                        WeatherMode.Sky->"${h.temp}°  ${h.condition}    体感 ${h.apparent}°"
                        WeatherMode.Rain->"${rainText(h.mm)} 毫米    降水概率 ${h.probability}%"
                        WeatherMode.Wind->"${h.direction} ${h.speed} km/h    阵风 ${h.gust} km/h"
                    },18,Snow,true,lines=2)
                    Gap(14)
                    Canvas(Modifier.fillMaxWidth().height(123.dp).desc("轻点或横移选择小时")
                        .pointerInput(Unit){
                            fun pick(x:Float){
                                val position=((x/size.width)*23).roundToInt().coerceIn(0,23)
                                if(i!=position){
                                    i=position
                                    scope.launch{list.scrollToItem(maxOf(0,i-2))}
                                }
                            }
                            detectHorizontalDragGestures(onDragStart={pick(it.x)}){event,_->event.consume();pick(event.position.x)}
                        }.pointerInput(Unit){detectTapGestures{v->
                            i=((v.x/size.width)*23).roundToInt().coerceIn(0,23)
                            scope.launch{list.animateScrollToItem(maxOf(0,i-2))}
                        }}){
                        val dx=size.width/23
                        repeat(5){row->
                            val y=size.height*row/4
                            drawLine(Snow.copy(.14f),Offset(0f,y),Offset(size.width,y),.65.dp.toPx())
                        }
                        for(k in 0..23 step 3){
                            drawLine(Snow.copy(.13f),Offset(k*dx,0f),Offset(k*dx,size.height),.6.dp.toPx())
                        }
                        val values=day.hours.map{when(mode){
                            WeatherMode.Sky->it.temp.toFloat()
                            WeatherMode.Rain->it.mm.toFloat()
                            WeatherMode.Wind->it.speed.toFloat()
                        }}
                        val min=if(mode==WeatherMode.Sky)day.low-1f else 0f
                        val max=when(mode){
                            WeatherMode.Sky->day.high+1f
                            WeatherMode.Rain->values.max()+.5f
                            WeatherMode.Wind->day.gust+2f
                        }
                        fun at(k:Int)=Offset(k*dx,size.height*(1-(values[k]-min)/(max-min)))
                        if(mode==WeatherMode.Rain) {
                            repeat(24){k->
                                drawLine(Drip.copy(if(i==k)1f else .66f),at(k),Offset(k*dx,size.height),dx*.56f,StrokeCap.Round)
                            }
                        }else {
                            if(mode==WeatherMode.Wind)curve(day.hours.map{it.gust.toFloat()},max,min,Breeze.copy(.45f),2.dp.toPx())
                            curve(values,max,min,color,2.6.dp.toPx())
                        }
                        drawLine(Snow.copy(.73f),Offset(i*dx,0f),Offset(i*dx,size.height),1.dp.toPx())
                        drawCircle(Ocean,6.dp.toPx(),at(i));drawCircle(color,4.dp.toPx(),at(i))
                    }
                    Gap(6)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        listOf("0时","6时","12时","18时","23时").forEach{Label(it,11,Ice)}
                    }
                }
                ThinRule()
                HourStrip(day.hours,mode,i,list,false){i=it}
            }
            Gap(15)
            Label("全天概览",16,bold=true)
            Gap(7)
            TextBlock("最低 ${day.low}°，最高 ${day.high}°。预计降水 ${rainText(day.amount)} 毫米，阵风最高 ${day.gust} km/h。",Body,14)
            Gap(9);TextBlock("此为模拟预报，请勿作为实际出行依据。",Muted,13)
        }
    }
}

@Composable
internal fun WindPanel(h:HourlyWeather) {
    val heading=h.from.toFloat()
    val shown=remember{Animatable(heading)}
    LaunchedEffect(heading){
        val shortest=bearingDelta(shown.value,heading)
        shown.animateTo(shown.value+shortest,tween(150))
    }
    ForecastShell{
        Row(Modifier.fillMaxWidth().padding(15.dp,14.dp),verticalAlignment=V){
            SmallWeatherIcon(WeatherMode.Wind,19,Breeze)
            Gap(7);Label("风",16,Snow,true,Modifier.weight(1f));Label(h.hourText,13,Ice)
        }
        Row(Modifier.fillMaxWidth().padding(start=15.dp,end=15.dp,bottom=16.dp),verticalAlignment=V){
            Column(Modifier.weight(1.12f)){
                listOf("风速" to "${h.speed} km/h","阵风" to "${h.gust} km/h","风向" to "${h.direction} ${h.from}°").forEachIndexed{i,(a,b)->
                    if(i!=0)HorizontalDivider(thickness=.7.dp,color=Snow.copy(.12f))
                    Row(Modifier.fillMaxWidth().padding(vertical=11.dp),verticalAlignment=V){
                        Label(a,14,Snow,true);Gap(5)
                        Label(b,13,Ice,true,Modifier.weight(1f),align=TextAlign.End,lines=2)
                    }
                }
            }
            Gap(12)
            Box(Modifier.weight(1f).sizeIn(maxWidth=164.dp,maxHeight=164.dp).aspectRatio(1f),contentAlignment=Alignment.Center){
                Canvas(Modifier.matchParentSize().desc("风向罗盘，${h.direction}，从${h.from}度吹来")){
                    val radius=size.minDimension*.477f
                    repeat(72){i->
                        val len=(if(i%9==0)6 else 3).dp.toPx()
                        rotate(i*5f) {
                            drawLine(Snow.copy(if(i%9==0).64f else .21f),center-Offset(0f,radius),
                                center-Offset(0f,radius-len),1.dp.toPx(),StrokeCap.Round)
                        }
                    }
                    for((ix,txt) in listOf("北","东","南","西").withIndex()){
                        val angle=(ix-1)*PI/2
                        drawContext.canvas.nativeCanvas.mapText(txt,center.x+cos(angle).toFloat()*radius*.73f,
                            center.y+sin(angle).toFloat()*radius*.73f+3.8.dp.toPx(),11.5.dp.toPx(),Snow,GlassInk,1.2f)
                    }
                    rotate(shown.value){
                        val start=center-Offset(0f,radius*.98f)
                        val end=center+Offset(0f,radius*.99f)
                        drawLine(Breeze,center-Offset(0f,radius*.42f),start,2.dp.toPx(),StrokeCap.Round)
                        drawCircle(Breeze,3.8.dp.toPx(),start)
                        drawLine(Breeze,center+Offset(0f,radius*.42f),end,2.dp.toPx(),StrokeCap.Round)
                        for(side in listOf(-1,1))drawLine(Breeze,end,end+Offset(side*4.3.dp.toPx(),-8.dp.toPx()),2.dp.toPx(),StrokeCap.Round)
                    }
                }
                Column(horizontalAlignment=H){
                    Num(h.windLevel.toString(),21,c=Snow)
                    Label("级",11,Ice,true)
                }
            }
        }
    }
}

@Composable
internal fun OtherReadings(f:Forecast,h:HourlyWeather){
    @Composable fun RowScope.fact(title:String,value:String,secondary:String){
        ForecastShell(Modifier.weight(1f)){
            Column(Modifier.fillMaxWidth().padding(14.dp)){
                Label(title,13,Ice,true)
                Gap(7);Label(value,23,Snow,true,lines=2)
                Gap(8);Label(secondary,12,Ice,lines=2)
            }
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
        Row(horizontalArrangement=Arrangement.spacedBy(11.dp)){
            fact("日落",clockLabel(h.sunset),"日出  ${clockLabel(h.sunrise)}")
            fact("降水量","${rainText(f.recentRain)} 毫米","过去 24 小时")
        }
        Row(horizontalArrangement=Arrangement.spacedBy(11.dp)){
            fact("能见度","${h.visibility} 公里","${h.hourText}   ${h.condition}")
            fact("相对湿度","${h.humidity}%","体感温度  ${h.apparent}°")
        }
    }
}
