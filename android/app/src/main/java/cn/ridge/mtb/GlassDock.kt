package cn.ridge.mtb

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.*

import android.os.Build
import android.util.Log
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import kotlin.math.*

val LocalDockSpace=compositionLocalOf{0.dp}

// Navigation uses silver glass in both themes. Keep the accent on the glyphs,
// separate from the route colors and from the material below the glass.
@Immutable
internal class NavigationGlass(val light:Boolean,val contrast:Boolean,monochrome:Boolean=false){
    val normal=if(light)Color(0xff222327) else Color(0xfff3f3f5)
    val active=when{
        monochrome->if(light)Color.Black else Color.White
        light && contrast->Color(0xff003e92)
        light->Color(0xff0059c8)
        contrast->Color(0xffa3d6ff)
        else->Color(0xff69b1ff)
    }
    val plain=if(light)Color(0xfffafafd) else Color(0xff1a1b1f)
    val track=when {
        contrast -> SolidColor(plain)
        light -> Brush.verticalGradient(listOf(Color(0xffe9e9ef),Color(0xffe5e5eb)))
        else -> Brush.verticalGradient(listOf(Color(0xff25262a),Color(0xff1b1c20)))
    }
    val lens=when {
        contrast -> SolidColor(if(light)Color.White else Color.Black)
        light -> Brush.verticalGradient(listOf(Color(0xffffffff),Color(0xfffafaff)))
        else -> Brush.verticalGradient(listOf(Color(0xff45454a),Color(0xff39393e)))
    }
    val dockLens=if(light && !contrast) SolidColor(Color(0xffe5e5eb)) else lens
}

@Composable
private fun TabFace(tint:Color,mod:Modifier,iconScale:(Int)->Float,selected:Boolean) {
    Row(mod.padding(horizontal=4.dp),verticalAlignment=V) {
        Tab.entries.forEach{tab->
            Column(Modifier.weight(1f).fillMaxHeight().graphicsLayer{
                val factor=iconScale(tab.ordinal)
                scaleX=factor
                scaleY=factor
            },verticalArrangement=Arrangement.Center,horizontalAlignment=H){
                Box(Modifier.size(42.dp,27.dp),contentAlignment=Alignment.Center){
                    Glyph(tab.icon,22,tint,selected && tab==Tab.Feed,stroke=if(selected)2.16f else 1.92f)
                }
                Gap(1)
                Label(tab.label,11,tint,true)
            }
        }
    }
}

internal fun Modifier.dockGestures(motion:DockPhysics,nav:Navigator,count:Int=Tab.entries.size,committed:()->Int={nav.tab.ordinal},select:(Int)->Unit) =
    pointerInput(motion,nav,count) {
        val pad=4.dp.toPx()
        val maxY=4.dp.toPx()
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            if(!nav.atRoot)return@awaitEachGesture
            down.consume()
            val w=size.width.toFloat()
            val start=dockSlot(down.position.x,w,count,pad)
            val origin=dockFinger(down.position.x,w,count,pad)
            fun vertical(y:Float)=((y-size.height/2)*.105f).coerceIn(-maxY,maxY)
            motion.press(start,vertical(down.position.y))
            var hovered=start
            var dragging=false
            var destination:Int?=null
            try {
                while(true){
                    val event=awaitPointerEvent(PointerEventPass.Initial)
                    val change=event.changes.firstOrNull{it.id==down.id}?:break
                    if(event.changes.count{it.pressed}>1 || change.isConsumed)break
                    val delta=change.position-down.position
                    if(abs(delta.y)>size.height*1.62f)break
                    if(!dragging && abs(delta.x)>viewConfiguration.touchSlop*.55f)dragging=true
                    change.consume()
                    if(dragging){
                        val finger=dockFinger(change.position.x,w,count,pad)
                        val raw=dragPosition(start,origin,finger)
                        motion.drag(elasticPosition(raw,count),vertical(change.position.y),finger-origin)
                        val near=dockDetent(raw,hovered,count)
                        if(near!=hovered){
                            hovered=near
                            if(change.pressed)motion.detent()
                        }
                    }
                    if(!change.pressed){
                        destination=hovered
                        break
                    }
                }
            }finally{
                motion.release(destination?:committed(),dragging,cancelled=destination==null)
            }
            destination?.let(select)
        }
    }

private fun DrawScope.capsule(rect:RoundRect,color:Color) {
    drawRoundRect(color,Offset(rect.left,rect.top),Size(rect.width,rect.height),CornerRadius(rect.height/2))
}

