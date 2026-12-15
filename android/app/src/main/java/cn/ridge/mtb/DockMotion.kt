package cn.ridge.mtb

import kotlin.math.abs
import kotlin.math.roundToInt

// Only an active gesture can override the committed screen. A cancelled page
// animation must never leave the tabs translated offscreen on a root page.
internal fun dockVisibility(depth:Int,previewDepth:Int?=null,progress:Float=0f):Float {
    val atRoot=depth==1
    val current=if(atRoot)1f else 0f
    if(previewDepth==null || (previewDepth==1)==atRoot || !progress.isFinite())return current
    val part=progress.coerceIn(0f,1f)
    return if(atRoot)1f-part else part
}

internal fun dockFinger(x:Float,width:Float,count:Int,padding:Float):Float {
    val cell=((width-2*padding)/count).coerceAtLeast(1f)
    return (x-padding)/cell-.5f
}

internal fun dockPosition(x:Float,width:Float,count:Int,padding:Float):Float =
    dockFinger(x,width,count,padding).coerceIn(0f,(count-1).toFloat())

internal fun dockSlot(x:Float,width:Float,count:Int,padding:Float) =
    dockPosition(x,width,count,padding).roundToInt()

// Continuous at the join, including the first derivative. Movement is in tab units.
internal fun elasticPosition(raw:Float,count:Int):Float {
    val nearest=raw.coerceIn(0f,(count-1).toFloat())
    val extra=raw-nearest
    return nearest+extra/(1f+abs(extra)/.23f)
}

// Keep the original grab point at first, then hand off smoothly to the finger.
// This prevents a half-tab jump when the user starts dragging near a divider.
internal fun dragPosition(start:Int,down:Float,now:Float):Float {
    val travel=abs(now-down)
    val t=(travel/1.25f).coerceAtMost(1f)
    return now+(start-down)*(1f-t*t*(3f-2f*t))
}

internal fun dockDetent(raw:Float,previous:Int,count:Int):Int {
    if(abs(raw-previous)<.555f)return previous
    return raw.roundToInt().coerceIn(0,count-1)
}

internal data class DockLens(val center:Float,val width:Float,val height:Float)

// Only the clipped second row is magnified, including adjacent icons that
// enter the lens during a drag. The visible row outside the glass is unchanged.
internal fun lensCoverage(distance:Float):Float {
    val x=((abs(distance)-.21f)/.81f).coerceIn(0f,1f)
    return 1f-x*x*(3f-2f*x)
}
internal fun lensIconScale(pressure:Float,coverage:Float=1f)=
    1f+.2f*pressure.coerceIn(0f,1f)*coverage.coerceIn(0f,1f)

internal fun lensGeometry(width:Float,height:Float,padding:Float,tabCount:Int,position:Float,
                          expansion:Float,lag:Float,vertical:Float=expansion):DockLens {
    val step=(width-padding*2)/tabCount
    val amount=expansion.coerceIn(0f,1.05f)
    val speed=abs(lag).coerceAtMost(1.15f)
    val last=(tabCount-1).toFloat()
    val edge=position-position.coerceIn(0f,last)
    val squash=(abs(edge)/.22f).coerceAtMost(1f)
    val inset=padding+step*.5f
    val distance=minOf(position,last-position).coerceIn(0f,1f)
    val relief=1f-distance*distance*(3f-2f*distance)
    // Reserve the phone's horizontal margin for the lift and for overscroll.
    val h=height*(.875f+vertical.coerceIn(0f,1.05f)*(.34375f-.043f*speed+.04f*squash))
    val growth=minOf(step*(78f/56f-1f),padding*8f)
    val span=step+amount*(growth*(1f-.25f*squash)+step*.16f*speed*(1f-.93f*relief))
    val center=inset+step*position-edge*step*.42f*squash
    // Keep a margin for the glint and the whole bar's elastic translation.
    val safe=span*.5f-padding*3.75f
    return DockLens(center.coerceIn(safe,maxOf(safe,width-safe)),span,h)
}

/** Minimum intervals avoid overlapping the motor's decay. Never queue feedback after a new touch. */
internal class DockFeedbackGate {
    private var last=-1000L
    fun accept(time:Long, interval:Long):Boolean {
        if(time-last<interval)return false
        last=time
        return true
    }
}
