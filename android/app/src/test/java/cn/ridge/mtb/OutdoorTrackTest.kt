package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter
import kotlin.math.*

class OutdoorTrackTest {
    private fun point(t:Int,x:Double,y:Double=0.0,h:Double?=null,speed:Double?=null,
                      error:Double?=.25,accuracy:Float=4f)=
        Fix(y/111195.0,x/111195.0,h,accuracy,1700000000000L+t*1000L,t*1000L,speed,speedErrorMps=error)

    @Test fun stillDriftAndLongIdleJumpNeverAddDistance(){
        val m=Meter(Ride(1L),0)
        m.accept(point(0,0.0,speed=0.0))
        for(t in 1..120)assertNull(m.accept(point(t,6*sin(t*.3),5*cos(t*.4),speed=.1,accuracy=8f)))
        assertNull(m.accept(point(121,320.0,speed=1.0)))
        val ride=m.snapshot(121000L)
        assertEquals(0.0,ride.distance,0.0)
        assertEquals(0L,ride.movingMs)
        assertEquals(0.0,ride.topKph,0.0)
        assertEquals(120000L,m.lastGood!!.monoMs)
    }

    @Test fun slowClimbKeepsDistanceAndGain(){
        val m=Meter(Ride(1),0)
        for(i in 0..200)m.accept(point(i,i*.9,h=200+i*.18,speed=.9))
        val r=m.snapshot(200000L)
        assertEquals(180.0,r.distance,1.9)
        assertEquals(36.0,r.ascent,4.0)
        assertEquals(3.24,r.movingAvg,.05)
        assertEquals("0",r.downText)
        assertTrue(r.hasElevation)
    }

    @Test fun measuredIntervalsDriveMeanPeakAndLapEvenWhenTheReceiverUnderReports(){
        val m=Meter(Ride(1),0)
        val counter=LapCounter(Ride(1))
        val track=(0..25).map { t->
            val f=requireNotNull(m.accept(point(t,t*7.6,speed=6.15)))
            val ride=m.snapshot(t*1000L)
            assertTrue(ride.movingAvg<=ride.topKph+1e-8)
            counter.advance(ride,f)
            f
        }
        val ride=counter.finished(m.snapshot(25000))
        assertEquals(190.0,ride.distance,.01)
        assertEquals(25000L,ride.movingMs)
        assertEquals(27.36,ride.movingAvg,.01)
        assertEquals(27.36,ride.topKph,.01)
        assertEquals(ride.topKph,ride.laps.single().top,.001)
        assertEquals(ride.distance,TrackGeometry(track).meters,.001)
        assertEquals(ride.topKph,rideSeries(ride,track).maxOf{it.kph},.001)
    }

    @Test fun oneRepeatedFixDoesNotDoubleTheNextSpeed(){
        for(reading in listOf(6.0,0.0,null)){
            val m=Meter(Ride(1),0)
            val track=listOf(0.0,6.0,6.0,18.0,24.0).mapIndexedNotNull { t,x ->
                m.accept(point(t,x,speed=if(t==2)reading else 6.0))
            }
            val ride=m.snapshot(4000)
            assertEquals(4,track.size)
            assertEquals(4000L,ride.movingMs)
            assertEquals(24.0,ride.distance,.01)
            assertEquals(21.6,ride.topKph,.01)
            assertEquals(21.6,ride.movingAvg,.01)
        }
    }

    @Test fun aConsistentRideOverridesAnUnderestimatedSpeedEvenWithCoarseCoordinates(){
        val m=Meter(Ride(1),0)
        val track=(0..30).mapNotNull { t->
            m.accept(point(t,t*7.6,speed=6.15,accuracy=10f))
        }
        assertTrue(track.zipWithNext().all{(a,b)->b.monoMs-a.monoMs<=3000})
        val ride=m.snapshot(30000)
        assertEquals(228.0,ride.distance,.01)
        assertEquals(30000L,ride.movingMs)
        assertEquals(27.36,ride.movingAvg,.01)
        assertEquals(27.36,ride.topKph,.01)
    }

