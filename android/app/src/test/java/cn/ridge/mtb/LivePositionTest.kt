package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class LivePositionTest {
    private val start=Fix(24.0,118.0,null,10f,0,0,0.0)

    @Test fun currentLocationCanMoveWithoutExtendingTheTrack(){
        val meter=Meter(Ride(44),0)
        val first=meter.accept(start)!!
        val update=start.copy(lat=start.lat+.00002,monoMs=1000)
        assertNull(meter.accept(update))
        assertEquals(update,meter.livePosition(1500))
        val plot=project(listOf(first))
        assertEquals(2.224,plot.locate(update).getDistance().toDouble(),.01)
        assertEquals(1,plot.nodes.size)
        assertEquals(0.0,meter.snapshot(1500).distance,0.0)
        assertEquals(1,meter.snapshot(1500).fixes)
    }

    @Test fun invalidOrOldFixesCannotHoldTheMarkerOpen(){
        val meter=Meter(Ride(1),0)
        meter.accept(start)
        assertNull(meter.accept(start.copy(monoMs=1000,accuracy=25f)))
        assertNull(meter.accept(start.copy(monoMs=2000,lat=33.0)))
        assertEquals(start,meter.livePosition(LIVE_FIX_AGE_MS))
        assertNull(meter.livePosition(LIVE_FIX_AGE_MS+1))
        assertNull(meter.livePosition(-1))
        meter.pause(6000)
        meter.resume(7000)
        assertNull(meter.livePosition(7000))
        val next=start.copy(monoMs=8000,lat=25.0)
        assertTrue(meter.accept(next)!!.startSegment)
        assertEquals(next,meter.livePosition(8100))
        meter.pause(8500)
        assertNull(meter.livePosition(8600))
        assertEquals(0.0,meter.snapshot(8600).distance,0.0)
    }

    @Test fun accuracyRingUsesGroundMetresAndWrapsAtDateLine(){
        for(lat in listOf(-80.0,0.0,24.5,65.0,85.0))for(error in listOf(3f,10f,24f)){
            val center=start.copy(lat=lat,lon=179.999999,accuracy=error)
            val ring=center.accuracyRing()
            assertEquals(49,ring.size)
            assertEquals(ring.first(),ring.last())
            for(point in ring){
                assertTrue(point.lon in -180.0..180.0)
                val edge=center.copy(lat=point.lat,lon=point.lon)
                assertEquals(error.toDouble(),geoDistance(center,edge),.0001)
            }
        }
        assertTrue(start.copy(accuracy=Float.NaN).accuracyRing().isEmpty())
    }
}

class DisplayPositionTest {
    private fun reading(t:Long,error:Float=99f,x:Double=0.0)=
        Fix(30.0,120.0+x,null,error,0,t)
    @Test fun aWideCircleDoesNotCreateARecordedPoint(){
        val p=reading(1000)
        val m=Meter(Ride(1),0)
        assertEquals(p,chooseMapFix(null,p,1010))
        assertEquals(49,p.accuracyRing().size)
        assertNull(m.accept(p))
        assertEquals(0,m.snapshot(2000).fixes)
        assertEquals(0.0,m.snapshot(2000).distance,0.0)
        assertTrue(mapZoom(p.accuracy)<mapZoom(5f))
    }
    @Test fun staleInvalidAndConflictingReadingsAreRejected(){
        val p=reading(1000,5f)
        assertEquals(p,chooseMapFix(p,reading(1100),1500))
        assertEquals(p,chooseMapFix(p,reading(1200,5f,1.0),1500))
        assertNull(p.freshMapFix(31001))
        assertNull(reading(1000,Float.NaN).freshMapFix(1000))
        assertNull(reading(1200).freshMapFix(1100))
        assertNull(reading(1000,x=90.0).freshMapFix(1000))
        assertEquals(reading(7000),chooseMapFix(p,reading(7000),7000))
        assertEquals(p,chooseMapFix(reading(500),p,1500))
    }
}