private fun DrawScope.drawPane(frosted:GraphicsLayer?,bar:Size,contact:Offset,power:Float,high:Boolean,daylight:Boolean){
    if(frosted!=null)drawLayer(frosted)
    val base=when {
        daylight && high -> Color.White
        daylight && frosted!=null -> Color(0x73FBFBFD)
        daylight -> Color(0xF9F9F9FB)
        high -> Color.Black
        frosted!=null -> Color(0x8716171B)
        else -> Color(0xF51D1D20)
    }
    drawRect(base,size=bar)
    if(frosted!=null && !high) {
        // The label baseline needs more contrast over a moving, sunlit photo.
        drawRect(Brush.verticalGradient(listOf(Color.Transparent,if(daylight)Color.White.copy(.16f) else Color.Black.copy(.16f)),
            startY=bar.height*.43f,endY=bar.height),size=bar)
    }
    if(!high && power>.003f) {
        drawRect(Color.White.copy(.022f*power),size=bar)
        val reflection=Brush.radialGradient(listOf(Color.White.copy(.16f*power),Color.White.copy(.095f*power),Color.Transparent),
            contact,bar.height*1.26f)
        drawRect(reflection,size=bar)
    }
}

@Composable
internal fun rememberDockMotion(nav:Navigator):DockPhysics {
    val view=LocalView.current
    val motion=remember(view,nav){DockPhysics(nav.tab.ordinal,view)}
    DisposableEffect(motion){onDispose {motion.dispose()}}
    LaunchedEffect(motion,nav){snapshotFlow{nav.tab.ordinal}.collect{motion.sync(it)}}
    return motion
}

internal fun Navigator.selectTab(index:Int) {
    if(!atRoot)return
    val destination=Tab.entries[index]
    if(destination==Tab.Start && tracker.current!=null)ride() else if(destination!=tab)root(destination)
}