    @Test fun restartAfterStationaryDriftCannotEarnDistanceOrPeakFromTheOffset(){
        val m=Meter(Ride(1),0)
        val track=(0..92).mapNotNull { t->
            val x=when(t){
                0->0.0
                in 1..44->6.0
                in 45..90->16.0
                else->16.0+6.0*(t-90)
            }
            m.accept(point(t,x,speed=if(t in 2..90)0.0 else 6.0,accuracy=10f))
        }
        val ride=m.snapshot(92000)
        assertEquals(2,track.count{it.startSegment})
        assertEquals(2000L,ride.movingMs)
        assertEquals(12.0,ride.distance,.01)
        assertEquals(ride.distance,TrackGeometry(track).meters,.001)
        assertEquals(21.6,ride.topKph,.01)
        assertEquals(21.6,ride.movingAvg,.01)
    }

    @Test fun staticPhoneWithTenMetreAccuracyDoesNotRecordTwoTenMetreDrifts(){
        for(speed in listOf(null,.0,.8)){
            val m=Meter(Ride(1),0)
            for(t in 0..180){
                val x=if(t in 55..115)10.0 else 0.0
                m.accept(point(t,x,speed=speed,accuracy=10f))
            }
            val ride=m.snapshot(180000)
            assertEquals(1,ride.fixes)
            assertEquals(0.0,ride.distance,.0)
            assertEquals(0L,ride.movingMs)
            assertEquals(0.0,ride.topKph,.0)
            assertEquals(180000L,m.lastGood!!.monoMs)
        }
    }

    @Test fun noisyPositionsDoNotCreateDistanceAtRestOrBreakAStraightRide(){
        for(v in listOf(.0,4.0))for(reading in listOf(null,v)){
            val random=java.util.Random(7)
            val m=Meter(Ride(1),0)
            val track=(0..600).mapNotNull { t->
                val x=t*v+random.nextGaussian()*3.0
                val y=random.nextGaussian()*3.0
                m.accept(point(t,x,y,speed=reading,accuracy=10f))
            }
            val ride=m.snapshot(600000)
            assertEquals(1,track.count{it.startSegment})
            assertEquals(ride.distance,TrackGeometry(track).meters,.001)
            assertEquals(v*600,ride.distance,v*600*.08)
            if(v==0.0)assertEquals(0L,ride.movingMs)
            else assertTrue(ride.movingMs>=580000L)
        }
    }

    @Test fun sustainedSlowMotionWithZeroOrUncertainSpeedStillCountsItsFullTime(){
        for(speed in listOf(null,.0,.4)){
            val m=Meter(Ride(1),0)
            val track=(0..210).mapNotNull { t->
                m.accept(point(t,t*.4,h=120+t*.08,speed=speed,accuracy=10f))
            }
            val ride=m.snapshot(210000)
            assertTrue(ride.movingMs>=175000L)
            assertEquals(track.last().monoMs,ride.movingMs)
            assertEquals(84.0,ride.distance,13.6)
            assertEquals(ride.distance,TrackGeometry(track).meters,.001)
            assertEquals(1.44,ride.movingAvg,.01)
            assertEquals(1.44,ride.topKph,.01)
            assertTrue(ride.ascent>0)
        }
    }

    @Test fun switchbacksKeepCornersAndAllViewsUseTheSameLine(){
        val m=Meter(Ride(1),0)
        val accepted=(0..64).mapNotNull { t ->
            val a=2*PI*t/32.0
            m.accept(point(t,20*cos(a),20*sin(a),speed=4.0))
        }
        val ride=m.snapshot(64000)
        assertEquals(80.0*PI,ride.distance,.6)
        assertEquals(ride.distance,TrackGeometry(accepted).meters,.001)
        assertEquals(ride.distance,rideSeries(ride,accepted).last().meters,.001)
        assertEquals(ride.fixes,accepted.size)
    }

