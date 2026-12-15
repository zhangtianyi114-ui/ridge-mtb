package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId

class MappedRouteTest {
    @Test fun publicProfilesAgreeWithEveryPercentOfGpxDistance(){
        for(t in mappedTrails){
            val data=File("src/main/assets/route-"+t.id+".gpx").inputStream().use{TrackGeometry(readGpx(it))}
            val profile=requireNotNull(ElevationProfile.from(data))
            for(percent in 0..100){
                val f=percent/100f
                val d=data.meters*f
                val b=data.distances.indexOfFirst{it>=d}.coerceAtLeast(1)
                val a=b-1
                val fraction=(d-data.distances[a])/(data.distances[b]-data.distances[a])
                val h=data.fixes[a].altitude!!
                assertEquals(h+(data.fixes[b].altitude!!-h)*fraction,profile.altitudeAt(data,f)!!,.001)
            }
            if(t.id==101){
                assertEquals(74.8,profile.altitudeAt(data,.03f)!!,.15)
                assertEquals(68.0,profile.min,.55)
            }
        }
    }

    @Test fun catalogMatchesGeographicPaths(){
        val paths=mappedTrails.map{t->
            assertTrue(t.mapped)
            assertSame(t,trailFor(t.id))
            val data=File("src/main/assets/route-"+t.id+".gpx").inputStream().use{TrackGeometry(readGpx(it))}
            assertEquals(t.km*1000,data.meters,1.0)
            assertEquals(1,data.lines.size)
            assertTrue(data.rawCount>80)
            assertNotNull(ElevationProfile.from(data))
            val start=data.cursor(0f)!!
            val end=data.cursor(1f)!!
            assertEquals(t.direction=="顺时针",geoDistance(start,end)<1)
            assertTrue(data.fixes.zipWithNext().all{(a,b)->geoDistance(a,b)<450})
            assertEquals(101,t.profile.size)
            data.cursor(.5f)!!.forecastCell()
        }
        assertEquals(4,paths.distinct().size)
        assertTrue(trails.none{it.mapped})
    }
    @Test fun forecastNeverReusesAnEarlierHour(){
        val start=Instant.parse("2026-12-14T09:00:00Z")
        val at=start.atZone(ZoneId.of("Asia/Shanghai"))
        val reading=RouteHour(at,15.0,1,false,null,null,2.0,null,90)
        val data=RouteForecast(at.plusMinutes(49),listOf(reading))
        assertTrue(data.covers(start.plusSeconds(3500)))
        assertFalse(data.covers(start.plusSeconds(3600)))
        assertFalse(data.covers(start.minusSeconds(1)))
    }
}
