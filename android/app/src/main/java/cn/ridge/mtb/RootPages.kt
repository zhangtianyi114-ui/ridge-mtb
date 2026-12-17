package cn.ridge.mtb

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

private data class SliceClip(val start:Float,val end:Float):Shape {
    override fun createOutline(size:Size,layoutDirection:LayoutDirection,density:Density) =
        Outline.Rectangle(Rect(start,0f,end,size.height))
}

/**
 * The common case is two opaque layers sliding together. Only an interruption
 * involving a third page needs a partial clip. Snap both sides of the seam to
 * the same physical pixel to avoid a hairline over bright photos.
 */
private fun GraphicsLayerScope.placeSlice(slice:TabSlice?) {
    if(slice==null){
        translationX=size.width
        alpha=0f
        return
    }
    alpha=1f
    val x=(slice.x*size.width).roundToInt().toFloat()
    translationX=x
    val l=(slice.left*size.width).roundToInt()-x
    val r=(slice.right*size.width).roundToInt()-x
    clip=(slice.left>0f && l>0f) || (slice.right<1f && r<size.width)
    if(clip)shape=SliceClip(l,r)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun RootPages(nav:Navigator,states:SaveableStateHolder,dock:DockLayout,recording:Boolean) {
    val frame=remember(nav){mutableStateOf(TabFrame(nav.tab))}
    val mounted=remember(nav){mutableStateListOf(nav.tab)}
    // Precompose only after settling, one tab at a time. Live maps and the GPS
    // service belong to detail screens and are never created by this warm-up.
    LaunchedEffect(nav){
        snapshotFlow { nav.tab to nav.atRoot }.collectLatest { (tab,root) ->
            if(!root){
                frame.value=TabFrame(tab)
                return@collectLatest
            }
            if(tab !in mounted)mounted.add(tab)
            val current=frame.value
            if(current.target!=tab || current.slices.size!=1){
                val slide=TabSlide(current,tab)
                val duration=slide.durationMillis
                if(duration>0)animate(0f,duration.toFloat(),animationSpec=tween(duration,easing=LinearEasing)){ms,_->
                    frame.value=slide.at(ms)
                }
                frame.value=TabFrame(tab)
            }
            delay(320)
            for(page in Tab.entries.sortedBy { kotlin.math.abs(it.ordinal-tab.ordinal) }){
                if(page !in mounted){
                    mounted.add(page)
                    delay(155)
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().padding(bottom=dock.reserved).clipToBounds()){
        for(page in mounted)key(page){
            val clearance=dock.clearance(recording && page!=Tab.Start)
            Box(Modifier.fillMaxSize().graphicsLayer { placeSlice(frame.value.find(page)) }
                .semantics { if(nav.tab!=page)invisibleToUser() }
                .pointerInput(nav,page){
                    awaitPointerEventScope {
                        while(true){
                            val event=awaitPointerEvent(PointerEventPass.Initial)
                            if(nav.tab!=page || !nav.atRoot)event.changes.forEach{it.consume()}
                        }
                    }
                }.background(Base)) {
                CompositionLocalProvider(LocalDockSpace provides clearance){
                    states.SaveableStateProvider(page.name) { Page(page.name) }
                }
            }
        }
    }
}
