package cn.ridge.mtb

import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class AlongForecastTest {
    private val start=LocalDateTime.of(2026,12,31,9,0)
    private fun preview(t:Trail)=AlongForecast(SampleWeather.create(t,start))
    @Test fun demoUsesSegmentTimesAndClosestActualHour(){
        val forecast=preview(trails[0])
        val peak=forecast.at(8.1,start)
        assertEquals("青岚峰",peak.place.name)
        assertEquals("09:45",peak.arrival.routeClock(start))
        assertEquals("10:00",peak.reading!!.hourText)
        val north=forecast.at(12.4,start.plusHours(4))
        assertEquals("北坡林道",north.place.name)
        assertEquals("14:05",north.arrival.routeClock(start))
        assertEquals("14:00",north.reading!!.hourText)
    }
    @Test fun everyTrailKeepsDirectionAndTimeAcrossMidnight(){
        for(t in trails){
            val f=preview(t)
            val depart=start.withHour(23).withMinute(55)
            var previous=depart
            for(i in 0..(t.km*10).roundToInt()){
                val result=f.at(i/10.0,depart)
                assertFalse(result.arrival.isBefore(previous))
                assertNotNull(result.reading)
                previous=result.arrival
            }
            assertEquals(depart.plusMinutes(t.minutes.toLong()),previous)
            assertTrue(previous.routeClock(start).startsWith("明天"))
            assertEquals("起点",f.at(-1.0,depart).place.name)
            assertEquals("终点",f.at(t.km+1,depart).place.name)
        }
    }
    @Test fun missingSamplesAreNeverFilledFromUnrelatedHours(){
        val f=preview(trails.first())
        assertNull(f.at(8.1,start.plusDays(10)).reading)
        assertNull(nearestHour(start,emptyMap()))
        val h=f.initial.now
        assertNull(nearestHour(start.plusHours(1),mapOf(start to h)))
        assertSame(h,nearestHour(start.plusMinutes(29),mapOf(start to h)))
    }
    @Test fun reportsUseRouteDistanceAndDoNotWrapAroundLoops(){
        fun report(pos:Float?)=Report("","","",0L,marker=pos)
        val r=listOf(report(null),report(.05f),report(.051f),report(.99f))
        assertEquals(listOf(r[1]),nearbyConditions(r,0.0,10.0))
        assertEquals(listOf(r.last()),nearbyConditions(r,10.0,10.0))
    }
}
