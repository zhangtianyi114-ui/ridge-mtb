package cn.ridge.mtb

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

import android.graphics.Paint as APaint
import android.graphics.Path as APath
import android.graphics.PathMeasure as AMeasure
import android.graphics.Canvas as ACanvas
import android.graphics.Typeface
import androidx.compose.foundation.gestures.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.core.graphics.PathParser
import kotlin.math.*

internal fun path(d:String):APath=PathParser.createPathFromPathData(d)
internal fun stroke(c:Color,w:Float)=APaint(APaint.ANTI_ALIAS_FLAG).apply {
    color=c.toArgb();strokeWidth=w;style=APaint.Style.STROKE;strokeJoin=APaint.Join.ROUND;strokeCap=APaint.Cap.ROUND
}
internal fun fill(c:Color)=APaint(APaint.ANTI_ALIAS_FLAG).apply {color=c.toArgb()}
internal fun ACanvas.mapText(s:String,x:Float,y:Float,sz:Float,fg:Color,bg:Color,outline:Float=2.8f) {
    val p=fill(bg).apply {textSize=sz;textAlign=APaint.Align.CENTER;typeface=Typeface.DEFAULT_BOLD;strokeWidth=outline;strokeJoin=APaint.Join.ROUND}
    p.style=APaint.Style.STROKE
    drawText(s,x,y,p)
    p.style=APaint.Style.FILL;p.color=fg.toArgb()
    drawText(s,x,y,p)
}
internal fun AMeasure.position(f:Float):Offset {
    val p=FloatArray(2)
    getPosTan(length*f.coerceIn(0f,1f),p,null)
    return Offset(p[0],p[1])
}
private object Features {
    val streams=path(Terrain.streams)
    val road=path(Terrain.road)
    val creek=path(Terrain.water)
    val paths=path(Terrain.trails)
    val streets=path(Terrain.streets)
    val arrow=path("M-4-3 4 0-4 3-2 0Z")
    val summit=path("M-5 2 -2-4 0 0 2-3 5 2Z")
    val camera=path("M-5-3h2l1.5-1.7h3L3-3h2v6.5H-5Z")
    val lane=path(Terrain.lane)
    val links=path(Terrain.links)
    val lines=path(Terrain.paths)
    val river=path(Terrain.river)
    val ahead=path(Terrain.ahead)
    val behind=path(Terrain.behind)
    val head=path("M0-16 13.2 12 0 6.5-13.2 12Z")
}

@Composable
fun TinyRoute(t:Trail,mod:Modifier) {
    val shape=remember(t.id){path(t.path)}
    Canvas(mod.desc(t.name+"的路线轮廓")) {
        val k=min(size.width/335f,size.height/262f)
        val c=drawContext.canvas.nativeCanvas
        c.save();c.translate(size.width*.5f,size.height*.5f);c.scale(k,k);c.translate(-200f,-233f)
        c.drawPath(shape,stroke(Night,17f))
        c.drawPath(shape,stroke(Lime,9f))
        val p=AMeasure(shape,false).position(0f)
        c.drawCircle(p.x,p.y,16f,fill(Ink));c.drawCircle(p.x,p.y,10f,fill(Lime))
        c.restore()
    }
}

