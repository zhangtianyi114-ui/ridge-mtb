package cn.ridge.mtb

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

class MapAccessTest {
    @Test fun aSavedLayerCannotSubstituteForPermission(){
        val layers=listOf(true,false)
        for(selected in layers){
            assertFalse(useOnlineMap(false,true,selected))
            assertFalse(useOnlineMap(true,false,selected))
        }
        assertFalse(useOnlineMap(true,true,false))
        assertTrue(useOnlineMap(true,true,true))
        // Withdraw permission, then explicitly opt in again.
        assertFalse(useOnlineMap(true,false,true))
        assertTrue(useOnlineMap(true,true,true))
    }

    @Test fun disableOnlyMapStartupEntries(){
        val doc=DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val nodes=doc.getElementsByTagName("provider")
        val startup=(0 until nodes.length).map{nodes.item(it) as Element}
            .single{it.getAttribute("android:name")=="androidx.startup.InitializationProvider"}
        assertEquals("merge",startup.getAttribute("tools:node"))
        val data=startup.getElementsByTagName("meta-data")
        val removed=(0 until data.length).map{data.item(it) as Element}
            .filter{it.getAttribute("tools:node")=="remove"}.map{it.getAttribute("android:name")}.toSet()
        assertEquals(setOf("com.mapbox.maps.loader.MapboxMapsInitializer","com.mapbox.common.MapboxSDKCommonInitializer"),removed)
    }

    @Test fun onlyExplicitWeatherMaintenanceStopsOtherSamples(){
        val paused="""{"error":"feature_paused"}"""
        assertTrue(isForecastPaused(503,paused))
        for(code in listOf(200,429,500,504))assertFalse(isForecastPaused(code,paused))
        for(body in listOf("", "unavailable", "{}", """{"error":"unavailable"}""",
            """{"error":["feature_paused"]}""",paused+" ".repeat(1025)))assertFalse(isForecastPaused(503,body))
    }

    @Test fun firstCheckIsAllowedSoonAfterBootAndTheCooldownEndsPrecisely(){
        assertTrue(automaticDue(null,100L))
        assertFalse(automaticDue(100L,100L))
        assertFalse(automaticDue(100L,900099L))
        assertTrue(automaticDue(100L,900100L))
        assertTrue(automaticDue(100L,99L))
    }
}
