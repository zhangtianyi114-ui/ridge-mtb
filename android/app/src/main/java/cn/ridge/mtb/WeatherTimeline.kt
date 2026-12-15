package cn.ridge.mtb

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val Sunlight=Color(0xFFFFDA82)
private fun Double.axisText()=if(this==toInt().toDouble())toInt().toString() else decimal(this)

// Segmenting the path at nulls also avoids drawing a line through missing data.
// Midpoint controls stay inside each pair of samples, without overshoot.
private fun trace(points:List<Offset?>,bottom:Float?=null):Path {
    val result=Path()
    var start:Offset?=null
    var prev:Offset?=null
    fun finish(){
        if(bottom!=null && prev!=null){
            result.lineTo(prev!!.x,bottom)
            result.lineTo(start!!.x,bottom)
            result.close()
        }
        prev=null
    }
    for(point in points){
        val left=prev
        when{
            point==null->{finish();continue}
            left==null->{result.moveTo(point.x,point.y);start=point}
            else->{
                val middle=(left.x+point.x)/2
                result.cubicTo(middle,left.y,middle,point.y,point.x,point.y)
            }
        }
        prev=point
    }
    finish()
    return result
}

@Composable
internal fun WeatherTimeline(plot:WeatherPlot,selection:MutableIntState,stop:()->Unit={}){
    val mode=plot.mode
    val hours=plot.hours
    val tint=if(mode==WeatherMode.Sky)Sunlight else ModeColor.getValue(mode)
    val scale=when(mode){
        WeatherMode.Sky->"气温  °C"
        WeatherMode.Rain->"降水量  mm"
        WeatherMode.Wind->"风速  km/h"
    }
    Column(Modifier.fillMaxWidth().padding(horizontal=14.dp)){
        Row(verticalAlignment=V,modifier=Modifier.fillMaxWidth().heightIn(min=26.dp)){
            Label(scale,12,tint,true,Modifier.weight(1f))
            Label(when(mode){
                WeatherMode.Sky->"${hours.size} 小时"
                WeatherMode.Rain->"虚线  概率 0–100%"
                WeatherMode.Wind->"虚线  阵风"
            },12,Ice)
        }
        if(!plot.hasValues){
            Box(Modifier.fillMaxWidth().height(166.dp),contentAlignment=Alignment.Center){
                Label("这段时间暂无${mode.title}数据",14,Ice)
            }
            return@Column
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=V){
            Column(Modifier.width(32.dp).height(133.dp),verticalArrangement=Arrangement.SpaceBetween){
                Label(plot.high.axisText(),11,Ice)
                Label(plot.low.axisText(),11,Ice)
            }
            // Read the selected position only during drawing and accessibility
            // queries. Scrubbing does not allocate new paths or rebuild the layout.
            Spacer(Modifier.weight(1f).height(133.dp).semantics{
                val i=selection.intValue
                contentDescription="${mode.title}逐小时预报，左右滑动选择时段"
                stateDescription=hours[i].interval
                progressBarRangeInfo=ProgressBarRangeInfo(i.toFloat(),0f..hours.lastIndex.toFloat(),(hours.size-2).coerceAtLeast(0))
                setProgress {v->
                    stop();val ix=v.roundToInt().coerceIn(hours.indices)
                    (ix!=selection.intValue).also{if(it)selection.intValue=ix}
                }
            }.pointerInput(plot){
                fun pick(x:Float){
                    val margin=10.dp.toPx()
                    stop();selection.intValue=plot.indexAt((x-margin)/(size.width-2*margin).coerceAtLeast(1f))
                }
                detectHorizontalDragGestures(onDragStart={pick(it.x)}){change,_->
                    change.consume()
                    pick(change.position.x)
                }
            }.pointerInput(plot){
                detectTapGestures{pos->
                    val margin=10.dp.toPx()
                    stop();selection.intValue=plot.indexAt((pos.x-margin)/(size.width-2*margin).coerceAtLeast(1f))
                }
            }.drawWithCache{
                val margin=10.dp.toPx()
                val height=(size.height-2*margin).coerceAtLeast(1f)
                val bottom=height+margin
                val dx=(size.width-2*margin).coerceAtLeast(1f)/hours.lastIndex.coerceAtLeast(1)
                fun x(i:Int)=margin+dx*i
                fun points(values:List<Float?>)=values.mapIndexed{i,v->v?.let{Offset(x(i),bottom-it*height)}}
                val main=points(plot.line)
                val aux=points(plot.overlay)
                val hasAux=aux.any{it!=null}
                val line=trace(main)
                val fill=trace(main,bottom)
                val upper=trace(aux)
                val stroke=Stroke(2.4.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round)
                val dash=Stroke(1.45.dp.toPx(),cap=StrokeCap.Round,
                    pathEffect=PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(),3.5.dp.toPx())))
                val wash=Brush.verticalGradient(listOf(tint.copy(.35f),tint.copy(.015f)),margin,bottom)
                val shade=Brush.verticalGradient(listOf(Drip,Drip.copy(.46f)),margin,bottom)
                val rule=Snow.copy(.16f)
                val fine=.7.dp.toPx()
                val radius=CornerRadius(1.6.dp.toPx())
                onDrawBehind{
                    for(j in 0..4){
                        val y=margin+height*j/4
                        drawLine(rule,Offset(margin,y),Offset(x(hours.lastIndex),y),fine)
                    }
                    plot.ticks.forEach{j->drawLine(rule,Offset(x(j),margin),Offset(x(j),bottom),fine)}
                    if(mode==WeatherMode.Rain){
                        main.forEachIndexed{i,p->
                            if(p!=null && p.y<bottom){
                                drawRoundRect(shade,Offset(x(i)-dx*.35f,p.y),Size(dx*.7f,bottom-p.y),radius)
                            }
                        }
                    }else{
                        drawPath(fill,wash)
                        drawPath(line,tint,style=stroke)
                        for(p in main)if(p!=null)drawCircle(tint,1.35.dp.toPx(),p)
                    }
                    if(hasAux){
                        drawPath(upper,Snow.copy(.85f),style=dash)
                        aux.forEachIndexed{i,p->
                            if(p!=null && aux.getOrNull(i-1)==null && aux.getOrNull(i+1)==null)
                                drawCircle(Snow,1.7.dp.toPx(),p)
                        }
                    }
                    val i=selection.intValue
                    drawLine(Snow.copy(.78f),Offset(x(i),margin/2),Offset(x(i),bottom+margin/2),1.2.dp.toPx())
                    aux[i]?.let{drawCircle(Snow,3.dp.toPx(),it)}
                    main[i]?.let{
                        drawCircle(Ocean,5.3.dp.toPx(),it)
                        drawCircle(tint,3.8.dp.toPx(),it)
                    }
                }
            })
        }
        Row(Modifier.fillMaxWidth().padding(start=18.dp),horizontalArrangement=Arrangement.SpaceBetween){
            plot.ticks.forEach{i->
                val h=hours[i]
                Column(Modifier.weight(1f).heightIn(min=52.dp).touch("选择${h.interval}的预报"){selection.intValue=i},
                    horizontalAlignment=H,verticalArrangement=Arrangement.Center){
                    Label(if(i==0)"现在" else h.label,11,Ice)
                    Gap(4)
                    when(mode){
                        WeatherMode.Sky->RouteHourIcon(h,18)
                        WeatherMode.Rain->Label(h.chance?.let{"$it%"}?:"—",12,Drip,true)
                        WeatherMode.Wind->{
                            val arrow=h.downwindDegrees
                            if(arrow!=null)SmallWeatherIcon(mode,17,Breeze,arrow.toFloat()) else Label(h.direction,11,Breeze)
                        }
                    }
                }
            }
        }
    }
}