private fun ACanvas.drawFeatures(night:Boolean) {
    val street=if(night)Color(0xAAACCABF) else Color(0xFFFDF7E5)
    drawPath(Features.creek,stroke(Color(0xFF67A1B6),2f))
    drawPath(Features.streams,stroke(Color(0xFF69A3AE),1.4f))
    drawPath(Features.road,stroke(Ink.copy(.32f),4.3f))
    drawPath(Features.road,stroke(street,2.7f))
    drawPath(Features.streets,stroke(street,1.9f))
    drawPath(Features.paths,stroke(if(night)Color(0x88D3DCCA) else Color(0xD743563C),1.35f).apply{
        pathEffect=android.graphics.DashPathEffect(floatArrayOf(3.4f,3f),0f)
    })
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun RouteContour(t:Trail,mod:Modifier,detail:Boolean,night:Boolean=false,
                          selected:Float?=null,zoom:Float=1f){
    val shape=remember(t.id){path(t.path)}
    val page=LocalPageMotion.current
    val scene=LocalPhotoMotion.current
    val key=scene?.rememberSharedContentState("contour/${t.id}")
    val progress=page?.transition?.animateFloat(transitionSpec={tween(330,easing=RidgeEase)},label="Trail scale"){
        if((it==EnterExitState.Visible)==detail)1f else 0f
    }
    val shared=if(page!=null && scene!=null && key!=null)with(scene){
        mod.sharedElement(key,page,boundsTransform={_,_->tween(330,easing=RidgeEase)},zIndexInOverlay=1f)
    }else mod
    Canvas(shared.desc(t.name+"的路线轮廓")){
        val q=if(key?.isMatchFound==true && progress!=null)progress.value.coerceIn(0f,1f) else if(detail)1f else 0f
        val k=min(size.width/(335+67*q),size.height/(262+149*q))
        val c=drawContext.canvas.nativeCanvas
        c.save()
        c.translate(size.width*.5f,size.height*(.5f+.068f*q))
        c.scale(k,k)
        c.translate(-200f-q,-233f+q)
        if(q<.995f){
            c.drawPath(shape,stroke(Night,17f-9.2f*q))
            c.drawPath(shape,stroke(Lime,9f-4.3f*q))
            val start=AMeasure(shape,false).position(0f)
            c.drawCircle(start.x,start.y,16f-6.4f*q,fill(Ink))
            c.drawCircle(start.x,start.y,10f-5.2f*q,fill(Lime))
            if(q>.72f){
                c.saveLayerAlpha(null,((q-.72f)/.28f*255).roundToInt())
                c.drawOverview(t,shape,night,selected,zoom,roads=false)
                c.restore()
            }
        }else c.drawOverview(t,shape,night,selected,zoom,roads=false)
        c.restore()
    }
}

private fun ACanvas.drawOverview(t:Trail,shape:APath,night:Boolean,selected:Float?,zoom:Float,roads:Boolean=true) {
    val measure=AMeasure(shape,false)
    val dark=Color(0xFF172318)
    val light=Color(0xFFF0F3DA)
    val c=if(night)light else Color(0xFF293823)
    val bg=if(night)dark else light
    val ink=fill(dark)
    val acid=fill(Lime)
    val white=fill(DarkColors.title)
    val k=1f/sqrt(zoom)
    if(roads)drawFeatures(night)
    drawPath(shape,stroke(dark.copy(.24f),10.2f*k))
    drawPath(shape,stroke(dark,7.8f*k))
    drawPath(shape,stroke(Lime,4.7f*k))
    for(f in listOf(.17f,.36f,.51f,.73f,.91f)){
        val pos=FloatArray(2);val tan=FloatArray(2)
        measure.getPosTan(measure.length*f,pos,tan)
        save(); translate(pos[0],pos[1]);rotate(atan2(tan[1],tan[0])*180f/PI.toFloat())
        scale(k,k);drawPath(Features.arrow,ink);restore()
    }
    fun marker(f:Float,start:Boolean) {
        val p=measure.position(f)
        save();translate(p.x,p.y);scale(k,k)
        drawCircle(0f,0f,11.4f,white)
        drawCircle(0f,0f,9.6f,ink)
        drawCircle(0f,0f,4.8f,if(start) acid else fill(DarkColors.alert))
        val title=if(!start)"终点" else if(t.direction=="单向")"起点" else "起点 / 终点"
        val w=if(title.length>3)36f else 23f
        val dy=if(p.y>340 || (t.id==1 && !start)) -38f else 14f
        drawRoundRect(-w,dy,w,dy+22f,11f,11f,fill(Night))
        mapText(title,0f,dy+15.5f,11.5f,DarkColors.title,Night)
        restore()
    }
    fun feature(f:Float,camera:Boolean){
        val p=measure.position(f)
        save();translate(p.x,p.y);scale(k,k)
        drawCircle(0f,0f,10.6f,white)
        drawCircle(0f,0f,9.1f,ink)
        drawPath(if(camera)Features.camera else Features.summit,white)
        if(camera)drawCircle(0f,0f,2.2f,ink)
        restore()
    }
    fun label(text:String,x:Int,y:Int,peak:Boolean=false){
        save();translate(x.toFloat(),y.toFloat());scale(k,k)
        if(peak) {
            drawPath(path("M-6-14 0-24 6-14Z"),stroke(bg,1.8f))
            drawPath(path("M-6-14 0-24 6-14Z"),fill(c))
        }
        mapText(text,0f,0f,11.8f,c,bg);restore()
    }
    if(t.id==0){
        label("青岚峰",100,132,true);label("松林弯",130,222)
        label("望山亭",247,187);label("北坡",325,110);label("南坡",252,355,true)
        for((x,y,v,angle) in listOf(listOf(43,196,450,-27),listOf(269,255,500,-36),listOf(355,137,600,35),listOf(147,86,550,23))){
            save();translate(x.toFloat(),y.toFloat());rotate(angle.toFloat())
            mapText(v.toString(),0f,0f,10.7f*k,c,bg.copy(.6f),1f);restore()
        }
    }else{
        label(t.hints[0],97,201);label(t.hints[1],182,103,true);label(t.hints[2],292,197);label(t.hints[3],190,277)
    }
    feature(.28f,false);feature(.61f,true)
    marker(0f,true)
    if(t.direction=="单向") marker(1f,false)
    if(selected!=null){
        val pt=measure.position(selected)
        drawCircle(pt.x,pt.y,15f*k,fill(DarkColors.amber.copy(.45f)))
        drawCircle(pt.x,pt.y,8f*k,ink);drawCircle(pt.x,pt.y,5.7f*k,fill(DarkColors.amber))
    }
}

@Composable
fun RouteMap(t:Trail,mod:Modifier,full:Boolean=false,selected:Float?=null) {
    val nav=LocalNav.current
    val db=nav.store
    val ctx=LocalContext.current
    val night=db.flag("terrainNight")
    val bookmark=db.flag("trail-${t.id}")
    val shape=remember(t.id){path(t.path)}
    var zoom by rememberSaveable{mutableFloatStateOf(1f)}
    var pan by remember{mutableStateOf(Offset.Zero)}
    fun scaleBy(mult:Float,shift:Offset=Offset.Zero,w:Float=0f,h:Float=0f){
        val z=(zoom*mult).coerceIn(1f,5f)
        val target=pan*(z/zoom)+shift
        val x=w*(z-1)/2
        val y=h*(z-1)/2
        pan=if(w==0f)Offset.Zero else Offset(target.x.coerceIn(-x,x),target.y.coerceIn(-y,y))
        zoom=z
    }
    val gestures=Modifier.pointerInput(full) {
        detectTapGestures(onTap={if(!full)nav.open("map/${t.id}")},onDoubleTap={p->
            if(zoom>1f)scaleBy(0f) else scaleBy(2f,Offset(size.width/2f,size.height/2f)-p,size.width.toFloat(),size.height.toFloat())
        })
    }.pointerInput(full){
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed=false)
            do {
                val e=awaitPointerEvent()
                if(e.changes.count{it.pressed}>1 || zoom>1.01f) {
                    scaleBy(e.calculateZoom(),e.calculatePan(),size.width.toFloat(),size.height.toFloat())
                    e.changes.forEach{it.consume()}
                }
            }while(e.changes.any{it.pressed})
        }
    }
    Box(mod.clipToBounds().background(Base).then(gestures).desc("${t.name}示意图，可双指缩放与拖动")){
        val transform=Modifier.fillMaxSize().graphicsLayer {
            scaleX=zoom;scaleY=zoom;translationX=pan.x;translationY=pan.y
        }
        Thumb(if(night)R.drawable.night else t.terrain,transform)
        Canvas(transform) {
            val k=min(size.width/402f,size.height/(if(full)326f else 411f))
            val c=drawContext.canvas.nativeCanvas
            c.save();c.translate(size.width/2f,size.height*(if(full).50f else .568f))
            c.scale(k,k);c.translate(-201f,-232f)
            if(full)c.drawOverview(t,shape,night,selected,zoom) else c.drawFeatures(night)
            c.restore()
        }
        if(!full)RouteContour(t,transform,true,night,selected,zoom)
        Box(Modifier.fillMaxWidth().fillMaxHeight(.34f).background(Brush.verticalGradient(listOf(Night.copy(.55f),Color.Transparent))))
        val dark=Night.copy(.92f)
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(16.dp,8.dp),verticalAlignment=V) {
            RoundIcon(Ic.Back,"返回",tint=Snow,bg=dark){nav.back()}
            Gap(9)
            Label(if(full)t.name else "示例路线",12,DarkColors.title,true,Modifier.panel(16,dark.copy(.68f)).padding(10.dp,5.dp))
            Spacer(Modifier.weight(1f))
            RoundIcon(Ic.Save,if(bookmark)"取消收藏路线" else "收藏路线",tint=if(bookmark)Lime else DarkColors.title,bg=dark,filled=bookmark){
                val add=db.toggle("trail-${t.id}");ctx.hint(if(add)"已收藏路线" else "已取消收藏")
            }
            Gap(8)
            RoundIcon(Ic.Share,"分享路线",tint=Snow,bg=dark){
                ctx.sharePlain("RIDGE · ${t.name}\n${t.city} · ${t.grade} · ${t.distance} km · 爬升 ${t.up} m\n示例路线，仅供体验，请勿用于实地导航。")
            }
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(end=16.dp,bottom=if(full)22.dp+LocalDockSpace.current else 34.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(full){
                RoundIcon(Ic.Plus,"放大地图",tint=Snow,bg=dark){scaleBy(1.5f)}
                RoundIcon(Ic.Minus,"缩小地图",tint=Snow,bg=dark){scaleBy(1/1.5f)}
            }
            RoundIcon(Ic.Layers,"切换地形图层",tint=Snow,bg=dark){db.toggle("terrainNight")}
            RoundIcon(Ic.Locate,"重置视野",tint=Snow,bg=dark){scaleBy(0f);ctx.hint("已显示整条路线")}
        }
        Row(Modifier.align(Alignment.BottomStart).padding(start=16.dp,bottom=if(full)22.dp+LocalDockSpace.current else 32.dp)
            .panel(16,Night.copy(.82f)).touch{if(full)nav.back() else nav.open("map/${t.id}")}.padding(10.dp,7.dp),verticalAlignment=V){
            Glyph(if(full)Ic.Back else Ic.Expand,14,Snow);Gap(5)
            Label(if(full)"返回详情" else "全屏",12,DarkColors.title,true)
        }
        if(full)Label("示意图 · 请勿用于导航",12,DarkColors.title,true,Modifier.align(Alignment.TopCenter)
            .statusBarsPadding().padding(top=76.dp).panel(14,dark).padding(12.dp,5.dp))
    }
}

