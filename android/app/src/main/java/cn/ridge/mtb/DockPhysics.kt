package cn.ridge.mtb

import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.View
import android.view.HapticFeedbackConstants as Haptic
import android.os.Build
import androidx.compose.runtime.*
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs

@Stable
internal class DockSpring(initial:Float,stiffness:Float,damping:Float,threshold:Float=.0015f) {
    var value by mutableFloatStateOf(initial)
        private set
    var speed by mutableFloatStateOf(0f)
        private set
    private val animation=SpringAnimation(FloatValueHolder(initial)).apply {
        spring=SpringForce(initial).setStiffness(stiffness).setDampingRatio(damping)
        setMinimumVisibleChange(threshold)
        addUpdateListener { _,v,velocity->
            value=v
            speed=velocity
        }
    }
    fun settle(target:Float) {
        if(!ValueAnimator.areAnimatorsEnabled()){
            animation.cancel()
            value=target
            speed=0f
            return
        }
        if(!animation.isRunning){
            if(target==value)return
            animation.setStartValue(value)
            animation.setStartVelocity(0f)
        }
        animation.animateToFinalPosition(target)
    }
    fun cancel()=animation.cancel()
}

@Stable
internal class DockPhysics(initial:Int,private val view:View) {
    val x=DockSpring(initial.toFloat(),1000f,1f)
    val y=DockSpring(0f,950f,.73f,.2f)
    val lift=DockSpring(0f,1000f,1f)
    val width=DockSpring(0f,250f,.6f)
    val height=DockSpring(0f,250f,.7f)
    val panel=DockSpring(0f,390f,.91f)
    private val haptics=DockFeedbackGate()
    private var touching=false
    private var destination=initial
    private var pressedAt=0L
    private var releasedAt=0L
    private var confirm=false

    private fun signal(event:Int,interval:Long){
        if(view.isAttachedToWindow && view.hasWindowFocus() &&
            haptics.accept(SystemClock.uptimeMillis(),interval))view.performHapticFeedback(event)
    }

    fun sync(tab:Int){
        if(!touching && tab!=destination){
            destination=tab
            x.settle(tab.toFloat())
            confirm=false
        }
    }

    fun press(tab:Int, vertical:Float){
        view.removeCallbacks(land)
        touching=true
        confirm=false
        pressedAt=SystemClock.uptimeMillis()
        // On ColorOS, GESTURE_START and GESTURE_END map to the same pulse.
        signal(Haptic.CLOCK_TICK,54L)
        x.settle(tab.toFloat())
        lift.settle(1f)
        width.settle(1f)
        height.settle(1f)
        y.settle(vertical)
        panel.settle(0f)
    }

    fun detent(){
        signal(when {
            Build.VERSION.SDK_INT>=34 -> Haptic.SEGMENT_FREQUENT_TICK
            Build.VERSION.SDK_INT>=27 -> Haptic.TEXT_HANDLE_MOVE
            else -> Haptic.VIRTUAL_KEY
        },72L)
    }

    fun drag(position:Float,vertical:Float,travel:Float) {
        x.settle(position)
        y.settle(vertical)
        panel.settle(travel/(1.6f+abs(travel)))
    }

    // Delay only the contraction. The new screen and the X spring respond immediately.
    private val land=object:Runnable {
        override fun run(){
            if(touching || !view.isAttachedToWindow)return
            val now=SystemClock.uptimeMillis()
            if(ValueAnimator.areAnimatorsEnabled() && now-releasedAt<200L &&
                (now-pressedAt<82L || abs(x.value-destination)>.085f)){
                view.postOnAnimation(this)
                return
            }
            if(confirm) signal(if(Build.VERSION.SDK_INT>=30)Haptic.GESTURE_END else Haptic.VIRTUAL_KEY,64L)
            confirm=false
            lower()
        }
    }

    private fun lower(){
        lift.settle(0f)
        height.settle(0f)
        width.settle(0f)
    }

    fun release(tab:Int,dragged:Boolean,cancelled:Boolean){
        touching=false
        destination=tab
        x.settle(tab.toFloat())
        y.settle(0f)
        panel.settle(0f)
        releasedAt=SystemClock.uptimeMillis()
        confirm=!cancelled && (dragged || releasedAt-pressedAt>=150L)
        if(cancelled)lower() else land.run()
    }

    fun dispose(){
        view.removeCallbacks(land)
        x.cancel()
        y.cancel()
        lift.cancel()
        width.cancel()
        height.cancel()
        panel.cancel()
    }
}
