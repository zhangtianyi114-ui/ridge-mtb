package cn.ridge.mtb

import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt

@Composable
internal fun TrackElevation(data:TrackGeometry,profile:ElevationProfile,
                            progress:State<Float>,overview:Boolean=false,weather:Boolean=false,seek:(Float)->Unit) {
    val palette=LocalRidgeColors.current
    val onSeek by rememberUpdatedState(seek)
    Column(Modifier.fillMaxWidth()) {
        if(!weather)Row(Modifier.fillMaxWidth(),verticalAlignment=V) {
            Glyph(Ic.Peak,15,Accent)
            Gap(5)
            val altitude by remember(data,profile,progress) {
                derivedStateOf { profile.altitudeAt(data,progress.value)?.roundToInt() }
            }
            Label("海拔 "+(altitude?.let{"$it m"}?:"—"),13,Paper,true)
            Spacer(Modifier.weight(1f))
            Label("${profile.min.roundToInt()} – ${profile.max.roundToInt()} m",12,Muted)
        }
        Box(Modifier.fillMaxWidth().height(if(overview)82.dp else 47.dp).desc("沿途海拔，拖动查看轨迹位置")
            .systemGestureExclusion()
            .pointerInput(data) {
                awaitEachGesture {
                    val down=awaitFirstDown(false)
                    val start=down.position
                    var dragging=false
                    while(true) {
                        val e=awaitPointerEvent()
                        val change=e.changes.singleOrNull()?:break
                        if(change.id!=down.id || change.isConsumed)break
                        val delta=change.position-start
                        if(!dragging && delta.getDistance()>viewConfiguration.touchSlop){
                            if(kotlin.math.abs(delta.y)>kotlin.math.abs(delta.x))break
                            dragging=true
                        }
                        if(dragging || !change.pressed) {
                            change.consume()
                            onSeek((change.position.x/size.width.coerceAtLeast(1)).coerceIn(0f,1f))
                        }
                        if(!change.pressed)break
                    }
                }
            }
            .drawWithCache {
                val pad=6.dp.toPx()
                val span=profile.max-profile.min
                fun y(value:Double)=if(span==0.0)size.height/2 else
                    pad+((profile.max-value)/span).toFloat()*(size.height-2*pad)
                val line=Path()
                val area=Path()
                for(range in profile.spans) {
                    var start=0f
                    var end=0f
                    for(i in range) {
                        val x=(data.distances[i]/data.meters).toFloat()*size.width
                        val h=y(data.fixes[i].altitude!!)
                        if(i==range.first){
                            start=x
                            line.moveTo(x,h)
                            area.moveTo(x,h)
                        } else {
                            line.lineTo(x,h)
                            area.lineTo(x,h)
                        }
                        end=x
                    }
                    area.lineTo(end,size.height)
                    area.lineTo(start,size.height)
                    area.close()
                }
                val fill=Brush.verticalGradient(listOf(palette.accent.copy(.26f),palette.accent.copy(.01f)))
                val pen=Stroke(1.7.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round)
                onDrawBehind {
                    val p=progress.value.coerceIn(0f,1f)
                    val x=p*size.width
                    drawPath(line,palette.rule,style=pen)
                    clipRect(right=if(overview)size.width else x){
                        drawPath(area,fill)
                        drawPath(line,palette.accent,style=pen)
                    }
                    drawLine(palette.title.copy(.75f),Offset(x,0f),Offset(x,size.height),1.dp.toPx())
                    profile.altitudeAt(data,p)?.let {
                        val dot=Offset(x,y(it))
                        drawCircle(palette.base,5.dp.toPx(),dot)
                        drawCircle(palette.accent,3.4.dp.toPx(),dot)
                    }
                }
            })
    }
}
