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

internal val Drip=Color(0xFF65D2FF)
internal val Breeze=Color(0xFF69F2DC)
internal val Ice=Color(0xFFC4D9EC)
internal val Moon=Color(0xFFFFF3CE)
internal val Snow=Color(0xFFF7FBFF)
internal val Fade=Color(0xFFACC0D6)
internal val GlassInk=Color(0xFF122739)
internal val Ocean=Color(0xFF0D1A29)
internal val ModeColor=mapOf(WeatherMode.Sky to Snow,WeatherMode.Rain to Drip,WeatherMode.Wind to Breeze)

private val crescent=path("M17 4C9 -1 2 5 2 12A10 10 0 0 0 22 15C14 16 10 9 17 4Z").asComposePath()
private val cloud=path("M7 22C-.5 22 -1 11 5.2 10C6 1 19 1 20 10C27 10 27 22 20 22Z").asComposePath()
private val drop=path("M12 1C10 5 4 11 4 15A8 8 0 0 0 20 15C20 11 14 4 12 1Z").asComposePath()
private val wxWind=path("M2 11H14a4 4 0 1 0-4-4 M2 7h4 M2 15h17a3.2 3.2 0 1 0-2.4-5.2 M5 19h6q3.7 0 2 3").asComposePath()
private val arrow=path("M12 1 21 21 12 16 3 21Z").asComposePath()
private val starIcon=path("M4 1 Q4 4 7 4Q4 4 4 7Q4 4 1 4Q4 4 4 1").asComposePath()

private fun DrawScope.sunAt(x:Float,y:Float,r:Float) {
    val gold=Color(0xFFFFD351)
    drawCircle(gold,r,Offset(x,y))
    for(i in 0..7)rotate(i*45f,Offset(x,y)){
        drawLine(gold,Offset(x,y-r*1.45f),Offset(x,y-r*1.86f),1.65f,StrokeCap.Round)
    }
}

