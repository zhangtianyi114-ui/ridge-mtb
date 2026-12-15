package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class RideSpeedTest {
    private fun fix(t:Long,x:Double,sensor:Double?)=
        Fix(0.0,x/111195,null,5f,t,t,sensor,speedErrorMps=.25)

    @Test fun irregularUpdatesDoNotTurnAConstantPaceIntoASprint(){
        val meter=Meter(Ride(20),0)
        val track=(0..40).mapNotNull { i->
            val t=1100L*i + if(i%5==4)400 else 0
            meter.accept(fix(t,i*5.0,4.54))
        }
        val r=meter.snapshot(44000)
        assertEquals(200.0,r.distance,.02)
        assertEquals(16.36,r.movingAvg,.02)
        assertTrue("mean ${r.movingAvg}, peak ${r.topKph}",r.topKph+1e-8>=r.movingAvg && r.topKph<=17.5)
        assertEquals(r.topKph,rideSeries(r,track).maxOf{it.kph},.0001)
    }

    @Test fun fourSecondSpeedPreservesASustainedSprintAndClearsAtPauses(){
        val meter=Meter(Ride(21),0)
        for(i in 0..10)meter.accept(fix(i*1000L,i*4.0,null))
        for(i in 11..16)meter.accept(fix(i*1000L,40.0+(i-10)*10,null))
        assertEquals(36.0,meter.snapshot(16000).topKph,.01)
        meter.pause(16000)
        meter.resume(30000)
        meter.accept(fix(30000,450.0,null))
        // A lone six-metre offset immediately after resuming is ambiguous.
        // The second step establishes motion and includes both seconds.
        assertNull(meter.accept(fix(31000,456.0,null)))
        assertEquals(100.0,meter.snapshot(31000).distance,.01)
        val p=meter.accept(fix(32000,462.0,null))!!
        assertEquals(6.0,p.deviceMps!!,.01)
        assertEquals(112.0,meter.snapshot(32000).distance,.01)
        assertEquals(18000L,meter.snapshot(32000).movingMs)
    }

    @Test fun aFastOffsetWithNoSecondFixCannotBecomeARecord(){
        val meter=Meter(Ride(21),0)
        for(i in 0..10)meter.accept(fix(i*1000L,i*5.0,5.0))
        assertNull(meter.accept(fix(11000,60.0,5.0)))
        meter.accept(fix(12000,60.0,5.0))
        meter.accept(fix(13000,65.0,5.0))
        val ride=meter.snapshot(13000)
        assertEquals(18.0,ride.topKph,.01)
        assertEquals(65.0,ride.distance,.01)
        assertEquals(13000L,ride.movingMs)
    }
}
