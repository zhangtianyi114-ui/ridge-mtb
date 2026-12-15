package cn.ridge.mtb

import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RidePanelTest {
    private val point=Fix(30.2,120.1,null,5f,0L,10_000L)

    @Test fun rowsSnapOnlyToCompleteHeightsAndReserveTheMap(){
        assertEquals(listOf(80f,145f,211f),ridePanelStops(550f,1f))
        for(scale in listOf(.8f,1f,1.15f,1.5f,2f)){
            val complete=ridePanelStops(900f,scale)
            assertEquals(3,complete.size)
            for(height in 0..760){
                val stops=ridePanelStops(height.toFloat(),scale)
                assertTrue(stops.first()>=0f && stops.last()<=height)
                assertTrue(stops.zipWithNext().all{(a,b)->a<b})
                if(height>=complete.first())assertEquals(complete.take(stops.size),stops)
                if(stops.size>1)assertTrue(height-stops.last()>=148f)
            }
        }
    }

    @Test fun releaseFollowsDragAndFlickDirectionWithoutEscaping(){
        val stops=ridePanelStops(520f,1f)
        assertEquals(0,ridePanelTarget(stops,85f,0f))
        assertEquals(1,ridePanelTarget(stops,122f,0f))
        assertEquals(2,ridePanelTarget(stops,192f,0f))
        assertEquals(1,ridePanelTarget(stops,84f,850f))
        assertEquals(1,ridePanelTarget(stops,200f,-850f))
        assertEquals(0,ridePanelTarget(stops,122f,-200f))
        assertEquals(2,ridePanelTarget(stops,211f,1700f))
        assertEquals(0,ridePanelTarget(stops,80f,-1700f))
        assertEquals(0,ridePanelTarget(listOf(67f),67f,900f))
    }

    @Test fun framePreservesEveryExtremeWithoutSendingTheFullTrace(){
        val points=MutableList(50_000){point}
        points[72]=point.copy(lat=30.1)
        points[31830]=point.copy(lat=31.0)
        points[18799]=point.copy(lon=118.7)
        points[44001]=point.copy(lon=122.3)
        assertEquals(listOf(72,31830,18799,44001),frameIndices(points))
        assertEquals(emptyList<Int>(),frameIndices(emptyList()))
        assertEquals(listOf(0),frameIndices(List(12){point}))
    }

    @Test fun antimeridianAndTinyTracksKeepOriginalPoints(){
        val points=List(12){point.copy(lon=if(it%2==0)179.95 else -179.96)}
        assertEquals(points.indices.toList(),frameIndices(points))
        assertEquals(listOf(0,1),frameIndices(listOf(point,point)))
    }

    @Test fun automaticRecenterIsDisabledWhilePaused(){
        assertEquals(12_000L,recenterDelayMs(false,false))
        assertEquals(7_000L,recenterDelayMs(true,false))
        assertEquals(0L,recenterDelayMs(true,true))
        assertEquals(0L,recenterDelayMs(false,true))
    }

    @Test fun repeatedDragsRestoreTheLastFreshFollowOnlyOnce(){
        val map=MapLocation()
        map.seek()
        map.observe(point,10_000L)
        assertTrue(map.following)
        repeat(3){map.pan()}
        assertFalse(map.following)
        assertTrue(map.browsing)
        map.observe(point.copy(monoMs=13_000L),13_000L)
        assertEquals(1,map.request)
        map.recenter(25_000L)
        assertTrue(map.following)
        assertFalse(map.browsing)
        map.recenter(26_000L)
        assertEquals(2,map.request)
    }

    @Test fun expiredPositionAndCancelledRequestsReturnToRoute(){
        val map=MapLocation()
        map.seek()
        map.observe(point,10_000L)
        map.pan()
        map.recenter(41_000L)
        assertNull(map.fix)
        assertFalse(map.following)
        assertEquals(2,map.request)
        map.seek()
        map.pan()
        map.observe(point.copy(monoMs=42_000L),42_000L)
        map.recenter(54_000L)
        assertFalse(map.following)
        assertEquals(3,map.request)
        map.pan()
        map.overview()
        map.recenter(54_500L)
        assertEquals(4,map.request)
    }

    @Test fun gpsRequiresAnUnexpiredLocalAccountWithNoLogoutInProgress(){
        val now=Instant.parse("2026-12-15T00:00:00Z")
        val profile=Account(UUID.randomUUID(),"0001",now.plusSeconds(1))
        val token="a".repeat(43)
        assertFalse(null.mayRecord(now))
        assertTrue(LoginSession(profile,token).mayRecord(now))
        assertFalse(LoginSession(profile,token,true).mayRecord(now))
        assertFalse(LoginSession(profile,token).mayRecord(now.plusSeconds(1)))
        assertFalse(LoginSession(profile,token).mayRecord(now.plusSeconds(2)))
    }
}