@Composable
fun FullMap(t:Trail)=if(t.mapped)GeographicMap(t,Modifier.fillMaxSize(),true) else RouteMap(t,Modifier.fillMaxSize(),true)


@Composable
fun DemoTerrain(t:Trail,meters:Double,mod:Modifier,light:Boolean=false,overview:Boolean=false) {
    val shape=remember(t.id){path(t.path)}
    val pct=(meters/(t.km*1000)%1).toFloat()
    Box(mod.clipToBounds()){
        Thumb(if(light)t.terrain else R.drawable.nav,Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize().desc("模拟试骑图，不可实地导航")) {
            val c=drawContext.canvas.nativeCanvas
            val k=if(overview)min(size.width/384f,size.height/370f) else max(size.width/402f,size.height/452f)
            c.save()
            c.translate(size.width/2f,size.height*if(overview).6f else .65f)
            c.scale(k,k)
            val marker=if(overview){
                c.translate(-201f,-228f)
                c.drawOverview(t,shape,!light,null,1f)
                AMeasure(shape,false).position(pct)
            }else{
                c.translate(-194f,-295f)
                val lineColor=if(light)Color(0xCCE8EFDE) else Color(0x99C1CDBE)
                val fg=if(light)Ink else Color(0xFFE8EFE3)
                val bg=if(light)DarkColors.title else DarkColors.tile
                c.drawPath(Features.lane,stroke(lineColor,2.9f))
                c.drawPath(Features.links,stroke(lineColor,1.8f))
                c.drawPath(Features.lines,stroke(if(light)Ink.copy(.52f) else lineColor,1.45f).apply{
                    pathEffect=android.graphics.DashPathEffect(floatArrayOf(4f,4f),0f)
                })
                c.drawPath(Features.river,stroke(Color(0xFF72A3B3),2.2f))
                c.drawPath(Features.behind,stroke(Ink,11f));c.drawPath(Features.behind,stroke(Color(0xFFE4EAD9),6.4f))
                c.drawPath(Features.ahead,stroke(Ink,12f));c.drawPath(Features.ahead,stroke(Lime,7.1f))
                c.mapText(t.hints[1],83f,175f,12f,fg,bg.copy(.7f),1f)
                c.save();c.rotate(-18f,324f,211f)
                c.mapText(t.section,324f,211f,13f,fg,bg.copy(.7f),1f);c.restore()
                for((x,y,v,angle) in listOf(listOf(86,247,550,-51),listOf(306,314,600,-51),listOf(33,252,500,-20),listOf(308,247,650,-22))){
                    c.save();c.rotate(angle.toFloat(),x.toFloat(),y.toFloat())
                    c.mapText(v.toString(),x.toFloat(),y.toFloat(),11f,fg.copy(.7f),bg.copy(.6f),1f);c.restore()
                }
                c.drawCircle(190f,200f,8f,fill(Lime));c.drawCircle(190f,200f,4.7f,fill(Ink))
                val dist=(meters%480.0).toFloat()
                val d=if(dist<120)dist/120 else (dist-480)/360
                if(d>=0)AMeasure(Features.ahead,false).position(d*.259f)
                else AMeasure(Features.behind,false).position(-d*.35f)
            }
            c.save();c.translate(marker.x,marker.y)
            if(overview)c.scale(.65f,.65f)
            c.drawCircle(0f,0f,65f,fill(Lime).apply{
                shader=android.graphics.RadialGradient(0f,0f,65f,Lime.copy(.36f).toArgb(),
                    Lime.copy(0f).toArgb(),android.graphics.Shader.TileMode.CLAMP)
            })
            c.drawPath(path("M0 0 -35-93 59-93Z"),fill(Lime).apply{
                shader=android.graphics.LinearGradient(0f,-93f,0f,0f,Lime.copy(0f).toArgb(),
                    Lime.copy(.5f).toArgb(),android.graphics.Shader.TileMode.CLAMP)
            })
            c.drawCircle(0f,0f,34f,fill(Lime.copy(.13f)))
            c.drawCircle(0f,0f,34f,stroke(Lime.copy(.26f),1f))
            c.drawCircle(0f,0f,23.7f,fill(DarkColors.title))
            c.drawCircle(0f,0f,21.1f,fill(Ink));c.rotate(12f);c.drawPath(Features.head,fill(Lime))
            c.restore();c.restore()
        }
    }
}

