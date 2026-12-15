@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)

package cn.ridge.mtb

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.layout.ContentScale
import androidx.activity.compose.PredictiveBackHandler
import kotlinx.coroutines.*

internal val LocalPhotoMotion=staticCompositionLocalOf<SharedTransitionScope?>{null}
internal val LocalPageMotion=staticCompositionLocalOf<AnimatedVisibilityScope?>{null}

internal typealias Stage = Pair<String,Int>

// A short acceleration and a longer deceleration with no vertical dip.
internal val PageEase=CubicBezierEasing(.27f,.08f,.29f,1f)
private val PageReturn=CubicBezierEasing(.26f,.08f,.32f,1f)

internal fun AnimatedContentTransitionScope<Stage>.pageMotion(initialDepth:Int):ContentTransform {
    val push=targetState.second>initialState.second
    val pop=targetState.second<initialState.second
    val front=(if(push)targetState.first else initialState.first).substringBefore('/')
    // Keep the depth order also when popping twice in quick succession or when
    // the Activity was restored directly into a nested detail screen.
    fun stack(enter:EnterTransition,leave:ExitTransition) =
        (enter togetherWith leave).apply {
            targetContentZIndex=(targetState.second-initialDepth).toFloat()
        }.using(null)

    if(initialState.first=="live" && targetState.first.startsWith("ride/")){
        return stack(fadeIn(tween(165)),fadeOut(tween(125)))
    }
    val sharedDuration=when(front){
        "post"->275
        "trail","live","map"->330
        else->0
    }
    if(sharedDuration>0){
        // The photograph, route outline and mini recorder have their own
        // bounds animations. Keep their source and destination anchors still.
        val enter=if(push)fadeIn(tween(sharedDuration-45,easing=PageEase)) else fadeIn(tween(125))
        val exit=if(push)fadeOut(tween(135,sharedDuration-135)) else fadeOut(tween(sharedDuration-50,easing=PageReturn))
        return stack(enter,exit)
    }
    if(!push && !pop)return stack(fadeIn(tween(180)),fadeOut(tween(150)))

    val duration=if(push)305 else 270
    val easing=if(push)PageEase else PageReturn
    if(front in setOf("write","compose","editProfile")) {
        // The editor is a task that can be cancelled, presented as a sheet.
        return if(push)stack(slideInVertically(tween(duration,easing=easing)){it},
            fadeOut(tween(duration,easing=easing),targetAlpha=.62f))
        else stack(fadeIn(tween(duration,easing=easing),initialAlpha=.62f),
            slideOutVertically(tween(duration,easing=easing)){it})
    }
    // Opaque foreground and a subtle parallax on the previous page. The same
    // time base drives the edge and backdrop in both directions.
    return if(push)stack(
        slideInHorizontally(tween(duration,easing=easing)){it},
        slideOutHorizontally(tween(duration,easing=easing)){-it/6}
    ) else stack(
        slideInHorizontally(tween(duration,easing=easing)){-it/6},
        slideOutHorizontally(tween(duration,easing=easing)){it}
    )
}

@Composable
internal fun Modifier.sharedRidePhoto(postId:String):Modifier {
    val scene=LocalPhotoMotion.current?:return this
    val page=LocalPageMotion.current?:return this
    return with(scene) {
        sharedElement(rememberSharedContentState("post-photo/$postId"),page,
            boundsTransform={_,_->tween(275,easing=RidgeEase)})
    }
}

internal val RidgeEase=CubicBezierEasing(.24f,.74f,.21f,1f)

@Composable
internal fun Modifier.ridgeElement(id:String,duration:Int=330,order:Float=1f):Modifier {
    val scene=LocalPhotoMotion.current?:return this
    val page=LocalPageMotion.current?:return this
    return with(scene) {
        sharedElement(rememberSharedContentState(id),page,
            boundsTransform={_,_->tween(duration,easing=RidgeEase)},zIndexInOverlay=order)
    }
}

@Composable
internal fun Modifier.ridePanel():Modifier {
    val scene=LocalPhotoMotion.current?:return this
    val page=LocalPageMotion.current?:return this
    return with(scene) {
        sharedBounds(rememberSharedContentState("ride-shell"),page,
            enter=fadeIn(tween(220,65)),exit=fadeOut(tween(130)),
            boundsTransform={_,_->tween(330,easing=RidgeEase)},
            resizeMode=SharedTransitionScope.ResizeMode.ScaleToBounds(ContentScale.FillWidth,Alignment.TopCenter))
    }
}

// The programmatic, vertical drag and predictive back paths share a timeline.
// A preview must never mutate the navigator or clear its saveable state.
@Stable
internal class PageScrubber(
    val state:SeekableTransitionState<Stage>,private val nav:Navigator,
    private val scope:CoroutineScope
) {
    private var pending:Job?=null
    private var source:Stage?=null
    private var destination:Stage?=null
    private var opening=false
    var dockPreview by mutableStateOf<Float?>(null)
        private set

    private fun schedule(work:suspend ()->Unit) {
        pending?.cancel()
        pending=scope.launch { work() }
    }
    fun show(stage:Stage) {
        source=null
        dockPreview=null
        schedule { state.animateTo(stage) }
    }
    fun preview(p:Float,openRide:Boolean=false) {
        val from=nav.stage
        val to=if(openRide)"live" to (nav.depth+1) else nav.previousStage?:return
        source=from
        destination=to
        opening=openRide
        dockPreview=dockVisibility(from.second,to.second,p)
        schedule { state.seekTo(p.coerceIn(0f,.98f),to) }
    }
    fun finish(accepted:Boolean) {
        dockPreview=null
        val from=source?:return
        val to=destination?:return
        source=null
        if(nav.stage!=from)return
        if(accepted) {
            pending?.cancel()
            if(opening)nav.ride() else nav.back()
        }else schedule {
            val progress=state.fraction
            if(state.currentState==from && state.targetState==to && progress>0f) {
                var start=0L
                var fraction:Float
                do {
                    val now=withFrameNanos{it}
                    if(start==0L)start=now
                    fraction=((now-start)/165_000_000f).coerceIn(0f,1f)
                    state.seekTo(progress*(1f-LinearOutSlowInEasing.transform(fraction)),to)
                }while(fraction<1f)
            }
            state.snapTo(from)
        }
    }
}
internal val LocalScrub=staticCompositionLocalOf<PageScrubber>{error("Missing navigation host")}

@Composable
internal fun RidgeBackPreview(nav:Navigator,stage:Stage,scrub:PageScrubber){
    // Live recording owns its lock and the editor guards unsaved changes.
    val guarded=stage.first.substringBefore('/') in setOf("live","write","compose","editProfile","gear","welcome","tracks")
    PredictiveBackHandler(enabled=stage.second>1 && !guarded && nav.viewer==null){events->
        var moved=false
        try {
            events.collect{
                if(nav.stage==stage && it.progress>0f){
                    moved=true
                    scrub.preview(it.progress)
                }
            }
            if(nav.stage==stage) {
                if(moved)scrub.finish(true) else nav.back()
            }
        }catch(cancel:CancellationException){
            scrub.finish(false)
            throw cancel
        }
    }
}
