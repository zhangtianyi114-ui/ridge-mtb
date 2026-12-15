package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class FinishLineTest {
    private fun fix(ms:Long,x:Double,y:Double=0.0,pace:Double?=8.0,acc:Float=4f)=
        Fix(y/111195.0,x/111195.0,600.0-x/8,acc,ms,ms,pace,speedErrorMps=.25)
    private fun rolling()=Meter(Ride(1),0).apply{
        for(i in 0..3)assertNotNull(accept(fix(i*1000L,i*8.0)))
    }

    @Test fun confirmedEndpointCountedOnlyOnce(){
        val m=rolling()
        assertNull(m.accept(fix(3580,32.0)))
        assertNull(m.accept(fix(4270,40.0)))
        assertNotNull(m.accept(fix(5250,40.0,pace=0.0)))
        assertEquals(0.0,m.speedKph(5250),.001)
        for(i in 6..18)assertNull(m.accept(fix(i*1000L,40.0,pace=0.0)))
        assertEquals(40.0,m.snapshot(18000).distance,.02)
    }

    @Test fun noRepeatedSideJumpOrUnreliableSpeed(){
        for((x,y,v) in listOf(Triple(24.0,8.0,8.0),Triple(16.0,0.0,8.0),Triple(32.0,0.0,0.0),
                Triple(32.0,0.0,null),Triple(32.0,0.0,4.0))){
            val m=rolling()
            assertNull(m.accept(fix(3580,x,y,v)))
            assertNull(m.accept(fix(4400,x,y,0.0)))
            assertEquals(24.0,m.snapshot(4400).distance,.02)
        }
    }

    @Test fun noConfirmationAfterStopOrGap(){
        val m=rolling()
        assertNull(m.accept(fix(3580,32.0)))
        assertNull(m.accept(fix(6140,32.0,pace=0.0)))
        assertEquals(24.0,m.snapshot(6140).distance,.02)
        assertTrue(m.accept(fix(12300,32.0))!!.startSegment)
        assertEquals(24.0,m.snapshot(12300).distance,.02)
    }
    @Test fun roomForMapAndSummary(){
        val stops=sheetStops(840f,390f,160f,108f)
        assertEquals(3,stops.size)
        assertTrue(stops[1]>=840*.54)
        assertTrue(stops.last()-stops[1]>=64f)
    }
}
