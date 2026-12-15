package cn.ridge.mtb

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Positions are in viewport widths. Usually there are two complete, adjacent
 * layers. After a third tap a page can be visible through just part of a layer.
 * Remember its exact interval so retargeting never changes a pixel on that frame.
 */
internal data class TabSlice(val page:Tab, val x:Float, val left:Float, val right:Float)

internal class TabFrame(
    val target:Tab,
    val slices:List<TabSlice> = listOf(TabSlice(target,0f,0f,1f)),
    val velocity:Float = 0f // velocity of target content, in widths/second
) {
    fun find(tab:Tab) = slices.firstOrNull { it.page==tab }

    fun placement(tab:Tab):TabSlice {
        find(tab)?.let { return it }
        val edge=if(tab.ordinal>target.ordinal)1f else 0f
        return TabSlice(tab,edge*2f-1f,edge,edge)
    }

    // The visible intervals tile the viewport. Move all the pixels on each
    // side as one strip, clipping only when an interrupted slide needs it.
    fun move(to:TabSlice, fraction:Float, speed:Float):TabFrame {
        if(fraction>=1f)return TabFrame(to.page)
        val p=fraction.coerceAtLeast(0f)
        val incoming=TabSlice(to.page,to.x*(1f-p),to.left*(1f-p),to.right+(1f-to.right)*p)
        val layers=buildList {
            for(s in slices) {
                if(s.page==to.page)continue
                val dx=if(s.right<=to.left+.000001f)-to.left*p else (1f-to.right)*p
                val left=maxOf(s.left+dx,0f)
                val right=minOf(s.right+dx,1f)
                if(right>left)add(s.copy(x=s.x+dx,left=left,right=right))
            }
            if(incoming.right>incoming.left)add(incoming)
        }
        return TabFrame(to.page,layers,speed)
    }
}

private const val RAMP_IN=.20f
private const val RAMP_OUT=.34f
private fun smooth(t:Float)=t*t*(3f-2f*t)
private fun area(t:Float)=t*t*t*(1f-.5f*t)

/**
 * Integrate a smooth acceleration, a constant-velocity middle and a soft stop.
 * Repeated taps in the same direction keep speed. On reversal spend at most
 * 32 ms braking along the old path before accelerating in the new direction.
 */
internal class TabSlide(private val from:TabFrame, target:Tab) {
    private val old=from.placement(from.target)
    private val brakeMs=if(from.velocity*from.placement(target).x>0f && abs(old.x)>.0001f)
        minOf(32f,2000f*abs(old.x/from.velocity)) else 0f
    private fun coast(t:Float):TabFrame {
        if(brakeMs==0f)return from
        val delta=abs(from.velocity/old.x)*brakeMs*.001f*(t-area(t))
        return from.move(old,delta,from.velocity*(1f-smooth(t)))
    }

    private val start=coast(1f)
    private val to=start.placement(target)
    private val distance=max(to.left,1f-to.right)
    private val movingMs=if(distance<.00001f)0f else 96f+184f*distance
    private val carry=if(abs(to.x)>.0001f)(-start.velocity/to.x*movingMs*.001f).coerceIn(0f,2f) else 0f
    private val cruise=(1f-carry*RAMP_IN*.5f)/(1f-(RAMP_IN+RAMP_OUT)*.5f)
    val durationMillis=(brakeMs+movingMs).roundToInt()

    fun at(timeMs:Float):TabFrame {
        if(timeMs<=0f)return from
        if(timeMs>=durationMillis || movingMs==0f)return TabFrame(to.page)
        if(timeMs<brakeMs)return coast(timeMs/brakeMs)
        val t=((timeMs-brakeMs)/movingMs).coerceIn(0f,1f)
        val position:Float
        val speed:Float
        when{
            t<RAMP_IN -> {
                val u=t/RAMP_IN
                position=carry*t+(cruise-carry)*RAMP_IN*area(u)
                speed=carry+(cruise-carry)*smooth(u)
            }
            t>1f-RAMP_OUT -> {
                val u=(1f-t)/RAMP_OUT
                position=1f-cruise*RAMP_OUT*area(u)
                speed=cruise*smooth(u)
            }
            else -> {
                position=cruise*t-(cruise-carry)*RAMP_IN*.5f
                speed=cruise
            }
        }
        return start.move(to,position,-to.x*speed*1000f/movingMs)
    }
}
