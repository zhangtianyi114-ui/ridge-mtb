package cn.ridge.mtb

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class LiveRouteWeatherTest {
    @Test fun publicRouteSamplesUseDifferentGrids(){
        val track=TrackGeometry(listOf(120.12,120.14,120.16,120.14,120.12).mapIndexed{i,x->Fix(30.0,x,null,4f,0L,i*1000L)})
        val sites=weatherSites(track)
        assertEquals(3,sites.size)
        assertEquals(3,sites.map{track.cursor(it)!!.forecastCell()}.distinct().size)
        assertEquals(listOf(0f),weatherSites(TrackGeometry(track.fixes.take(1))))
    }
    @Test fun forecastsCompareAbsoluteHoursWithoutInventingMissingSlots(){
        val t=ZonedDateTime.parse("2026-12-15T23:00:00+08:00")
        val first=RouteHour(t,6.0,1,true,null,null,4.0,9.0,15)
        val next=first.copy(at=t.plusHours(1),wind=9.0)
        val f=RouteForecast(t,listOf(first,next))
        assertNull(f.hourAt(t.toInstant().minusSeconds(1)))
        assertSame(first,f.hourAt(t.toInstant().plusSeconds(3599)))
        assertSame(next,f.hourAt(t.toInstant().plusSeconds(3600)))
        assertNull(f.hourAt(t.toInstant().plusSeconds(7200)))
    }
}
