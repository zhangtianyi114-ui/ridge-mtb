package cn.ridge.mtb

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

private val WeatherReturn=CubicBezierEasing(.25f,.04f,.28f,1f)
internal val LocalWeatherMotion=compositionLocalOf{true}

// Weather is an overlay on the already measured trail. Keep the two render
// layers at their final sizes during a gesture. No new route or map is composed on back.
@Stable
internal class WeatherMotion(private val scope:CoroutineScope,initiallyOpen:Boolean,private val closed:()->Unit){
    var progress by mutableFloatStateOf(if(initiallyOpen)1f else 0f)
        private set
    private var animation:Job?=null
    private var closing=false
    val atRest by derivedStateOf{progress==1f}
    fun seek(distance:Float){
        if(closing)return
        animation?.cancel()
        progress=1f-distance.coerceIn(0f,.96f)
    }
    fun settle(close:Boolean){
        if(closing)return
        closing=close
        animation?.cancel()
        animation=scope.launch {
            val target=if(close)0f else 1f
            val remaining=kotlin.math.abs(target-progress)
            val time=(55f+(if(close)190f else 230f)*remaining).toInt()
            animate(progress,target,animationSpec=tween(time,easing=if(close)WeatherReturn else PageEase)){v,_->progress=v}
            progress=target
            if(close)closed()
            closing=false
        }
    }
}

@Composable
internal fun WeatherOverlay(initial:Forecast,open:Boolean,onClose:()->Unit){
    val scope=rememberCoroutineScope()
    val close by rememberUpdatedState(onClose)
    val state=remember(initial){WeatherMotion(scope,open){close()}}
    var prepared by remember(initial){mutableStateOf(open)}
    LaunchedEffect(open,initial){
        if(open){
            prepared=true
            if(state.progress<1f)state.settle(false)
        }else if(!prepared){
            // Prepare the static forecast once, after the trail transition.
            delay(680)
            prepared=true
        }
    }
    if(!prepared && !open)return
    val hidden=if(open)Modifier else Modifier.clearAndSetSemantics{}
    if(open)Box(Modifier.fillMaxSize().pointerInput(Unit){ awaitPointerEventScope { while(true) awaitPointerEvent() } })
    Box(Modifier.fillMaxSize().then(hidden).graphicsLayer{
        val p=state.progress
        // The page is opaque. Sliding its single layer avoids an extra
        // full-screen alpha buffer and rebuilding a rounded clip every frame.
        translationY=if(open)(1f-p)*size.height else size.height
    }){
        WeatherPage(initial,open,state)
    }
}

@Composable
internal fun WeatherBack(active:Boolean,motion:WeatherMotion) {
    PredictiveBackHandler(enabled=active) { events->
        try{
            events.collect{motion.seek(it.progress*.86f)}
            motion.settle(true)
        }catch(cancel:CancellationException){
            motion.settle(false)
            throw cancel
        }
    }
}