@Composable
internal fun WeatherGlyph(state:Sky,night:Boolean=false,n:Int=28) {
    Canvas(Modifier.size(n.dp).desc(if(night&&state==Sky.Fair)"少云" else state.label)){
        scale(size.width/32f,size.height/32f,Offset.Zero){
            val clear=state==Sky.Clear
            val wet=state in listOf(Sky.Drizzle,Sky.Showers,Sky.Rain)
            if(clear || state==Sky.Fair || state==Sky.Showers) {
                if(night){
                    translate(if(clear)3f else 9f,if(clear)3f else -1f){
                        val sc=if(clear)1.04f else .86f
                        scale(sc,sc,Offset.Zero){drawPath(crescent,Moon)}
                        if(clear)translate(16f,1f){drawPath(starIcon,Moon)}
                    }
                } else {
                    if(clear)sunAt(16f,16f,7.5f) else sunAt(20f,10f,5.2f)
                }
            }
            if(!clear) {
                if(state==Sky.Overcast)translate(6f,1f){drawPath(cloud,Color(0xFF9AB3C7))}
                translate(if(state==Sky.Fair||state==Sky.Showers)1f else 3f,if(wet)-1f else 3.5f){
                    drawPath(cloud,Brush.verticalGradient(listOf(Color.White,Color(0xFFD3E5F3)),0f,24f))
                }
                if(wet){
                    for(i in 0..2){
                        val x=10f+6*i
                        val y=if(i==1)26.5f else 24f
                        drawLine(Drip,Offset(x,y),Offset(x-1.5f,y+3.3f),2.5f,StrokeCap.Round)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SmallWeatherIcon(mode:WeatherMode,n:Int=19,c:Color=Snow,angle:Float?=null) {
    Canvas(Modifier.size(n.dp)){
        scale(size.width/24f,size.height/24f,Offset.Zero){
            when(mode){
                WeatherMode.Sky->drawPath(cloud,c)
                WeatherMode.Rain->drawPath(drop,c)
                WeatherMode.Wind->if(angle==null)drawPath(wxWind,c,style=Stroke(2.05f,cap=StrokeCap.Round))
                    else rotate(angle,Offset(12f,12f)){drawPath(arrow,c)}
            }
        }
    }
}

@Composable
internal fun ForecastShell(mod:Modifier=Modifier,content:@Composable ColumnScope.()->Unit){
    val shape=RoundedCornerShape(23.dp)
    Column(mod.fillMaxWidth().clip(shape)
        .background(Brush.linearGradient(listOf(Color(0xAF2B435C),Color(0xBE1A2D43),Color(0xD81B2E43))))
        .border(.7.dp,Brush.linearGradient(listOf(Color.White.copy(.19f),Color.White.copy(.025f),Color.White.copy(.075f))),shape),
        content=content)
}

@Composable
private fun SkyImage(id:Int,mod:Modifier) {
    val img=rememberRideBitmap(id)?:return
    Image(remember(img){img.asImageBitmap()},null,mod,contentScale=ContentScale.FillBounds)
}

@Composable
internal fun WeatherSky(h:HourlyWeather,mod:Modifier,animated:Boolean=true) {
    val night=h.night
    val wet=h.mm>0
    val sunset=abs((h.sunset-h.hour*60))<60 || abs(h.sunrise-h.hour*60)<60
    WeatherLandscape(night,wet,sunset,h.state,mod,animated)
}

@Composable
internal fun WeatherLandscape(night:Boolean,wet:Boolean,sunset:Boolean,sky:Sky?,mod:Modifier,animated:Boolean,
                              showDisk:Boolean=true){
    val colors=when{
        wet && night->listOf(0xFF0D1B31,0xFF243C56,0xFF55677D)
        wet->listOf(0xFF2C445A,0xFF526984,0xFF8192A2)
        sunset->listOf(0xFF1E355B,0xFF646986,0xFFF09D6D)
        night->listOf(0xFF0A1531,0xFF213F68,0xFF567C93)
        else->listOf(0xFF195990,0xFF377EB5,0xFF80B8D8)
    }
    val top by animateColorAsState(Color(colors[0]),tween(155),label="Sky zenith")
    val mid by animateColorAsState(Color(colors[1]),tween(155),label="Sky middle")
    val glow by animateColorAsState(Color(colors[2]),tween(155),label="Sky horizon")
    val drift=if(animated){
        rememberInfiniteTransition(label="Drifting cloud").animateFloat(initialValue=0f,targetValue=1f,
            animationSpec=infiniteRepeatable(tween(34000,easing=LinearEasing),RepeatMode.Reverse),label="Drift")
    }else null
    val stars=remember{val r=kotlin.random.Random(123);List(73){Offset(r.nextFloat(),r.nextFloat()*.62f)}}
    Box(mod.clipToBounds().background(Brush.verticalGradient(listOf(top,mid,glow)))){
        Canvas(Modifier.matchParentSize()) {
            if(night && !wet)stars.forEachIndexed{i,p->
                drawCircle(Snow.copy(.17f+.08f*(i%6)),(.42f+(i%4)*.16f).dp.toPx(),Offset(p.x*size.width,p.y*size.height))
            }
            val disk=Offset(size.width*.806f,size.height*.352f)
            if(!wet && showDisk) {
                val r=(if(night)14 else 20).dp.toPx()
                val g=if(night)Ice else DarkColors.amber
                drawCircle(Brush.radialGradient(listOf(g.copy(.34f),g.copy(0f)),disk,r*4.6f),r*4.6f,disk)
                if(night) {
                    val p=Path().apply{addOval(Rect(disk,r))}
                    val hole=Path().apply{addOval(Rect(disk+Offset(r*.49f,-r*.34f),r*.88f))}
                    drawPath(Path.combine(PathOperation.Difference,p,hole),Moon.copy(.90f))
                }else drawCircle(Color(0xFFFFF4D9),r,disk)
            }
        }
        val alpha=when{wet->.7f;sky==Sky.Clear->.12f;sky==Sky.Fair->.27f;else->.46f}
        SkyImage(R.drawable.mist,Modifier.matchParentSize().graphicsLayer{
            translationX=size.width*((drift?.value?:.5f)-.5f)*.35f
            scaleX=1.39f;scaleY=1.10f;this.alpha=alpha
        })
        SkyImage(R.drawable.silhouette,Modifier.matchParentSize())
        if(wet && animated) {
            val offset=rememberInfiniteTransition(label="Rain").animateFloat(0f,1f,infiniteRepeatable(tween(1080,easing=LinearEasing)),label="Drops")
            val drops=remember{val r=kotlin.random.Random(61);List(72){Offset(r.nextFloat(),r.nextFloat())}}
            Canvas(Modifier.matchParentSize()) {
                val time=offset.value
                drops.forEachIndexed{i,p->
                    val pos=(p.y+time*(1+i%2))%1f
                    val a=Offset((p.x+.09f-.08f*pos)%1f*size.width,pos*size.height)
                    drawLine(Ice.copy(.20f),a,a+Offset(-1.5.dp.toPx(),(7+i%11).dp.toPx()),.78.dp.toPx(),StrokeCap.Round)
                }
            }
        }
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Night.copy(.1f),.5f to Ocean.copy(.10f),.83f to Ocean.copy(.25f),1f to Ocean)))
    }
}

@Composable
fun TrailForecastCard(data:Forecast,open:()->Unit){
    val h=data.now
    val shape=RoundedCornerShape(17.dp)
    Box(Modifier.fillMaxWidth().clip(shape).background(GlassInk)
        .border(.7.dp,Snow.copy(.15f),shape).touch("查看路线天气"){open()}){
        WeatherSky(h,Modifier.matchParentSize().clip(shape),animated=false)
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(listOf(Ocean.copy(.43f),Ocean.copy(.11f)))))
        Row(Modifier.fillMaxWidth().padding(14.dp,11.dp),verticalAlignment=V){
            WeatherGlyph(h.state,h.night,32);Gap(9)
            Column(Modifier.weight(1f)){
                Row(verticalAlignment=V){
                    Label("路线天气",15,Snow,true);Gap(7)
                    Label("示例",11,Ice,true,Modifier.panel(6,Ocean.copy(.48f)).padding(6.dp,2.dp))
                }
                Gap(3)
                Row(verticalAlignment=V){
                    SmallWeatherIcon(WeatherMode.Rain,13,Drip);Gap(3)
                    Label("${h.probability}%",12,Snow,true);Gap(12)
                    SmallWeatherIcon(WeatherMode.Wind,14,Breeze);Gap(5)
                    Label("${h.direction} ${h.speed} km/h",12,Snow,true)
                }
            }
            Gap(3)
            Text("${h.temp}°",color=Snow,fontFamily=InterfaceFont,fontWeight=FontWeight.Normal,fontSize=29.sp,letterSpacing=(-1).sp)
            Gap(5);Glyph(Ic.Arrow,16,Snow)
        }
    }
}