// Local east/south metre axes for the offline trace. The live marker uses
// the exact same projection without becoming an extra recorded sample.
internal class Plot(val nodes:List<Offset>,val splits:Set<Int>,
                    val cumulative:DoubleArray=distancesAlong(nodes,splits),
                    private val fixes:List<Fix> = emptyList(),
                    private val projection:(Fix)->Offset={Offset.Zero}) {
    val left=nodes.minOfOrNull{it.x}?:0f
    val right=nodes.maxOfOrNull{it.x}?:0f
    val top=nodes.minOfOrNull{it.y}?:0f
    val bottom=nodes.maxOfOrNull{it.y}?:0f
    fun locate(fix:Fix):Offset=projection(fix)

    fun positionAt(index:Int,fraction:Double):Offset {
        if(fraction<=0.0 || index>=nodes.lastIndex || index+1 in splits)return nodes[index]
        if(fixes.isEmpty())return androidx.compose.ui.geometry.lerp(nodes[index],nodes[index+1],fraction.toFloat())
        return locate(fixes[index].interpolateArc(fixes[index+1],fraction))
    }
}

internal fun project(input:List<Fix>,includeLatest:Boolean=false,reference:Fix?=null):Plot {
    val points=displayFixes(input,includeLatest)
    val origin=reference?:points.firstOrNull()?:return Plot(emptyList(),emptySet())
    val lat=Math.toRadians(origin.lat)
    val sin0=sin(lat)
    val cos0=cos(lat)
    // Azimuthal equidistant projection: distance and bearing from the
    // origin remain true even near a pole or the antimeridian.
    fun locate(p:Fix):Offset {
        val b=Math.toRadians(p.lat)
        val delta=Math.toRadians(p.lon-origin.lon)
        val forward=cos(b)*cos(delta)
        val east=cos(b)*sin(delta)
        val north=cos0*sin(b)-sin0*forward
        val radial=sin0*sin(b)+cos0*forward
        val norm=hypot(north,east)
        val distance=6371000.0*atan2(norm,radial)
        if(norm<1e-14)return if(radial>=0.0)Offset.Zero else Offset(distance.toFloat(),0f)
        val scale=distance/norm
        return Offset((east*scale).toFloat(),(-north*scale).toFloat())
    }
    val starts=mutableSetOf<Int>()
    val distances=DoubleArray(points.size)
    var meters=0.0
    val nodes=points.mapIndexed{i,p->
        if(p.startSegment)starts.add(i)
        else if(i>0)meters+=geoDistance(points[i-1],p)
        distances[i]=meters
        locate(p)
    }
    return Plot(nodes,starts,distances,points,::locate)
}
// Both overlays use identical metre axes. The guide never contributes a
// sample, segment, or distance to the rider's plot, even before the first fix.
internal class OfflineFrame(track:Plot,guide:Plot?){
    private val planned=guide?.takeIf{it.nodes.isNotEmpty()}
    private val base=if(track.nodes.isEmpty())planned?:track else track
    private val left=min(base.left,planned?.left?:base.left)
    private val top=min(base.top,planned?.top?:base.top)
    private val right=max(base.right,planned?.right?:base.right)
    private val bottom=max(base.bottom,planned?.bottom?:base.bottom)
    val spanX=max(right-left,65f)
    val spanY=max(bottom-top,65f)
    val center=Offset((left+right)*.5f,(top+bottom)*.5f)
}

