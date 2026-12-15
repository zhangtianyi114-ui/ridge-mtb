package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class MapViewportTest {
    private fun pos(t:Long,x:Double=0.0,error:Float=5f)=
        Fix(0.0,x/111195.0,null,error,0,t)
    @Test fun delayedSharperFixOnlyWinsInsideTheRecentCoarseCircle(){
        val coarse=pos(2000,22.0,98f)
        val fine=pos(1700)
        assertEquals(fine,chooseMapFix(coarse,fine,2200))
        assertEquals(coarse,chooseMapFix(coarse,pos(500),2200))
        assertEquals(coarse,chooseMapFix(coarse,pos(1770,1300.0),2200))
        assertEquals(fine,preferredMapFix(listOf(coarse,fine,pos(2500)),2200))
        assertEquals(fine,preferredMapFix(listOf(fine,coarse),2200))
    }
    @Test fun stationaryNoiseMovesTheDotButNotTheCamera(){
        val anchor=pos(1000)
        assertFalse(shouldFollowFix(anchor,pos(2000,.56)))
        assertTrue(shouldFollowFix(anchor,pos(3000,1.3)))
        assertTrue(shouldFollowFix(pos(1000,0.0,98f),anchor))
        assertTrue(shouldFollowFix(null,anchor))
    }
    @Test fun controlRailNeverIntersectsTopButtonsOrAttribution(){
        for(h in 0..1200){
            val n=mapToolCount(h.toFloat())
            assertTrue(n in 0..3)
            if(n>0)assertTrue(58+8+n*44+(n-1)*7+32<=h)
        }
    }
    @Test fun mapFillsMostOfTheScreenAndSummaryCanBeFolded(){
        for(h in listOf(780f,840f,970f)){
            val stops=sheetStops(h,390f,163f,104f)
            assertTrue(stops[1]>=h*.615)
            assertTrue(stops.last()>=h*.75)
            assertTrue(stops.last()-stops[1]>=68)
        }
    }
}
