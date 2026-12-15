package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class ElevationGainTest {
    private fun fix(t:Int, x:Double, height:Double?, speed:Double=5.0, accuracy:Float=4f)=
        Fix(0.0,x/111195.0,height,accuracy,t*1000L,t*1000L,speed,speedErrorMps=.25)

    @Test fun standingAtTheTrailheadKeepsAConfirmedBaselineWithoutCountingDrift(){
        for(sign in listOf(1,-1)){
            val meter=Meter(Ride(1),0)
            for(t in 0..18)meter.accept(fix(t,0.0,63.0+sin(t.toDouble()),0.0))
            assertEquals(1,meter.snapshot(18000).fixes)
            // First and final samples each cover 15 m while normal steps cover 5 m.
            for(t in 3..37)meter.accept(fix(t+18,t*5.0,63.0+sign*t*.5))
            meter.accept(fix(58,200.0,63.0+sign*20.0))
            val result=meter.snapshot(58000)
            assertEquals(200.0,result.distance,.01)
            assertEquals(20.0,result.ascent+result.descent,.01)
            assertEquals(40000L,result.movingMs)
        }
    }

    @Test fun missingHeightsWhileStationaryCannotBridgeABaselineChange(){
        val meter=Meter(Ride(2),0)
        meter.accept(fix(0,0.0,30.0,0.0))
        for(t in 1..15)meter.accept(fix(t,0.0,null,0.0))
        for(t in 1..20)meter.accept(fix(15+t,t*5.0,36.0))
        assertEquals(0.0,meter.snapshot(35000).ascent,.01)
    }

    @Test fun steadyGradesKeepEachEndpointAndExcludeThePause(){
        for(direction in listOf(1,-1)){
            val meter=Meter(Ride(1),0)
            for(i in 0..40)meter.accept(fix(i,i*5.0,300.0+direction*i*.5))
            meter.pause(41000)
            val paused=meter.snapshot(60000)
            assertEquals(20.0,paused.ascent+paused.descent,.01)
            meter.resume(70000)
            for(i in 0..20)meter.accept(fix(70+i,350+i*5.0,300.0+direction*(35.0+i*.5)))
            val ride=meter.snapshot(90000)
            assertEquals(300.0,ride.distance,.01)
            assertEquals(if(direction>0)30.0 else 0.0,ride.ascent,.01)
            assertEquals(if(direction<0)30.0 else 0.0,ride.descent,.01)
        }
    }

    @Test fun sparseSlowClimbFollowsTheLastRecordedElevation(){
        val meter=Meter(Ride(1),0)
        val track=(0..210).mapNotNull{ i->
            meter.accept(fix(i,i*.4,120.0+i*.08,.4,10f))
        }
        val ride=meter.snapshot(210000)
        assertTrue(ride.distance>70.0)
        assertEquals(track.last().altitude!!-120.0,ride.ascent,.05)
        assertEquals(0.0,ride.descent,.01)
    }

    @Test fun outAndBackDoesNotDoubleCountTheCrestOrAddAReverseSpike(){
        val meter=Meter(Ride(1),0)
        for(i in 0..80){
            val n=min(i,80-i)
            meter.accept(fix(i,n*5.0,220+n*.5))
            if(i<=45)assertEquals(0.0,meter.snapshot(i*1000L).descent,.01)
        }
        val ride=meter.snapshot(80000)
        assertEquals(20.0,ride.ascent,.01)
        assertEquals(20.0,ride.descent,.01)
    }

    @Test fun flatNoiseAndSingleSpikesNeverBecomeHills(){
        val meter=Meter(Ride(1),0)
        for(i in 0..200){
            val h=when(i){
                20->179.0
                62->330.0
                180,200->206.0
                else->200.0+sin(i*.7)*1.8
            }
            meter.accept(fix(i,i*5.0,h))
        }
        val ride=meter.snapshot(200000)
        assertEquals(0.0,ride.ascent,.01)
        assertEquals(0.0,ride.descent,.01)
    }

    @Test fun anUnconfirmedLastSampleDoesNotInflateARealClimb(){
        val meter=Meter(Ride(1),0)
        for(i in 0..40)meter.accept(fix(i,i*5.0,180+i*.5))
        meter.accept(fix(41,205.0,207.0))
        assertEquals(20.0,meter.snapshot(41000).ascent,.51)
        for(i in 42..70)meter.accept(fix(i,i*5.0,200.0))
        val ride=meter.snapshot(70000)
        assertEquals(20.0,ride.ascent,.51)
        assertEquals(0.0,ride.descent,.01)
    }
}
