package cn.ridge.mtb

import java.util.Random
import kotlin.math.min
import org.junit.Assert.*
import org.junit.Test

class RideAccuracyTest {
    @Test fun lateGpsThenTwoStepsAtOncePreservesTheMeasuredEnd(){
        val m=Meter(Ride(11),0)
        for(i in 0..57)m.accept(fix(i*1070L,i*8.0,7.408))
        val start=57*1070L
        assertNotNull(m.accept(fix(start+2019,464.0,7.408)))
        assertNull(m.accept(fix(start+2140,472.0,7.408)))
        val end=fix(start+3210,480.0,7.408)
        assertNotNull(m.acceptAtPause(end,start+3250))
        val ride=m.snapshot(start+3250)
        assertEquals(480.0,ride.distance,.01)
        assertTrue(ride.topKph<28)
    }

    @Test fun lateFixDoesNotExcuseALateralJumpOrAnUnverifiedBurst(){
        for(i in 0..3){
            val m=Meter(Ride(12),0)
            for(j in 0..6)m.accept(fix(j*1070L,j*8.0,7.408))
            m.accept(fix(8439,56.0,7.408))
            val bad=when(i){
                0->fix(9630,56.0,7.408,y=16.0)
                1->fix(9630,72.0,7.408).copy(speedErrorMps=1.3)
                2->fix(9630,72.0,5.6)
                else->fix(9630,77.0,7.408)
            }
            assertNull("case $i",m.acceptAtPause(bad,9660))
            assertEquals(56.0,m.snapshot(9660).distance,.01)
        }
    }
    private fun fix(time:Long,x:Double,speed:Double?,height:Double?=null,y:Double=0.0)=
        Fix(y/111195.0,x/111195.0,height,4f,time,time,speed,speedErrorMps=speed?.let{.25})

    @Test fun pendingGpsAtPauseIsCountedOnceBeforeTheTimerStops(){
        val m=Meter(Ride(1),0)
        for(i in 0..59)m.accept(fix(i*1070L,i*8.0,7.408))
        val endpoint=fix(64200,480.0,7.408)
        assertNotNull(m.acceptAtPause(endpoint,64230))
        assertNull(m.acceptAtPause(endpoint,64230))
        m.pause(64230)
        assertEquals(480.0,m.snapshot(68000).distance,.01)
        assertEquals(64230L,m.snapshot(68000).durationMs)
        assertNull(m.acceptAtPause(fix(65270,488.0,7.408),65300))
        m.resume(66000)
        assertNull(m.acceptAtPause(fix(66200,496.0,7.408),66250))
    }

    @Test fun pauseDoesNotImportAnUnrelatedOrUnreliablePosition(){
        val m=Meter(Ride(2),0)
        assertNull(m.acceptAtPause(fix(0,0.0,8.0),50))
        for(i in 0..5)m.accept(fix(i*1000L,i*8.0,8.0))
        val endpoint=fix(6000,48.0,8.0)
        assertNull(m.acceptAtPause(endpoint,5999))
        assertNull(m.acceptAtPause(endpoint,7501))
        assertNull(m.acceptAtPause(endpoint.copy(accuracy=51f),6000))
        assertNull(m.acceptAtPause(endpoint.copy(startSegment=true),6000))
        assertNull(m.acceptAtPause(fix(6000,120.0,8.0),6010))
        assertNull(m.acceptAtPause(fix(11500,92.0,8.0),11600))
        assertEquals(40.0,m.snapshot(11600).distance,.01)
    }

    @Test fun shortStartIntervalsDoNotSetAPermanentPeak(){
        val m=Meter(Ride(1),0)
        val times=listOf(0L,1001,1751,2501,3481,4423,5491)
        val recorded=(-6..60).mapNotNull { i->
            val t=6000+(if(i<0)i*1000L else times.getOrNull(i)?:5491L+(i-6)*1070L)
            m.accept(fix(t,8.0*i.coerceAtLeast(0),if(i<=0)0.0 else 7.408))
        }
        m.pause(69271)
        val r=m.snapshot(69271)
        assertEquals(480.0,r.distance,.01)
        assertTrue(r.topKph>=r.movingAvg)
        assertTrue("peak ${r.topKph}",r.topKph<28)
        assertEquals(r.topKph,rideSeries(r,recorded).maxOf{it.kph},.01)
    }

