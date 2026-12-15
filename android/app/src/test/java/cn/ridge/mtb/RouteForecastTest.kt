package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class RouteForecastTest {
    private val epoch=1797249600L
    private fun row(value:(Int)->String)=(0..27).joinToString(",",prefix="[",postfix="]",transform=value)
    private val json="""
    {"timezone":"Asia/Shanghai","retrieved":$epoch,
    "hourly_units":{"time":"unixtime","temperature_2m":"°C","weather_code":"wmo code","wind_speed_10m":"km/h","wind_direction_10m":"°","wind_gusts_10m":"km/h","precipitation":"mm","precipitation_probability":"%","is_day":""},
    "hourly":{"time":${row{(epoch+3600L*it).toString()}},"temperature_2m":${row{(18-it).toString()}},
    "precipitation":${row{if(it==1)"2.1" else "0"}},"precipitation_probability":${row{if(it==1)"78" else "null"}},
    "weather_code":${row{"95"}},"wind_direction_10m":${row{"359"}},
    "wind_speed_10m":${row{"11"}},"wind_gusts_10m":${row{(it+16).toString()}},"is_day":${row{"0"}}}}
    """
    private fun read(raw:String=json,delta:Long=600L)=RouteWeatherApi.parse(raw,Instant.ofEpochSecond(epoch+delta))
    @Test fun onlyRoundedGridIsTransmitted(){
        val grid=Fix(24.46584,-118.13114,150.0,6f,0,0).forecastCell()
        assertEquals("""{"latE2":2447,"lonE2":-11813}""",grid.payload())
    }
    @Test fun localZoneAndForwardPrecipitationInterval(){
        val data=read()
        val h=data.hours.first()
        assertEquals(24,data.hours.size)
        assertEquals(20,h.at.hour)
        assertEquals("20:00–21:00",h.interval)
        assertEquals("北风",h.direction)
        assertEquals("雷暴",h.condition)
        assertEquals(78,h.chance)
        assertEquals(2.1,h.rain!!,.001)
        assertEquals(17.0,h.gust!!,.001)
        assertEquals(18.0,h.temperature!!,.001)
        assertNull(data.hours[1].chance)
    }
    @Test fun cacheSpanningHourBoundarySkipsOldData(){
        val first=read(delta=3600).hours.first()
        assertEquals(21,first.at.hour)
        assertEquals(0.0,first.rain!!,.0)
    }
    @Test fun staleAndMixedUnitForecastsCannotBeShown(){
        assertThrows(IllegalArgumentException::class.java){read(delta=8600)}
        assertThrows(IllegalArgumentException::class.java){read(json.replace("km/h","m/s"))}
        assertThrows(IllegalArgumentException::class.java){read(json.replace(epoch.toString()+",","0,"))}
    }

    @Test fun directionsDistinguishSourceFromDestinationAndCalm(){
        val hour=read().hours.first()
        assertEquals("北风",hour.direction)
        assertEquals(179,hour.downwindDegrees)
        assertEquals(90,hour.copy(from=270).downwindDegrees)
        assertEquals("静风",hour.copy(wind=0.0).direction)
        assertNull(hour.copy(wind=0.0).downwindDegrees)
        assertNull(hour.copy(wind=null).downwindDegrees)
        assertNull(hour.copy(from=null).downwindDegrees)
        assertEquals("—",hour.copy(wind=null).direction)
    }

    @Test fun hourlySymbolFollowsCodeAndHandlesSnowAndUnknowns(){
        val hour=read().hours.first()
        assertEquals(Sky.Clear,hour.copy(code=0).sky)
        assertEquals(Sky.Overcast,hour.copy(code=3).sky)
        assertEquals(Sky.Rain,hour.copy(code=65).sky)
        assertEquals(Sky.Showers,hour.copy(code=82).sky)
        assertEquals("大雪",hour.copy(code=75).condition)
        assertNull(hour.copy(code=null).sky)
    }

    @Test fun weatherCellsFollowActualRouteDistance(){
        for(route in mappedTrails){
            val track=java.io.File("src/main/assets/route-"+route.id+".gpx").inputStream().use{TrackGeometry(readGpx(it))}
            val origin=track.cursor(0f)!!.forecastCell()
            val halfway=track.cursor(.5f)!!.forecastCell()
            assertNotEquals(origin,halfway)
            assertEquals(origin,track.fixes.first().forecastCell())
            assertEquals(track.fixes.last().forecastCell(),track.cursor(1f)!!.forecastCell())
        }
    }
}
