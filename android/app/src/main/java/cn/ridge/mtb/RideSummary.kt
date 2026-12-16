package cn.ridge.mtb

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

// Decorative ridge line. It never encodes elevation or a user's GPS position.
@Composable
private fun RidgeSky(mod:Modifier){
    val light=Daylight
    val surface=Near
    Canvas(mod) {
        scale(size.width/204f,size.height/108f,Offset.Zero){
            fun face(color:Color,vararg points:Float){
                val p=Path().apply {
                    moveTo(points[0],points[1])
                    for(i in 2 until points.size step 2)lineTo(points[i],points[i+1])
                    close()
                }
                drawPath(p,color)
            }
            val sky=if(light)Color(0xffd9edff) else Color(0xff1a355a)
            drawRect(Brush.verticalGradient(listOf(sky,surface),0f,108f),
                size=androidx.compose.ui.geometry.Size(204f,108f))
            val sun=Offset(144f,34f)
            drawCircle(if(light)Color(0xffffb447) else Color(0xffecf5ff),14f,sun)
            if(!light) {
                drawCircle(Color(0xff1b3051),12.5f,Offset(138f,29f))
                listOf(60f to 22f,109f to 18f,174f to 34f,187f to 17f,82f to 39f).forEach{(x,y)->
                    drawCircle(Color.White.copy(.79f),1f,Offset(x,y))
                }
            }
            face(if(light)Color(0xffb5d9fa) else Color(0xff394d75),
                0f,82f,43f,51f,53f,59f,67f,43f,84f,57f,102f,37f,145f,61f,155f,51f,169f,55f,194f,34f,204f,42f,204f,108f,0f,108f)
            face(if(light)Color(0xff78b5f5) else Color(0xff568acc),
                10f,93f,51f,64f,62f,69f,86f,46f,95f,47f,111f,28f,123f,46f,128f,45f,146f,65f,174f,45f,184f,55f,204f,46f,204f,108f,0f,108f)
            face(if(light)Color(0xff3e8de6) else Color(0xff2f5793),
                111f,28f,123f,46f,128f,45f,153f,71f,137f,78f,116f,58f,121f,71f,98f,59f,108f,45f)
            face(if(light)Color(0xfff5fbff) else Color(0xffcbdef5),
                91f,50f,111f,28f,123f,46f,128f,45f,135f,54f,122f,49f,117f,51f,110f,40f,105f,49f,102f,46f)
            face(if(light)Color(0xff2369c6) else Color(0xff203e6e),
                0f,106f,40f,88f,67f,85f,98f,72f,106f,73f,113f,69f,135f,75f,153f,68f,180f,53f,204f,64f,204f,108f,0f,108f)
            val front=if(light)Color(0xff144f9f) else Color(0xff132c52)
            face(front,57f,108f,95f,89f,130f,84f,156f,77f,186f,76f,204f,68f,204f,108f)
            repeat(19){i->
                val x=132f+i*4f
                val y=88f-i*.85f
                val h=5f+((i*17)%9)
                face(front,x-3f,y,x,y-h,x+3f,y)
            }
            drawRect(Brush.horizontalGradient(listOf(surface,surface.copy(.7f),Color.Transparent),0f,100f),
                size=androidx.compose.ui.geometry.Size(204f,108f))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent,surface),73f,108f),
                size=androidx.compose.ui.geometry.Size(204f,108f))
        }
    }
}

@Composable
private fun ColumnScope.Total(symbol:Ic,label:String,value:String,tint:Color,unit:String=""){
    Row(verticalAlignment=V){
        Glyph(symbol,15,tint,stroke=2.25f)
        Gap(4)
        Label(label,12,Muted)
    }
    Gap(4)
    Num(value,21,unit=unit,unitSize=13)
}

@Composable
internal fun RideSummary(rides:List<Ride>,open:()->Unit){
    Column(Modifier.fillMaxWidth().panel(23).touch("查看骑行分析",open)){
        Box(Modifier.fillMaxWidth().heightIn(min=108.dp)) {
            if(!LocalRidgeColors.current.highContrast){
                RidgeSky(Modifier.align(Alignment.TopEnd).fillMaxWidth(.59f).height(108.dp))
            }
            Column(Modifier.padding(start=17.dp,top=17.dp,bottom=10.dp).fillMaxWidth(.59f)){
                Row(verticalAlignment=V){
                    Label("累计骑行里程",14,Accent,true)
                    Gap(3)
                    Glyph(Ic.Arrow,14,Accent,stroke=2.5f)
                }
                Gap(7)
                Num(decimal(rides.sumOf{it.km},2),44,unit="km",unitSize=17)
            }
        }
        Row(Modifier.fillMaxWidth().padding(start=17.dp,end=12.dp,top=4.dp,bottom=17.dp)){
            Column(Modifier.weight(.86f)){
                Total(Ic.Bike,"骑行次数",rides.size.toString(),Accent)
            }
            Column(Modifier.weight(.92f)){
                val climb=if(rides.any{it.hasElevation})rides.sumOf{it.ascent}.roundToInt().toString() else "—"
                Total(Ic.Peak,"总爬升",climb,if(Daylight)Color(0xff128447) else Color(0xff30d158),if(climb=="—")"" else "m")
            }
            Column(Modifier.weight(1.18f)){
                Total(Ic.Clock,"骑行时间",hms(rides.sumOf{it.seconds}),if(Daylight)Color(0xffc65c00) else Color(0xffff9f0a))
            }
        }
    }
}
