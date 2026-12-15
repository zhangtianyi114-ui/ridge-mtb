package cn.ridge.mtb

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// GPS coordinates can arrive in bursts. A speed computed from just the last
// two points can therefore double even when the receiver reports a steady
// speed. Use elapsed moving time, never the number of callbacks, as the weight.
internal class RideSpeed {
    private data class Step(val metres:Double,val duration:Long)
    private val steps=ArrayDeque<Step>()
    private var windowMetres=0.0
    private var windowTime=0L
    private var blockMetres=0.0
    private var blockTime=0L
    private var previousBlock:Double?=null
    private var supported:Double?=null

    fun reset(){
        steps.clear()
        windowMetres=0.0
        windowTime=0L
        blockMetres=0.0
        blockTime=0L
        previousBlock=null
        supported=null
    }

    // Return m/s for the persisted point, shared by the analysis, lap and
    // ride peak. Short accelerations must be supported by a sensor reading
    // consistent with the displacement or by several consecutive intervals.
    fun measure(distance:Double,duration:Long,sensor:Double?,noiseMetres:Double=0.0):Double {
        require(duration>0 && distance>=0)
        windowMetres+=distance
        windowTime+=duration
        // Two independent windows must corroborate a higher position-based
        // pace. One early timestamp used to set a permanent maximum at launch.
        blockMetres+=distance
        blockTime+=duration
        if(blockTime>=4000L){
            val pace=blockMetres*1000/blockTime
            supported=previousBlock?.takeIf{abs(it-pace)<=max(.15,pace*.04)}?.let{min(it,pace)}
            previousBlock=pace
            blockTime=0L
            blockMetres=0.0
        }
        steps.addLast(Step(distance,duration))
        while(windowTime-steps.first().duration>=4000L){
            val removed=steps.removeFirst()
            windowTime-=removed.duration
            windowMetres-=removed.metres
        }
        val rolling=windowMetres*1000/windowTime
        val measured=distance*1000/duration
        val consistent=sensor?.takeIf{ it<=measured+max(.75,measured*.2) }
        if(consistent==null){
            // For zigzagging, velocity-free fixes either endpoint can be off
            // by the reported horizontal error. Accept the full pace when
            // two independent blocks corroborate it. Keep real turns in GPS.
            val confidence=if(noiseMetres>0)windowMetres/(windowMetres+2*noiseMetres) else 1.0
            return max(rolling*confidence,min(rolling,supported?:0.0))
        }
        // A credible receiver reading can capture a short sprint even before
        // the window fills. A persistently low reading must yield to the track.
        val blended=consistent+.1*(rolling-consistent).coerceAtLeast(0.0)
        return max(blended,min(rolling,supported?:0.0))
    }
}
