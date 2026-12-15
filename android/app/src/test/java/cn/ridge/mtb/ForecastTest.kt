package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class ForecastTest {
    private val late=LocalDateTime.of(2026,12,31,23,57)

    @Test fun tenDaysAndHourlyViewsUseIdenticalReadingsAcrossMidnight() {
        for(t in trails) for(site in 0..2) {
            val weather=SampleWeather.create(t,late,site)
            assertEquals(24,weather.next.size)
            assertEquals(10,weather.days.size)
            assertEquals(late.withMinute(0),weather.start)
            assertEquals("今天",dayName(weather.today.date,late))
            assertEquals("明天",dayName(weather.next[1].at,late))
            assertEquals("周六",dayName(weather.days[2].date,late))
            weather.next.forEachIndexed { i,h ->
                assertEquals(weather.start.plusHours(i.toLong()),h.at)
                assertEquals(weather.days[(23+i)/24].hours[h.hour],h)
            }
            weather.days.forEach { day ->
                assertEquals(24,day.hours.size)
                assertEquals(day.hours.sumOf{it.mm},day.amount,.00001)
                assertTrue(day.hours.all { h ->
                    h.temp in day.low..day.high && h.speed<=h.gust && h.mm>=0.0 &&
                    h.from in 0..359 && h.probability in 0..100 && h.humidity in 0..100
                })
            }
        }
    }

    @Test fun differentElevationChangesReadingsAndKeepsSelectedTime() {
        val t=trails[1]
        val valley=SampleWeather.create(t,late,0)
        val peak=SampleWeather.create(t,late,2)
        assertEquals(t.low,valley.elevation)
        assertEquals(t.high,peak.elevation)
        assertEquals(peak.now.at,valley.now.at)
        assertTrue(peak.now.temp<valley.now.temp)
        assertTrue(peak.now.speed>valley.now.speed)
        assertTrue(peak.now.night)
        assertFalse(peak.today.hours[12].night)
    }

    @Test fun windSectorsWrapAndUseFromDirection() {
        val names=listOf("北风","东北风","东风","东南风","南风","西南风","西风","西北风")
        names.forEachIndexed { i,n -> for(offset in -22..22) assertEquals(n,windName(45*i+offset)) }
        assertEquals("北风",windName(719))
        assertEquals("西风",windName(-90))
        assertEquals(0,windLevel(0))
        assertEquals(3,windLevel(19))
        assertEquals(4,windLevel(20))
        assertEquals(12,windLevel(118))
    }

    @Test fun partialDayDoesNotIndexMissingHours(){
        val single=SampleWeather.create(trails[0],late).now.copy(mm=0.0)
        assertEquals(single.state,DailyWeather(listOf(single)).symbol)
    }
}
