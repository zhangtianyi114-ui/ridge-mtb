package cn.ridge.mtb

import android.animation.ValueAnimator
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.*

private const val REST_ANGLE=-1.5707964f

internal fun dockLightDirection(x:Float,y:Float,rotation:Int):Float {
    if(x*x+y*y<1f)return REST_ANGLE
    val step=PI.toFloat()/60
    val screenAngle=atan2(-y,x)+rotation*PI.toFloat()/2f
    return (screenAngle/step).roundToInt()*step
}

// No sensor work off screen, in high contrast, or while system animations are disabled.
@Composable
internal fun rememberDockLight(enabled:Boolean):State<Float> {
    val view=LocalView.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val light=remember(enabled){mutableFloatStateOf(REST_ANGLE)}
    DisposableEffect(enabled,view,lifecycle) {
        if(!enabled || !ValueAnimator.areAnimatorsEnabled())return@DisposableEffect onDispose{}
        val manager=view.context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor=manager?.getDefaultSensor(Sensor.TYPE_GRAVITY)?:return@DisposableEffect onDispose{}
        val listener=object:SensorEventListener {
            override fun onAccuracyChanged(sensor:Sensor?,accuracy:Int)=Unit
            override fun onSensorChanged(event:SensorEvent){
                val rotation=view.display?.rotation?:Surface.ROTATION_0
                light.floatValue=dockLightDirection(event.values[0],event.values[1],rotation)
            }
        }
        val observer=LifecycleEventObserver{_,event->
            when(event){
                Lifecycle.Event.ON_RESUME -> manager.registerListener(listener,sensor,SensorManager.SENSOR_DELAY_UI)
                Lifecycle.Event.ON_PAUSE -> manager.unregisterListener(listener)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose{
            manager.unregisterListener(listener)
            lifecycle.removeObserver(observer)
        }
    }
    return light
}

internal fun DrawScope.drawGlassRim(rect:RoundRect, angle:Float, strength:Float, lens:Boolean){
    if(strength<.008f)return
    val r=rect.height*.5f
    val arc=rect.width*.5f-r
    val axis=Offset(cos(angle),sin(angle))
    val line=1.dp.toPx()
    fun stroke(brush:Brush, width:Float, alpha:Float){
        val d=width*.5f
        drawRoundRect(brush,Offset(rect.left+d,rect.top+d),
            Size(rect.width-width,rect.height-width),CornerRadius(r-d),alpha*strength,style=Stroke(width))
    }
    stroke(SolidColor(Color.White),line,.115f)
    val spread=if(lens)r*1.68f else r*2.9f
    for(side in 0..1) {
        val sign=if(side==0)1f else -1f
        val spot=rect.center+(axis*r+Offset(arc*axis.x,0f))*sign
        val sheen=Brush.radialGradient(listOf(Color.White,Color.White.copy(.53f),Color.Transparent),spot,spread)
        val peak=if(side==0).86f else .62f
        stroke(sheen,line*3.4f,peak*.074f)
        stroke(sheen,line*2.1f,peak*.16f)
        stroke(sheen,line,peak*.83f)
    }
}

