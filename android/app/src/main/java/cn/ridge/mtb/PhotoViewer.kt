package cn.ridge.mtb

import android.graphics.Paint
import android.graphics.RectF
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlin.math.*

@Stable
internal class PhotoViewerState(val post:Post,initial:Int,val origin:Rect) {
    var index by mutableIntStateOf(initial)
}

internal fun panLimit(pan:Offset,photo:Size,viewport:Size,zoom:Float):Offset {
    val maxX=max(0f,(photo.width*zoom-viewport.width)/2f)
    val maxY=max(0f,(photo.height*zoom-viewport.height)/2f)
    return Offset(pan.x.coerceIn(-maxX,maxX),pan.y.coerceIn(-maxY,maxY))
}

private fun fitSize(ratio:Float,area:Size):Size {
    val w=min(area.width,area.height*ratio)
    return Size(w,w/ratio)
}

@Composable
internal fun PhotoViewer(viewer:PhotoViewerState,close:()->Unit) {
    val post=viewer.post
    val pager=rememberPagerState(initialPage=viewer.index,pageCount={post.photos.size})
    val nav=LocalNav.current
    var shift by remember{mutableStateOf(Offset.Zero)}
    val enter=remember{Animatable(0f)}
    var drag by remember{mutableStateOf(Offset.Zero)}
    var closing by remember{mutableStateOf(false)}
    var back by remember{mutableFloatStateOf(0f)}
    val scope=rememberCoroutineScope()
    var rebound by remember{mutableStateOf<Job?>(null)}
    var zoom by remember{mutableFloatStateOf(1f)}
    var pan by remember{mutableStateOf(Offset.Zero)}
    val pixels=remember{Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)}
    LaunchedEffect(pager){
        snapshotFlow {pager.settledPage}.collect{
            viewer.index=it
            nav.browse.photos.update(post.id,it,post.photos.size)
        }
    }
    LaunchedEffect(closing){
        if(!closing)enter.animateTo(1f,tween(275,easing=RidgeEase))
        else {
            rebound?.cancel()
            enter.animateTo(0f,tween(245,easing=RidgeEase))
            close()
        }
    }
    fun springHome(){
        rebound?.cancel()
        rebound=scope.launch {
            val drop=drag
            val edge=back
            animate(1f,0f,animationSpec=spring(.79f,520f)){v,_->
                drag=drop*v
                back=edge*v
            }
        }
    }
    PredictiveBackHandler {events->
        try {
            rebound?.cancel()
            events.collect{back=it.progress}
            closing=true
        }catch(c:CancellationException){
            springHome()
            throw c
        }
    }
    fun openness()=(enter.value*(1f-back*.88f)).coerceIn(0f,1f)
    fun drop()=(drag.y/900f).coerceIn(0f,1f)
    Box(Modifier.fillMaxSize().onGloballyPositioned { shift=it.positionInRoot() }
        .semantics { paneTitle="骑行照片" }
        .drawBehind {drawRect(Color.Black,alpha=openness()*(1f-.86f*drop()))}){
        HorizontalPager(pager,modifier=Modifier.fillMaxSize(),userScrollEnabled=zoom<=1.001f && !closing){page->
            val img=rememberRideBitmap(post.photos[page],post.fileAt(page))
            val ratio=img?.let{it.width.toFloat()/it.height}?:1.37f
            Canvas(Modifier.fillMaxSize().desc("${post.title} · 第${page+1}张，可缩放或下拉关闭")
                .pointerInput(ratio){
                    awaitEachGesture{
                        val down=awaitFirstDown(false,PointerEventPass.Initial)
                        if(closing)return@awaitEachGesture
                        var pulling=false
                        var scaling=zoom>1.001f
                        val v=VelocityTracker()
                        v.addPosition(down.uptimeMillis,down.position)
                        val fitted=fitSize(ratio,size.toSize())
                        try {
                            while(true){
                                val event=awaitPointerEvent(PointerEventPass.Initial)
                                val p=event.changes.firstOrNull{it.id==down.id}?:event.changes.first()
                                if(event.changes.count{it.pressed}>1)scaling=true
                                if(scaling){
                                    if(pulling){pulling=false;springHome()}
                                    val next=(zoom*event.calculateZoom()).coerceIn(1f,4f)
                                    val focus=event.calculateCentroid(useCurrent=false)
                                    if(focus.isSpecified) {
                                        val at=focus-size.toSize().center
                                        pan=panLimit(at+(pan-at)*(next/zoom)+event.calculatePan(),fitted,size.toSize(),next)
                                    }
                                    zoom=next
                                    event.changes.forEach{it.consume()}
                                    if(event.changes.none{it.pressed})break
                                    continue
                                }
                                val delta=p.position-down.position
                                v.addPosition(p.uptimeMillis,p.position)
                                if(!pulling){
                                    if(!p.pressed || p.isConsumed || abs(delta.x)>viewConfiguration.touchSlop &&
                                        abs(delta.x)>=abs(delta.y) || delta.y< -viewConfiguration.touchSlop) break
                                    if(delta.y<viewConfiguration.touchSlop) continue
                                    pulling=true
                                    rebound?.cancel()
                                }
                                p.consume()
                                drag=Offset(delta.x*.62f,max(0f,delta.y-viewConfiguration.touchSlop))
                                if(!p.pressed){
                                    if(commitPull(drag.y/density,v.calculateVelocity().y/density))closing=true
                                    break
                                }
                            }
                        }finally{
                            if(pulling && !closing)springHome()
                        }
                    }
                }.pointerInput(ratio){
                    detectTapGestures(onDoubleTap={at->
                        val next=if(zoom>1.01f)1f else 2.4f
                        val target=panLimit((size.toSize().center-at)*(next-1f),fitSize(ratio,size.toSize()),size.toSize(),next)
                        val old=pan
                        val initial=zoom
                        rebound?.cancel()
                        rebound=scope.launch{
                            animate(0f,1f,animationSpec=tween(215,easing=RidgeEase)){p,_->
                                zoom=initial+(next-initial)*p
                                pan=lerp(old,target,p)
                            }
                        }
                    })
                }){
                val image=img?:return@Canvas
                val p=openness()
                val source=viewer.origin.translate(-shift).takeIf{!it.isEmpty}?:Rect(center,1f)
                val fit=fitSize(ratio,size)
                val dest=Rect(Offset.Zero,size)
                val end=if(zoom>1f)dest else Rect(center-fit.center,fit)
                val photo=lerp(source,end,p)
                val cropScale=max(source.width/image.width,source.height/image.height)
                val scale=cropScale+(fit.width/image.width*zoom-cropScale)*p
                val w=image.width*scale
                val h=image.height*scale
                val focus=photo.center+pan*p
                val r=24.dp.toPx()*(1f-p+drop()*p)
                val border=Path().apply{addRoundRect(RoundRect(photo,CornerRadius(r)))}
                translate(drag.x*p,drag.y*p) {
                    scale(1f-.17f*drop()*p,pivot=photo.center){
                        clipPath(border){
                            drawContext.canvas.nativeCanvas.drawBitmap(image,null,
                                RectF(focus.x-w/2,focus.y-h/2,focus.x+w/2,focus.y+h/2),pixels)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(14.dp)
            .graphicsLayer{alpha=openness()*(1f-drop())},verticalAlignment=V){
            RoundIcon(Ic.Close,"关闭大图",bg=Near){closing=true}
            Spacer(Modifier.weight(1f))
            Label("${pager.currentPage+1} / ${post.photos.size}",16,bold=true)
        }
    }
}