@Composable
internal fun TracePlot(fixes:List<Fix>,mod:Modifier,closeUp:Boolean=false,bright:Boolean=false,
                       live:Boolean=false,playback:State<Float>?=null,reportPlot:Plot?=null,
                       position:Fix?=null,recording:Boolean=false,user:Fix?=null,guide:TrackGeometry?=null,
                       routeToolbar:Boolean=false,sheetOverlap:Dp=0.dp) {
    val reference=if(guide==null)null else fixes.firstOrNull()?:guide.fixes.firstOrNull()
    val plan=remember(guide,reference){guide?.let{project(it.fixes,reference=reference)}}
    val planCache=remember(plan){plan?.let{TracePathCache(it)}}
    val plot=reportPlot?:if(fixes.size>512){
        // Build long tracks away from the renderer, keeping the previous line
        // visible while the new sample is projected.
        val prepared by produceState<Plot?>(null,fixes,closeUp,reference){
            value=withContext(Dispatchers.Default){project(fixes,includeLatest=closeUp,reference=reference)}
        }
        prepared?:return
    }else remember(fixes,fixes.size,closeUp,reference){project(fixes,includeLatest=closeUp,reference=reference)}
    val pathCache=remember(plot){TracePathCache(plot)}
    val frame=remember(plot,plan){OfflineFrame(plot,plan)}
    val description=(if(plan!=null)"离线跟骑 · 紫色虚线为计划路线 · " else "")+
        "北向 GPS 轨迹 · ${fixes.size} 个轨迹点"
    val bg=if(bright)Color(0xffe2ebdd) else Color(0xFF182020)
    val fg=if(bright)Ink else DarkColors.title
    // Keep the grid beneath the two rounded sheet corners. Place its
    // annotations and the fit bounds inside the actually visible area.
    val topInset=if(routeToolbar)WindowInsets.statusBars.asPaddingValues().calculateTopPadding() else 0.dp
    Canvas(mod.clipToBounds().background(bg).desc(description)){
        if(size.width<1f || size.height<1f)return@Canvas
        val pad=min(42.dp.toPx(),size.minDimension*.26f)
        val w=size.width;val h=size.height
        val visibleHeight=h-sheetOverlap.toPx()
        val roof=when{
            live->min(116.dp.toPx(),h*.39f)
            reportPlot!=null->min(63.dp.toPx(),h*.29f)
            routeToolbar->min((topInset+77.dp).toPx(),visibleHeight*.48f)
            else->pad
        }
        val foot=when{
            live->min(47.dp.toPx(),h*.24f)
            reportPlot!=null->roof
            routeToolbar->sheetOverlap.toPx()+min(56.dp.toPx(),visibleHeight*.25f)
            else->pad
        }
        val marker=if(recording)position else user
        val current=position?.let(plot::locate)
        val blue=marker?.let(plot::locate)
        // With only a plan, frame the whole route until a real fix arrives.
        val focus=if(closeUp)blue?:current?:plot.nodes.lastOrNull() else null
        val k=if(focus!=null)w/max(200f,(marker?.accuracy?:0f)*3f)
            else min((w-2*pad)/frame.spanX,(h-roof-foot)/frame.spanY).coerceAtLeast(.000001f)
        val origin=focus?:frame.center
        val center=Offset(w*.5f,(roof+h-foot)*.5f)
        fun screen(p:Offset)=center+(p-origin)*k
        val step=10.0.pow(ceil(log10((23.dp.toPx()/k).toDouble()))).toFloat()
        val unit=if(step*k>95.dp.toPx())step/2f else step
        val grid=unit*k
        fun ticks(start:Float,max:Float,vertical:Boolean) {
            var pos=(start%grid+grid)%grid
            while(pos<max && grid>0f){
                drawLine(fg.copy(.080f),if(vertical)Offset(pos,0f) else Offset(0f,pos),
                    if(vertical)Offset(pos,h) else Offset(w,pos),.85.dp.toPx())
                pos+=grid
            }
        }
        val at=screen(Offset.Zero)
        ticks(at.x,w,true);ticks(at.y,h,false)
        if(plan!=null && planCache!=null && plan.nodes.size>1 &&
            screen(Offset(plan.left,plan.top)).let{it.x<w && it.y<h} &&
            screen(Offset(plan.right,plan.bottom)).let{it.x>0 && it.y>0}){
            planCache.prepare(plan.nodes.lastIndex,plan.nodes.last(),k,center,origin)
            val dashed=Stroke(4.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round,
                pathEffect=PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(),7.dp.toPx())))
            val color=if(bright)Color(0xff6f42c1) else Color(0xffbf9aff)
            planCache.forEachVisible{drawPath(it,color,style=dashed)}
        }
        val visible=plot.visibleEnd(playback?.value?:1f)
        if(visible!=null){
            pathCache.prepare(visible.first,visible.second,k,center,origin)
            fun strokeLine(color:Color,width:Float) {
                val style=Stroke(width,cap=StrokeCap.Round,join=StrokeJoin.Round)
                pathCache.forEachVisible { segment->drawPath(segment,color,style=style) }
            }
            strokeLine(Ink,7.dp.toPx())
            strokeLine(Lime,4.dp.toPx())
        }
        if(plot.nodes.isNotEmpty()){
            val start=screen(plot.nodes.first())
            drawCircle(DarkColors.title,8.dp.toPx(),start);drawCircle(Ink,6.dp.toPx(),start)
            val end=screen(current?:visible!!.second)
            if(!recording){
                drawCircle(Lime.copy(.25f),21.dp.toPx(),end)
                drawCircle(Ink,10.dp.toPx(),end)
                drawCircle(DarkColors.title,8.dp.toPx(),end)
                drawCircle(Lime,6.dp.toPx(),end)
            }else if(blue==null)drawCircle(Color(0xff8b9297),6.dp.toPx(),end)
        }
        if(blue!=null){
            val point=screen(blue)
            val radius=marker.accuracy*k
            val disk=if(bright)Color(0xff1962ad) else Color(0xff66b6ff)
            drawCircle(disk.copy(.19f),radius,point)
            drawCircle(disk.copy(.65f),radius,point,style=Stroke(1.dp.toPx()))
            drawCircle(Color.White,9.dp.toPx(),point)
            drawCircle(Color(0xff1478ee),6.5.dp.toPx(),point)
        }
        // The report owns both corners for its point count and controls.
        if(reportPlot!=null)return@Canvas
        if(routeToolbar && visibleHeight<(topInset+123.dp).toPx())return@Canvas
        val left=20.dp.toPx();val base=visibleHeight-(if(routeToolbar)10.dp else 21.dp).toPx()
        drawLine(fg,Offset(left,base),Offset(left+grid,base),1.5.dp.toPx())
        listOf(left,left+grid).forEach{x->drawLine(fg,Offset(x,base),Offset(x,base-5.dp.toPx()),1.5.dp.toPx())}
        val label=if(unit<1000)"${unit.roundToInt()} m" else "${decimal(unit/1000.0,1)} km"
        drawContext.canvas.nativeCanvas.mapText(label,left+grid/2,base-7.dp.toPx(),11.dp.toPx(),fg,bg)
        if(routeToolbar)drawContext.canvas.nativeCanvas.mapText("↑ N",left+grid+23.dp.toPx(),base-1.dp.toPx(),12.dp.toPx(),fg,bg)
        else drawContext.canvas.nativeCanvas.mapText("↑ N",left+10.dp.toPx(),if(live)roof+20.dp.toPx() else 29.dp.toPx(),12.dp.toPx(),fg,bg)
    }
}

