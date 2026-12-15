package cn.ridge.mtb

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class WeatherPlotTest {
    private val start=ZonedDateTime.of(2026,12,15,23,0,0,0,ZoneId.of("Asia/Shanghai"))
    private val hours=List(24){i->
        RouteHour(start.plusHours(i.toLong()),-2.0,1,true,.2,65,11.0,20.0,20)
    }
    private val forecast=RouteForecast(start.plusMinutes(45),hours)
    private val cell=ForecastCell(3024,12012)

    @Test fun flatNegativeTemperaturesStayVisibleAndMissingSamplesStayGaps(){
        val series=hours.toMutableList()
        series[10]=series[10].copy(temperature=null)
        val plot=WeatherPlot(series,WeatherMode.Sky)
        assertEquals(.5f,plot.line[0])
        assertNull(plot.line[10])
        assertTrue(plot.overlay.all{it==null})
        assertFalse(WeatherPlot(series.map{it.copy(temperature=null)},WeatherMode.Sky).hasValues)
    }

    @Test fun hourlyChanceAndAmountUseIndependentAxes(){
        val series=hours.toMutableList()
        series[0]=series[0].copy(rain=0.0,chance=100)
        series[1]=series[1].copy(rain=null,chance=38)
        series[2]=series[2].copy(rain=2.5,chance=null)
        val plot=WeatherPlot(series,WeatherMode.Rain)
        assertEquals(0f,plot.line[0])
        assertEquals(1f,plot.overlay[0])
        assertNull(plot.line[1])
        assertEquals(.38f,plot.overlay[1])
        assertEquals(1f,plot.line[2])
        assertNull(plot.overlay[2])
        assertTrue(WeatherPlot(series.map{it.copy(rain=null)},WeatherMode.Rain).hasValues)
    }

    @Test fun windScalePreservesSustainedPeaksWhenGustIsMissingOrLower(){
        val series=hours.toMutableList()
        series[1]=series[1].copy(wind=27.0,gust=20.0)
        series[2]=series[2].copy(wind=26.0,gust=null)
        val plot=WeatherPlot(series,WeatherMode.Wind)
        assertEquals(30.0,plot.high,.001)
        assertEquals(.9f,plot.line[1])
        assertTrue(plot.overlay[1]!!<plot.line[1]!!)
        assertNull(plot.overlay[2])
    }

    @Test fun selectedHourMatchesFingerAcrossMidnightAndAtBothEdges(){
        val plot=WeatherPlot(hours,WeatherMode.Sky)
        assertEquals(0,plot.indexAt(-.4f))
        assertEquals(23,plot.indexAt(1.3f))
        for(i in hours.indices)assertEquals(i,plot.indexAt(i/23f))
        assertEquals(0,plot.ticks.first())
        assertEquals(23,plot.ticks.last())
        assertEquals("00:00",plot.hours[plot.indexAt(1f/23)].label)
    }

    @Test fun staleFallbackNeverSubstitutesThePreviousHourOrInventsANewLastHour(){
        val now=start.plusHours(1).toInstant()
        assertFalse(forecast.covers(now))
        val partial=forecast.remaining(now)!!
        assertEquals(23,partial.hours.size)
        assertEquals("00:00",partial.hours.first().label)
        assertEquals(hours.last(),partial.hours.last())
        assertNull(forecast.remaining(forecast.retrieved.toInstant().plusSeconds(3601)))
        assertNull(forecast.remaining(start.toInstant().minusSeconds(1)))
        assertNull(forecast.remaining(Instant.EPOCH))
    }

    @Test fun cardAndSheetShareOneFetchEvenWhenCardLeaves()=runBlocking{
        val gate=CompletableDeferred<Unit>()
        var count=0
        val cache=PublicForecastCache({forecast.retrieved.toInstant()},this){
            count++
            gate.await()
            forecast
        }
        val card=async{cache.load(cell)}
        yield()
        val sheet=async{cache.load(cell)}
        card.cancelAndJoin()
        gate.complete(Unit)
        assertSame(forecast,sheet.await())
        assertSame(forecast,cache.load(cell))
        assertEquals(1,count)
    }

    @Test fun separateCellsDoNotBlockAndFailureCanBeRetried()=runBlocking{
        val gate=CompletableDeferred<Unit>()
        val other=ForecastCell(cell.latE2,cell.lonE2+8)
        val cache=PublicForecastCache({forecast.retrieved.toInstant()},this){
            if(it==cell)gate.await()
            forecast
        }
        val slow=async{cache.load(cell)}
        yield()
        try {
            assertSame(forecast,withTimeout(2000){cache.load(other)})
            assertNull(cache.peek(cell))
        }finally{gate.complete(Unit)}
        assertSame(forecast,slow.await())
    }

    @Test fun failedRefreshKeepsOnlySameCellWithRemainingSlotsAndExpires()=runBlocking{
        var now=forecast.retrieved.toInstant()
        var calls=0
        val cache=PublicForecastCache({now}){
            calls++
            if(calls==2)throw IOException("offline")
            forecast
        }
        assertSame(forecast,cache.load(cell))
        now=start.plusHours(1).toInstant()
        assertTrue(runCatching{cache.load(cell)}.exceptionOrNull() is IOException)
        assertEquals(23,cache.peek(cell)!!.hours.size)
        assertNull(cache.peek(ForecastCell(3025,12012)))
        now=now.plusSeconds(3600)
        assertNull(cache.peek(cell))
        cache.load(cell)
        assertEquals(3,calls)
    }
}
