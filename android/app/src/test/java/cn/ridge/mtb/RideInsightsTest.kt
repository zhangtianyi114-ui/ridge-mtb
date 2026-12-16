package cn.ridge.mtb

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class RideInsightsTest {
    private val zone=ZoneId.of("Asia/Shanghai")
    private fun day(date:String)=LocalDate.parse(date).atStartOfDay(zone).toInstant().toEpochMilli()
    private fun activity(date:String,km:Double)=Ride(day(date),distance=km*1000,durationMs=300000,fixes=41)
    private fun line(delta:Long)=List(41){i->Fix(30.0+i*.00025,120.0,null,0f,1000+i*delta,0,startSegment=i==0)}
    @Test fun calendarUsesLocalDaysAndExcludesSamplesAndFuture(){
        val today=LocalDate.parse("2026-12-16")
        val now=activity("2026-12-14",2.0)
        val rides=listOf(now,activity("2026-12-07",1.0),activity("2026-12-10",5.0),
            activity("2026-12-17",6.0),now.copy(trail=1))
        val r=periodReport(rides,today,false,zone=zone)
        assertEquals(1,r.current.rides)
        assertEquals(1.0,r.previous.km,.01)
        assertEquals(2.0,r.current.km,.01)
        assertNull(r.current.climb)
        assertTrue(r.records.isEmpty())
        assertEquals(3,periodReport(rides,today,true,zone=zone).current.rides)
        assertEquals("2024-02-29",periodReport(emptyList(),LocalDate.parse("2024-03-31"),true,zone=zone).previousEnd.toString())
    }
    @Test fun directionAndInteriorMatter(){
        val points=line(2000)
        val a=TrackGeometry(points)
        assertTrue(sameCourse(a,TrackGeometry(line(1500))))
        assertFalse(sameCourse(a,TrackGeometry(points.reversed().map{it.copy(startSegment=false)})))
        assertFalse(sameCourse(a,TrackGeometry(points.mapIndexed{i,p->p.copy(lon=p.lon+.001*Math.sin(i*Math.PI/40))})))
        assertFalse(sameCourse(a,TrackGeometry(points.map{it.copy(lon=it.lon+.00035)})))
        assertEquals(listOf(20000L,20000L,20000L,20000L),splitTimes(a))
        val paused=TrackGeometry(points.mapIndexed{i,p->if(i==4)p.copy(startSegment=true) else p})
        assertNull(splitTimes(paused).first())
    }
    @Test fun comparesNearestOlderActivityOnlyAndShowsBothGainsAndLosses(){
        val now=activity("2026-12-16",1.1)
        val old=activity("2026-12-14",1.1)
        val rides=listOf(old,now,now.copy(id=now.id+1),old.copy(trail=0))
        val result=routeHistory(now,rides){if(it==old.id)line(2000) else line(1500)}
        assertEquals(old,result.matches.single().ride)
        assertEquals(15000L,result.current.splits.first())
    }
}