@Composable
internal fun GlassDock(scene:GraphicsLayer,glass:Boolean,mod:Modifier) {
    val nav=LocalNav.current
    val colors=LocalRidgeColors.current
    val high=nav.store.flag("contrast")
    val monochrome=nav.store.dockStyle==DockStyle.SILVER
    val material=remember(colors.light,high,monochrome){NavigationGlass(colors.light,high,monochrome)}
    val dp=LocalDensity.current
    val total=Tab.entries.size
    var sizePx by remember{mutableStateOf(IntSize.Zero)}
    val motion=rememberDockMotion(nav)
    val angle=rememberDockLight(glass && !high)
    val iconScale:(Int)->Float=remember(motion){
        { i -> lensIconScale(motion.lift.value,lensCoverage(motion.x.value-i)) }
    }
    val frost=remember(sizePx,dp,glass,colors.light){
        if(glass && Build.VERSION.SDK_INT>=31 && sizePx.width>0 && sizePx.height>0)
            runCatching{dockFrost(dp.density,sizePx,colors.light)}.onFailure{
                Log.w("RidgeDock","Frost unavailable",it)
            }.getOrNull() else null
    }
    val optic=remember(dp,glass){
        if(glass && Build.VERSION.SDK_INT>=33) runCatching{dockLensEffect(dp.density)}.onFailure{
            Log.w("RidgeDock","Lens shader unavailable",it)
        }.getOrNull() else null
    }
    val frosted=rememberGraphicsLayer()
    val ink=rememberGraphicsLayer()
    val lens=rememberGraphicsLayer()
    SideEffect { frosted.renderEffect=frost }
    val background=if(frost!=null)frosted else null
    val shape=RoundedCornerShape(50)
    val bottom=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()+13.dp
    fun DrawScope.bounds():RoundRect {
        val g=lensGeometry(size.width,size.height,4.dp.toPx(),total,motion.x.value,motion.width.value,
            motion.x.speed/11f,motion.height.value)
        val cy=size.height*.5f+motion.y.value
        return RoundRect(g.center-g.width/2,cy-g.height/2,g.center+g.width/2,cy+g.height/2,CornerRadius(g.height/2))
    }
    Box(mod.fillMaxWidth().padding(horizontal=20.dp,vertical=13.dp)){
        Box(Modifier.fillMaxWidth().height(64.dp).onSizeChanged{sizePx=it}
            .dockGestures(motion,nav,select=nav::selectTab).graphicsLayer{
                translationX=motion.panel.value*4.dp.toPx()
            }){
            // The scene, base plate and accent icons stay separate. Only the small
            // moving capsule sees the combined backdrop and the dispersion filter.
            Box(Modifier.matchParentSize().graphicsLayer{
                val expansion=16.dp.toPx()/size.width.coerceAtLeast(1f)
                scaleX=1f+expansion*motion.lift.value
                scaleY=scaleX
            }.shadow(if(colors.light)6.dp else 9.dp,shape,clip=false,ambientColor=if(colors.light)Color(0xff41434b) else Color.Black,spotColor=if(colors.light)Color(0xff393b44) else Color.Black).clip(shape)){
                Canvas(Modifier.matchParentSize()){
                    val bar=size
                    val power=motion.lift.value.coerceIn(0f,1f)
                    if(background!=null){
                        background.record(dp,layoutDirection,IntSize(bar.width.roundToInt(),bar.height.roundToInt())) {
                            translate(-(scene.size.width-bar.width)/2,-(scene.size.height-bar.height-bottom.toPx())){
                                drawLayer(scene)
                            }
                        }
                    }
                    val focus=if(power>.003f)bounds().center else center
                    drawPane(background,bar,focus,power,high,colors.light)
                    if(!high){
                        val outline=RoundRect(0f,0f,bar.width,bar.height,CornerRadius(bar.height/2))
                        drawGlassRim(outline,angle.value-.7854f,.68f,false)
                    }
                }
            }

            TabFace(material.normal,Modifier.matchParentSize().clearAndSetSemantics{}, {1f},false)
            TabFace(material.active,Modifier.matchParentSize().clearAndSetSemantics{}.drawWithContent{
                val bar=size
                val rect=bounds()
                val power=motion.lift.value.coerceIn(0f,1f)
                val plate=RoundRect(0f,4.dp.toPx(),bar.width,bar.height-4.dp.toPx(),CornerRadius(28.dp.toPx()))
                val path=Path().apply{addRoundRect(rect)}
                val platePath=Path().apply{addRoundRect(plate)}
                ink.record { this@drawWithContent.drawContent() }
                if(power>.005f && !high) {
                    capsule(rect.translate(Offset(0f,2.dp.toPx()*power)),Color.Black.copy(.18f*power))
                }
                clipPath(path) {
                    if(high) {
                        drawRect(material.lens,topLeft=Offset(rect.left,rect.top),size=Size(rect.width,rect.height))
                        drawLayer(ink)
                    } else if(background!=null && optic!=null && power>.008f) {
                        val pixels=IntSize(rect.width.roundToInt().coerceAtLeast(1),rect.height.roundToInt().coerceAtLeast(1))
                        val source=RoundRect(0f,0f,bar.width,bar.height,CornerRadius(bar.height/2))
                        val light=angle.value-.7854f
                        lens.renderEffect=optic.filter(pixels,power)
                        lens.record(dp,layoutDirection,pixels) {
                            translate(-rect.left,-rect.top) {
                                translate(-(scene.size.width-bar.width)/2,-(scene.size.height-bar.height-bottom.toPx())){
                                    drawLayer(scene)
                                }
                                // Feed the dock's glancing reflections through the lens as well.
                                drawGlassRim(source,light,.87f*power,false)
                                clipPath(platePath) {
                                    drawPane(background,bar,rect.center,power,false,colors.light)
                                    drawRect(material.dockLens,alpha=.85f-.42f*power)
                                    drawLayer(ink)
                                }
                            }
                        }
                        translate(rect.left,rect.top){ drawLayer(lens) }
                    } else {
                        capsule(rect,material.plain)
                        clipPath(platePath){
                            drawPane(background,bar,rect.center,power,false,colors.light)
                            drawRect(material.dockLens,alpha=.85f-.42f*power)
                            drawLayer(ink)
                        }
                    }
                }
                if(high)drawRoundRect(material.active,Offset(rect.left,rect.top),Size(rect.width,rect.height),
                    CornerRadius(rect.height/2),style=Stroke(1.3.dp.toPx()))
                else {
                    drawGlassRim(rect,angle.value+1.5708f,.19f+.81f*power,true)
                }
            },iconScale,true)
            Row(Modifier.matchParentSize().padding(horizontal=4.dp)){
                Tab.entries.forEach{tab->
                    Box(Modifier.fillMaxHeight().weight(1f).semantics{
                        contentDescription=tab.label
                        selected=tab==nav.tab
                    }.clickable(interactionSource=remember{MutableInteractionSource()},indication=null,role=Role.Tab){
                        nav.selectTab(tab.ordinal)
                    })
                }
            }
        }
    }
}
