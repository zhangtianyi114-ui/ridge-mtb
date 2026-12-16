package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RideModeTest {
    @Test fun legacyPreferencesAndTrackNamesStayValid(){
        mapOf("FREE" to RideMode.FREE,"XC" to RideMode.XC,"TRAIL" to RideMode.TRAIL,
            "ENDURO" to RideMode.ENDURO,"DH" to RideMode.DH,"FR" to RideMode.FR).forEach { (key,mode) ->
            assertSame(mode,RideMode.parse(key))
            assertEquals(key,mode.name)
        }
        assertSame(RideMode.FREE,RideMode.parse(null))
        assertSame(RideMode.FREE,RideMode.parse("unknown"))
        assertFalse(RideSetup(RideMode.FREE).auto)
        assertFalse(RideSetup(RideMode.XC).auto)
        assertTrue(RideSetup(RideMode.FR).auto)
        assertFalse(RideSetup(RideMode.FR,auto=false).auto)
    }

    @Test fun everydayCrossCountryAndFreerideAreDistinct(){
        assertTrue(RideMode.XC.title.contains("XC"))
        assertTrue(RideMode.FR.title.contains("FR"))
        assertEquals(R.drawable.bike,RideMode.FREE.cover)
        assertEquals(R.drawable.start_hardride,RideMode.XC.cover)
        assertEquals(R.drawable.mode_freeride,RideMode.FR.cover)
        assertEquals(RideMode.entries.size,RideMode.entries.map{it.cover}.distinct().size)
        assertEquals(RideMode.entries.size,RideMode.entries.map{it.symbol}.distinct().size)
    }

    @Test fun cityRidesAreNotDownhillAndKeepTheirMode(){
        listOf(RideMode.ROAD,RideMode.COMMUTE,RideMode.LEISURE,RideMode.TOUR).forEach{
            assertSame(it,RideMode.parse(it.name))
            assertFalse(RideSetup(it).auto)
        }
        assertEquals(5,cityBikes.distinct().size)
    }

    @Test fun freerideImageAndCreditShipTogether(){
        val file=File("src/main/res/drawable-nodpi/mode_freeride.webp")
        assertTrue(file.isFile)
        assertEquals("WEBP",file.readBytes().decodeToString(8,12))
        val credit=File("src/main/assets/credits.txt").readText()
        assertTrue(credit.contains("Kike Abelleira"))
        assertTrue(credit.contains("https://creativecommons.org/licenses/by-sa/4.0/"))
    }
}