    @Test fun forestGapDoesNotCreateStraightLineOrFalseDescent(){
        val m=Meter(Ride(1),0)
        val track=buildList {
            add(m.accept(point(0,0.0,h=550.0))!!)
            add(m.accept(point(1,6.0,h=549.0,speed=6.0))!!)
            for(t in 2..14)assertNull(m.accept(point(t,t*6.0,h=540.0,accuracy=30f)))
            assertEquals(0.0,m.speedKph(7000),0.0)
            add(m.accept(point(15,94.0,h=300.0))!!)
            add(m.accept(point(16,100.0,h=299.0,speed=6.0))!!)
        }
        assertTrue(track[2].startSegment)
        val r=m.snapshot(16000)
        assertEquals(12.0,r.distance,.02)
        assertEquals(0.0,r.descent,.001)
        assertEquals(2000L,r.movingMs)
        val text=StringWriter().also{writeGpx(it,track)}.toString()
        val imported=TrackGeometry(readGpx(text.byteInputStream()))
        assertEquals(2,imported.lines.size)
        assertEquals(r.distance,imported.meters,.025)
    }

    @Test fun speedPrecisionAndSpikesAreCheckedIndependentlyOfTheCoordinate(){
        val m=Meter(Ride(1),0)
        m.accept(point(0,0.0))
        // The velocity is unusable. One offset point cannot distinguish a
        // moving bike from a stationary phone, so wait for the next sample.
        assertNull(m.accept(point(1,5.0,speed=36.0,error=5.0)))
        assertEquals(0.0,m.speedKph(1000),.01)
        assertEquals(0.0,m.snapshot(1000).distance,.01)
        m.accept(point(2,10.0,speed=31.0))
        assertEquals(18.0,m.speedKph(2000),.01)
        assertEquals(10.0,m.snapshot(2000).distance,.01)
        assertEquals(2000L,m.snapshot(2000).movingMs)
        assertNull(m.accept(point(3,39.0,speed=4.9)))
        m.accept(point(4,20.0,speed=5.0))
        assertEquals(20.0,m.snapshot(4000).distance,.01)
        assertEquals(18.0,m.snapshot(4000).topKph,.01)
    }

    @Test fun aShortOutageBreaksTheLineWhenTheLiveFixExpires(){
        for(gap in listOf(5000L,5001L,8000L,12000L)){
            val m=Meter(Ride(1),0)
            val t=1000L+gap
            val track=listOf(
                m.accept(point(0,0.0,h=50.0))!!,
                m.accept(point(1,5.0,h=50.0,speed=5.0))!!,
                m.accept(point(6,30.0,h=50.0,speed=5.0).copy(monoMs=t,whenMs=t))!!,
                m.accept(point(7,35.0,h=50.0,speed=5.0).copy(monoMs=t+1000,whenMs=t+1000))!!
            )
            val split=gap>LIVE_FIX_AGE_MS
            assertEquals(split,track[2].startSegment)
            assertEquals(if(split)2 else 1,TrackGeometry(track).lines.size)
            val r=m.snapshot(t+1000)
            assertEquals(if(split)10.0 else 35.0,r.distance,.01)
            assertEquals(if(split)2000L else 7000L,r.movingMs)
            assertEquals(18.0,r.topKph,.01)
        }
    }

