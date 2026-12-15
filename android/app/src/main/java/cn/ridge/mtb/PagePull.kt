package cn.ridge.mtb

import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal fun commitPull(distance:Float,velocity:Float)=
    distance>18f && (velocity>790f || distance>=92f && velocity> -310f)

@Composable
internal fun Modifier.pagePull(up:Boolean=false,enabled:()->Boolean):Modifier {
    val scrub=LocalScrub.current
    return verticalPull(up,enabled,{scrub.preview(it,up)},scrub::finish)
}

@Composable
internal fun Modifier.verticalPull(up:Boolean=false,enabled:()->Boolean,
                                  progress:(Float)->Unit,finish:(Boolean)->Unit):Modifier {
    val allowed by rememberUpdatedState(enabled)
    val update by rememberUpdatedState(progress)
    val complete by rememberUpdatedState(finish)
    return pointerInput(up){
        val sign=if(up)-1f else 1f
        awaitEachGesture {
            val down=awaitFirstDown(false,PointerEventPass.Initial)
            if(!allowed())return@awaitEachGesture
            val v=VelocityTracker()
            v.addPosition(down.uptimeMillis,down.position)
            var active=false
            var accepted=false
            try{
                while(true) {
                    val e=awaitPointerEvent(PointerEventPass.Initial)
                    val p=e.changes.singleOrNull()?:break
                    if(p.id!=down.id || p.isConsumed || !allowed())break
                    val delta=p.position-down.position
                    val y=delta.y*sign
                    v.addPosition(p.uptimeMillis,p.position)
                    if(!active){
                        if(abs(delta.x)>viewConfiguration.touchSlop && abs(delta.x)>=abs(y) ||
                            y< -viewConfiguration.touchSlop || !p.pressed) break
                        if(y<viewConfiguration.touchSlop)continue
                        active=true
                    }
                    p.consume()
                    val distance=(y-viewConfiguration.touchSlop).coerceAtLeast(0f)/density
                    if(!p.pressed){
                        accepted=commitPull(distance,v.calculateVelocity().y*sign/density)
                        break
                    }
                    update((distance/450f).coerceAtMost(.68f))
                }
            }finally{
                if(active)complete(accepted)
            }
        }
    }
}
