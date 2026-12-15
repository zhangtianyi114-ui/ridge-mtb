package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime

class WeatherFlowTest {
    private val h=RouteHour(ZonedDateTime.parse("2026-01-01T00:00:00Z"),10.0,2,false,0.0,0,8.0,12.0,0)
    @Test fun meteorologicalOriginsProjectToScreenMotion(){
        listOf(0 to 1,-1 to 0,0 to -1,1 to 0,0 to 1).forEachIndexed{i,(x,y)->
            val drift=h.copy(from=90*i).windDrift()!!
            assertEquals(x.toFloat(),drift.x,.0001f)
            assertEquals(y.toFloat(),drift.y,.0001f)
        }
    }
    @Test fun calmOrMissingSamplesDoNotIndicateFlow(){
        assertNull(h.copy(from=null).windDrift())
        assertNull(h.copy(wind=null).windDrift())
        assertNull(h.copy(wind=0.0,gust=40.0).windDrift())
    }
    @Test fun dialTakesShortArcAcrossNorth(){
        assertEquals(2f,bearingDelta(359f,1f),.001f)
        assertEquals(-2f,bearingDelta(1f,359f),.001f)
    }
}