    @Test fun corroboratedSprintCountsEvenWithAShortDuration(){
        val m=Meter(Ride(2),0)
        for(i in 0..10)m.accept(fix(1000L*i,5.0*i,5.0))
        m.accept(fix(11000,60.0,10.0))
        m.accept(fix(12000,70.0,10.0))
        m.accept(fix(13000,75.0,5.0))
        val r=m.snapshot(13000)
        assertEquals(36.0,r.topKph,.01)
        assertEquals(75.0,r.distance,.01)
    }

    @Test fun irregularCadenceKeepsTheFinishAndDoesNotCountATransferAsADescent(){
        for(seed in 0..99){
            val random=Random(seed.toLong())
            val initial=Ride(3,setup=RideSetup(RideMode.DH))
            val m=Meter(initial,0)
            val counter=LapCounter(initial)
            for(i in -6..60){
                val t=when{
                    i<=0->(i+6)*1000L
                    i==60->70200L
                    else->6000L+1070*i+random.nextInt(581)-290
                }
                val h=when{
                    i<=0->600.0
                    i<=20->600.0-i
                    i<=40->580.0+i-20
                    else->600.0-i+40
                }
                val saved=m.accept(fix(t,8.0*i.coerceAtLeast(0),if(i<=0)0.0 else 7.408,h))
                counter.advance(m.snapshot(t),saved)
            }
            m.pause(70200)
            counter.pause()
            val r=counter.finished(m.snapshot(70200))
            assertEquals("seed=$seed",480.0,r.distance,.01)
            assertEquals(2,r.laps.size)
            assertEquals(40.0,r.descent,2.01)
            assertEquals(20.0,r.ascent,2.01)
            assertTrue("seed=$seed peak=${r.topKph}",r.topKph in r.movingAvg..29.0)
        }
    }

    @Test fun offAxisJumpCannotUseTheStraightLineAllowance(){
        for(offset in listOf(-10.0,10.0)){
            val m=Meter(Ride(4),0)
            for(i in 0..6)m.accept(fix(i*1000L,i*8.0,8.0))
            assertNull(m.accept(fix(7000,48.0,8.0,y=offset)))
            assertEquals(48.0,m.snapshot(7000).distance,.01)
        }
    }

    @Test fun noisyOneMinuteStopIsNotChargedToTheRestart(){
        for(sensor in listOf(true,false))for(seed in listOf(7L,50L,63L,83L)){
            val m=Meter(Ride(5),0)
            val random=Random(seed)
            val track=(0..660).mapNotNull{i->
                val sec=i-(i-120).coerceIn(0,60)
                val speed=if(i in 121..180)0.0 else 4.0
                val x=sec*4+random.nextGaussian()*4/1.51
                val y=random.nextGaussian()*4/1.51
                m.accept(fix(i*1000L,x,if(sensor)speed else null,y=y))
            }
            val r=m.snapshot(660000)
            assertEquals(2400.0,r.distance,75.0)
            assertEquals(r.distance,TrackGeometry(track).meters,.01)
            assertTrue("seed=$seed, moving=${r.movingMs}",r.movingMs in 580000L..606000L)
            assertTrue(r.topKph<26.0)
        }
    }

    @Test fun noisyFlatGroundCannotAccumulateAHundredMetresOfClimbing(){
        val rides=(0..19).map{seed->
            val m=Meter(Ride(6),0)
            val random=Random(seed.toLong())
            for(i in 0..600)m.accept(fix(i*1000L,i*5.0,5.0,170+random.nextGaussian()*2))
            m.snapshot(600000)
        }
        assertTrue(rides.map{it.ascent}.average()<10.0)
        assertTrue(rides.map{it.descent}.average()<10.0)
    }

    @Test fun aRealHillRemainsVisibleWithVerticalScatter(){
        val rides=(0..19).map{seed->
            val m=Meter(Ride(7),0)
            val random=Random(seed.toLong())
            for(i in 0..200){
                val h=170+min(i,200-i)*.5+random.nextGaussian()*1.2
                m.accept(fix(i*1000L,i*5.0,5.0,h))
            }
            m.snapshot(200000)
        }
        assertEquals(50.0,rides.map{it.ascent}.average(),5.0)
        assertEquals(50.0,rides.map{it.descent}.average(),5.0)
    }
}
