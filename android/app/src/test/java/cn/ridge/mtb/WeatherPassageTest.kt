package cn.ridge.mtb

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class WeatherPassageTest {
    private val start=ZonedDateTime.parse("2026-12-15T23:00:00+08:00")
    private val hours=(0L..3L).map{n->
        RouteHour(start.plusHours(n),n.toDouble(),3,true,.8,45,11.1,27.2,270)
    }

    @Test fun startNowUsesMinutesAndCrossesMidnight(){
        val trips=departureSlots(hours,start.plusMinutes(46).toInstant(),52)
        assertEquals(4,trips.size)
        val trip=trips.first()
        assertEquals("23:46",trip.departure.localLabel(start))
        assertEquals("明天 00:12",trip.arrival(.5f).localLabel(start))
        assertEquals("明天 00:38",trip.finish.localLabel(start))
        assertEquals("明天 02:52",trips.last().finish.localLabel(start))
    }

    @Test fun gridLookupRequiresCorrectTimeAndLocation(){
        val trip=WeatherPassage(start.plusMinutes(55),52)
        val data=RouteForecast(start,hours)
        assertSame(hours[0],trip.at(data,0f))
        assertSame(hours[1],trip.at(data,.5f))
        assertNull(trip.at(null,.5f))
        assertNull(trip.at(data.copy(hours=hours.take(1)),1f))
    }

    @Test fun noOutOfWindowArrivalsAndNoStaleDepartures(){
        assertTrue(departureSlots(hours,start.toInstant(),240).isEmpty())
        assertTrue(departureSlots(hours,start.plusHours(4).toInstant(),20).isEmpty())
        assertTrue(departureSlots(emptyList(),start.toInstant(),70).isEmpty())
        assertEquals(2,departureSlots(hours,start.plusHours(1).toInstant(),60).size)
    }

    @Test fun windAndGustAreDistinctAndNullNeverReadsAsCalm(){
        val h=hours.first()
        assertEquals("11.1 km/h",h.mapReading(WeatherMode.Wind,false))
        assertEquals("27.2 km/h",h.mapReading(WeatherMode.Wind,true))
        assertEquals("—",h.copy(gust=null).mapReading(WeatherMode.Wind,true))
        assertEquals("—",h.copy(chance=null).mapReading(WeatherMode.Rain,true))
        assertEquals("45%",h.mapReading(WeatherMode.Rain,true))
    }
}
