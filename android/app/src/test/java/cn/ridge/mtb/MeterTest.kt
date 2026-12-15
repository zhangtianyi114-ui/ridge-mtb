package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter

class MeterTest {
    private fun fix(ms:Long,x:Double,acc:Float=4f)=Fix(0.0,x,12.0,acc,ms,ms)

    @Test fun restoredRideDoesNotCountTimeOrDistanceWhilePaused() {
        val ride=Ride(3L,durationMs=13000L,distance=45.0,fixes=3)
        val meter=Meter(ride,100L,paused=true)
        assertNull(meter.accept(fix(5000,0.0)))
        assertEquals(ride,meter.snapshot(50000))
        meter.resume(50000)
        assertTrue(meter.accept(fix(51000,3.1))!!.startSegment)
        meter.pause(53000)
        meter.pause(57000)
        assertEquals(16000L,meter.duration(90000))
        assertEquals(45.0,meter.snapshot(90000).distance,.00001)
        assertEquals(0.0,meter.speedKph(90000),.00001)
    }

    @Test fun dropDriftOutliersAndNonMonotonicTimes() {
        val m=Meter(Ride(1L),0)
        assertNotNull(m.accept(fix(1000,0.0)))
        assertNull(m.accept(fix(1001,.0001)))
        assertNull(m.accept(fix(2000,.0001,60f)))
        assertNull(m.accept(fix(2000,.000001)))
        assertNull(m.accept(fix(1999,.0001)))
        assertNull(m.accept(fix(3000,1.0)))
        assertNotNull(m.accept(fix(4000,.0001)))
        assertEquals(11.12,m.snapshot(5000).distance,.02)
        assertEquals(2,m.snapshot(5000).fixes)
        assertEquals(0.0,m.speedKph(14000),0.0)
    }

    @Test fun stationaryFixesDoNotKeepStaleSpeedOrSplitTheTrack(){
        val m=Meter(Ride(1L),0)
        m.accept(fix(1000,0.0))
        m.accept(fix(2000,.0001).copy(deviceMps=11.0))
        assertEquals(39.6,m.speedKph(2000),.001)
        for(i in 3L..68L)assertNull(m.accept(fix(i*1000,.0001).copy(deviceMps=11.0)))
        assertEquals(0.0,m.speedKph(68000),.001)
        assertFalse(m.accept(fix(69000,.0002))!!.startSegment)
        assertEquals(22.24,m.snapshot(69000).distance,.02)
    }

    @Test fun pauseAndGpsLossStartSeparateGpxSegments() {
        val m=Meter(Ride(9L),0)
        val track=mutableListOf(m.accept(fix(1000,0.0))!!,m.accept(fix(3000,.0001))!!)
        m.pause(4000)
        m.resume(14000)
        track.add(m.accept(fix(15000,.0123))!!)
        track.add(m.accept(fix(61000,.3))!!)
        assertEquals(11.12,m.snapshot(62000).distance,.02)
        val out=StringWriter()
        writeGpx(out,track)
        assertEquals(3,"<trkseg>".toRegex().findAll(out.toString()).count())
        assertEquals(4,"<trkpt ".toRegex().findAll(out.toString()).count())
    }
}