    @Test fun fineAccuracyDoesNotTurnPositionNoiseIntoMileage(){
        for(accuracy in 3..6)for(v in listOf(0.0,4.0))for(sensor in listOf(v,null)){
            val m=Meter(Ride(1),0)
            val random=java.util.Random(7)
            val recorded=(0..600).mapNotNull { t->
                val sigma=accuracy/1.51
                val x=t*v+random.nextGaussian()*sigma+if(t>0 && t%113==0)10.0 else 0.0
                val y=random.nextGaussian()*sigma
                m.accept(point(t,x,y,speed=sensor,error=if(sensor==null)null else .25,accuracy=accuracy.toFloat()))
            }
            val r=m.snapshot(600000)
            assertEquals(v*600,r.distance,v*600*.05)
            assertEquals(TrackGeometry(recorded).meters,r.distance,.001)
            if(v==0.0){
                assertEquals(0L,r.movingMs)
                assertEquals(0.0,r.topKph,.001)
            }
        }
    }

    @Test fun missingAltitudeNeverBecomesZeroOrConnectsTwoBaselines(){
        val m=Meter(Ride(1),0)
        assertEquals("—",m.snapshot(0).kmText)
        for(t in 0..8)m.accept(point(t,t*5.0))
        assertEquals("—",m.snapshot(8000).upText)
        assertEquals("—",m.snapshot(8000).downText)
        for(t in 9..26)m.accept(point(t,t*5.0,h=when(t){in 9..11->75.0;in 22..26->160.0;else->null}))
        assertEquals(0.0,m.snapshot(26000).ascent,.001)
        assertEquals("0",m.snapshot(26000).upText)
    }

    @Test fun jumpInVerticalDatumDoesNotEarnADownhillRun(){
        val ride=Ride(1,setup=RideSetup(RideMode.ENDURO))
        val m=Meter(ride,0)
        val c=LapCounter(ride)
        for(t in 0..48){
            val f=m.accept(point(t,t*6.0,h=if(t<16)640.0 else 570.0,speed=6.0))
            c.advance(m.snapshot(t*1000L),f)
        }
        c.pause()
        assertTrue(c.laps.isEmpty())
        assertEquals(0.0,m.snapshot(48000).descent,.001)
    }

    @Test fun nullAndInvalidSamplesDoNotRefreshLastGood(){
        val m=Meter(Ride(1),0)
        m.accept(point(0,0.0))
        for(a in listOf(Float.NaN,Float.POSITIVE_INFINITY,0f,-1f,25f))
            assertNull(m.accept(point(1,5.0,accuracy=a)))
        assertNull(m.accept(point(1,Double.NaN)))
        assertEquals(0L,m.lastGood!!.monoMs)
    }
}

class MissingVelocityTest {
    private fun fix(i:Int,x:Int,y:Int=0,accuracy:Float=4f) =
        Fix(y/111195.0,x/111195.0,null,accuracy,i*1075L,i*1075L)
    @Test fun keepLastAlignedPositionBeforeSignalBreakWithoutJoiningSegments(){
        val m=Meter(Ride(1),0)
        val points=buildList {
            // A delayed update after the screen switches off.
            for(i in 0..16)m.accept(fix(if(i<6)i else i+1,i*5))?.let{add(it)}
            for(i in 18..24)assertNull(m.accept(fix(i,(i-1)*5,accuracy=92f)))
            for(i in 25..33)m.accept(fix(i,140+(i-25)*5))?.let{add(it)}
        }
        val g=TrackGeometry(points)
        assertEquals(2,g.lines.size)
        assertEquals(120.0,g.meters,.02)
        assertEquals(g.meters,m.snapshot(40000).distance,.001)
    }
    @Test fun rejectSidewaysDriftAndIsolatedMovementAfterPause(){
        val meter=Meter(Ride(1),0)
        for(i in 0..6)meter.accept(fix(i,i*5))
        assertNull(meter.accept(fix(7,30,5)))
        assertEquals(30.0,meter.snapshot(8000).distance,.01)
        meter.pause(8500)
        meter.resume(9000)
        assertTrue(meter.accept(fix(10,35))!!.startSegment)
        assertNull(meter.accept(fix(11,40)))
        assertEquals(30.0,meter.snapshot(12000).distance,.01)
    }
}
