package cn.ridge.mtb

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlin.math.*

@Composable
internal fun GradePicker(grade:Int,change:(Int)->Unit) {
    val nav=LocalNav.current
    val view=LocalView.current
    val active=rememberUpdatedState(grade+1)
    val choose=rememberUpdatedState(change)
    val motion=remember(view){DockPhysics(active.value,view)}
    DisposableEffect(motion){onDispose{motion.dispose()}}
    LaunchedEffect(grade){motion.sync(grade+1)}
    val colors=LocalRidgeColors.current
    val high=nav.store.flag("contrast")
    val style=nav.store.dockStyle
    val glass=style!=DockStyle.SOLID && !high
    val density=LocalDensity.current
    val optic=remember(density,glass){
        if(android.os.Build.VERSION.SDK_INT>=33 && glass)runCatching{dockLensEffect(density.density)}.getOrNull() else null
    }
    val lens=rememberGraphicsLayer()
    val ink=rememberGraphicsLayer()
    val selectedInk=rememberGraphicsLayer()
    val monochrome=style==DockStyle.SILVER
    val material=remember(colors.light,high,monochrome){NavigationGlass(colors.light,high,monochrome)}
    val filter=remember(material){ColorFilter.tint(material.active)}
    SideEffect{selectedInk.colorFilter=filter}
    val labels=remember{listOf("全部")+levels}
    fun select(index:Int){if(index!=active.value)choose.value(index-1)}
    Box(Modifier.padding(horizontal=16.dp,vertical=6.dp).fillMaxWidth()
        .dockGestures(motion,nav,4,{active.value},::select)
        .graphicsLayer{translationX=motion.panel.value*3.dp.toPx()}
        .drawWithContent{
            val g=lensGeometry(size.width,size.height,4.dp.toPx(),4,motion.x.value,
                if(glass)motion.width.value*.7f else 0f,motion.x.speed/11f,if(glass)motion.height.value*.82f else 0f)
            val power=if(glass)motion.lift.value.coerceIn(0f,1f) else 0f
            val cy=if(glass)center.y+motion.y.value else center.y
            val rect=RoundRect(g.center-g.width/2,cy-g.height/2,g.center+g.width/2,cy+g.height/2,CornerRadius(g.height/2))
            val clip=Path().apply{addRoundRect(rect)}
            val top=Offset(rect.left,rect.top)
            val extent=Size(g.width,g.height)
            val radius=CornerRadius(g.height/2)
            val angle=-.9f+motion.x.value*.53f
            drawRoundRect(material.track,cornerRadius=CornerRadius(center.y))
            if(glass)drawGlassRim(RoundRect(0f,0f,size.width,size.height,CornerRadius(center.y)),angle,.55f,false)
            ink.record {this@drawWithContent.drawContent()}
            // A single source for text and symbols. Only what is under the
            // moving lens turns blue, even between two adjacent tabs.
            selectedInk.record{drawLayer(ink)}
            drawLayer(ink)
            if(power>.003f && !high)
                drawRoundRect(Color.Black.copy(.12f*power),top+Offset(0f,2.dp.toPx()),extent,radius)
            clipPath(clip){
                if(optic!=null && power>.005f){
                    val pixels=IntSize(g.width.roundToInt().coerceAtLeast(1),g.height.roundToInt().coerceAtLeast(1))
                    lens.renderEffect=optic.filter(pixels,power)
                    lens.record(density,layoutDirection,pixels){
                        drawRect(material.lens)
                        drawRect(material.track,alpha=.4f*power)
                        translate(-top.x,-top.y){drawLayer(selectedInk)}
                    }
                    translate(top.x,top.y){drawLayer(lens)}
                }else{
                    drawRect(material.lens,top,extent)
                    drawLayer(selectedInk)
                }
            }
            if(high)drawRoundRect(material.active,top,extent,radius,style=Stroke(1.6.dp.toPx()))
            else if(glass)drawGlassRim(rect,angle+1.57f,.22f+.78f*power,true)
        }){
        Row(Modifier.fillMaxWidth().padding(4.dp)) {
        labels.forEachIndexed{i,label->
            val on=grade==i-1
            val amount by animateFloatAsState(if(on)1f else 0f,tween(if(on)340 else 155),label="Route symbol")
            val color=material.normal
            Row(Modifier.weight(1f).heightIn(min=44.dp).graphicsLayer{
                val v=1f+.075f*motion.lift.value*lensCoverage(motion.x.value-i)
                scaleX=v;scaleY=v
            }.semantics{selected=on}.clickable(interactionSource=remember{MutableInteractionSource()},indication=null,role=Role.Tab){select(i)},
                verticalAlignment=V,horizontalArrangement=Arrangement.Center){
                Canvas(Modifier.size(21.dp)){
                    val v=amount.coerceIn(0f,1f)
                    val lift=sin(v*PI.toFloat())
                    val pen=Stroke(1.8f,join=StrokeJoin.Round)
                    translate(center.x,center.y){
                        scale(size.width/22f*(1f+.1f*lift),pivot=Offset.Zero) {
                            when(i) {
                                0->repeat(4){j->
                                    val a=(j+v-.5f)*PI.toFloat()/2f
                                    val c=Offset(cos(a),sin(a))*(5.65f+1.8f*lift)
                                    drawRoundRect(color,c-Offset(3.1f,3.1f),Size(6.2f,6.2f),CornerRadius(1.55f+lift*1.55f))
                                }
                                1->{
                                    drawCircle(color,6.35f+1.1f*lift,Offset.Zero,style=pen)
                                    drawCircle(color,2.4f*v,Offset.Zero)
                                }
                                2->{
                                    val flag=(v*1.9f).coerceIn(0f,1f)
                                    for(j in 0..1){
                                        val x=if(j==0)-4f else 4f
                                        val high=(if(j==0)11.5f else 8f)+2f*lift
                                        val peak=Path().apply{
                                            moveTo(x-5.5f,6f);lineTo(x,6f-high);lineTo(x+5.5f,6f);close()
                                        }
                                        if(j==1)drawPath(peak,color)
                                        drawPath(peak,color,style=pen)
                                    }
                                    if(flag>0f){
                                        val top=-5.5f-2f*lift-4.2f*flag
                                        drawLine(color,Offset(-4f,-5f),Offset(-4f,top),1.5f)
                                        drawPath(Path().apply{
                                            moveTo(-4f,top);relativeLineTo(flag*5f,1.5f);relativeLineTo(-flag*5f,1.5f);close()
                                        },color)
                                    }
                                }
                                3->rotate(90f*v,pivot=Offset.Zero){
                                    drawPath(Path().apply{moveTo(0f,-8f);lineTo(7.5f,0f);lineTo(0f,8f);lineTo(-7.5f,0f);close()},color)
                                }
                            }
                        }
                    }
                }
                Gap(5)
                Label(label,14,color,true)
            }
        }
    }
}
}
