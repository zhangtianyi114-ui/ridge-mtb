package cn.ridge.mtb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.ZonedDateTime
import kotlin.math.roundToInt
import kotlin.math.sin

class ParkTrailTest {
    private val kind=CatalogKind.TRAILS
    private val start=Instant.parse("2026-12-15T00:00:00Z")
    private val expires=Instant.parse("2026-12-25T16:00:00Z")
    private val basic="""{"id":"101","name":"测试线","city":"测试市","difficulty":4,"ascentM":6,"publishedAt":"2026-12-15T00:00:00Z""""
    private val coords=listOf("[30000000,120000000,1125]","[30001000,120000000,1000]","[30002000,120000000,null]")
    private fun document(points:List<String> = coords,distance:Int=222,condition:String="open",
                         advisory:String="测试开放",detail:Boolean=true):String {
        val track=if(detail)""","points":[${points.joinToString()}],"description":"仅供测试"""" else ""
        return """$basic,"park":"测试车场","distanceM":$distance,"status":"$condition","checkedAt":"$start","validUntil":"$expires","advisory":"$advisory","samples":${points.size}$track}"""
    }
    private fun row(json:String=document())=PublicCatalog.decodeDetail(kind,101,json) as CatalogRow.Trail

    @Test fun parkFilterIsScopedToPublicTrailList(){
        assertTrue(PublicCatalog.endpoint(kind,parksOnly=true).endsWith("/v1/trails?park=1"))
        assertTrue(PublicCatalog.endpoint(kind,101,parksOnly=true).endsWith("/v1/trails?park=1&cursor=101"))
        assertTrue(PublicCatalog.endpoint(kind,id=101).endsWith("/v1/trails/101"))
        assertTrue(runCatching{PublicCatalog.endpoint(CatalogKind.POSTS,parksOnly=true)}.isFailure)
        assertTrue(runCatching{PublicCatalog.endpoint(kind,id=101,parksOnly=true)}.isFailure)
        assertTrue(runCatching{PublicCatalog.endpoint(kind,-2,parksOnly=true)}.isFailure)
    }
    @Test fun mixedLegacyAndLicensedListsKeepTheirOwnIdentityAndExpiry(){
        val legacy="""$basic,"distanceM":222,"park":null,"points":null,"samples":null,"validUntil":null}""".replace("101","100")
        val page=PublicCatalog.decodePage(kind,"""{"items":[${document(detail=false)},$legacy],"nextCursor":"100"}""")
        val newest=page.rows.first()
        assertEquals(100L,page.next)
        assertNull(newest.parkInfo!!.track)
        assertEquals(3,newest.parkInfo!!.samples)
        assertTrue(newest.visibleInCatalog(expires.minusNanos(1),true))
        assertFalse(newest.visibleInCatalog(expires,true))
        assertFalse(newest.visibleInCatalog(expires,false))
        assertTrue(page.rows.last().visibleInCatalog(expires,false))
        assertFalse(page.rows.last().visibleInCatalog(start,true))
        assertNull(PublicCatalog.decodeDetail(kind,100,legacy).parkInfo)
    }
    @Test fun openNeedsConnectionRecentCheckAndCurrentPermission(){
        val park=row().park!!
        val week=start.plusSeconds(168*3600L)
        assertEquals(ParkCondition.OPEN,park.conditionAt(start,true))
        assertEquals(ParkCondition.OPEN,park.conditionAt(week.minusNanos(1),true))
        assertEquals(ParkCondition.UNKNOWN,park.conditionAt(week,true))
        assertEquals(ParkCondition.UNKNOWN,park.conditionAt(start.minusMillis(1),true))
        assertEquals(ParkCondition.UNKNOWN,park.conditionAt(start,false))
        assertFalse(park.notice(week,true).contains(park.advisory))
        assertFalse(park.notice(start,false).contains(park.advisory))
        assertEquals("",park.notice(expires,true))
        assertEquals(ParkCondition.UNKNOWN,row(document(condition="maintenance",advisory="")).park!!.conditionAt(start,true))
    }
    @Test fun closurePersistsOfflineAndAfterAWeekButNeverAfterExpiry(){
        val park=row(document(condition="closed",advisory="测试封闭")).park!!
        assertEquals(ParkCondition.CLOSED,park.conditionAt(expires.minusSeconds(1),false))
        assertEquals("测试封闭",park.notice(expires.minusSeconds(1),false))
        assertEquals(ParkCondition.UNKNOWN,park.conditionAt(expires,true))
        assertEquals("",park.notice(expires,false))
    }
    @Test fun e6AndDecimetresPreserveOrderAndMissingHeights(){
        val track=row().park!!.track!!
        val path=track.path
        assertEquals(3,path.rawCount)
        assertEquals(30.0,path.fixes.first().lat,0.0)
        assertEquals(120.0,path.fixes.last().lon,0.0)
        assertEquals(30.002,path.fixes.last().lat,0.0)
        assertEquals(112.5,path.fixes.first().altitude!!,0.0)
        assertNull(path.fixes.last().altitude)
        assertNull(track.elevation!!.altitudeAt(path,.75f))
        assertEquals(path.cursor(.25f)!!.altitude!!,track.elevation.altitudeAt(path,.25f)!!,.001)
        val flat=row(document(coords.map{it.substringBeforeLast(",")+",null]"})).park!!.track!!
        assertNull(flat.elevation)
        assertTrue(flat.path.meters>0.0)
    }
    @Test fun malformedGeometryAndIncompleteMetadataNeverBecomeUsableTracks(){
        val invalid=listOf(
            document().replace("30000000","85051129"),
            document().replace("120000000","180000001"),
            document().replace("1125","-5001"),
            document().replace("1125","90001"),
            document().replace("1125","12.5"),
            document().replace("1125","\"1125\""),
            document().replace("测试车场",""),
            document().replace("validUntil","irrelevant"),
            document().replace("\"samples\":3","\"samples\":4"),
            document().replace(",1125]","]"),
            document(distance=223),
            document(points=coords.take(1)),
            document(points=listOf("[0,179999900,null]","[0,-179999900,null]"),distance=22),
            document(points=listOf("[0,0,null]","[0,9000,null]"),distance=1001),
            document(points=listOf("[0,0,null]","[0,89,null]"),distance=10)
        )
        invalid.forEachIndexed{i,raw->assertTrue("case $i",runCatching{row(raw)}.isFailure)}
    }
    @Test fun maximumSupportedTrackFitsWithinExistingResponseLimit(){
        val points=(0..4999).map{"[${30000000+it},120000000,1010]"}
        val data=document(points,556)
        assertTrue(data.length<262144)
        assertEquals(5000,row(data).park!!.track!!.path.rawCount)
        assertTrue(runCatching{row(document(points+points.last(),556))}.isFailure)
    }
    @Test fun browserFixtureProducesSameDistanceChartAndForecastLocations(){
        // Mirror the 201 synthetic samples entered through the isolated console.
        val points=(0..200).map{i->
            val lat=30.62-.000033*i+.00042*sin(i*.15)
            val lon=119.72+.000055*i+.00138*sin(i/23.0)+.00032*sin(i/5.6)
            val altitude=515-i*.72+6*sin(i/12.0)
            "[${(lat*1e6).roundToInt()},${(lon*1e6).roundToInt()},${(altitude*10).roundToInt()}]"
        }
        val park=row(document(points,1853)).park!!
        val track=park.track!!
        assertEquals(201,track.path.rawCount)
        assertEquals(1853,track.path.meters.roundToInt())
        for(i in 0..100){
            val position=i/100f
            assertEquals(track.path.cursor(position)!!.altitude!!,track.elevation!!.altitudeAt(track.path,position)!!,.0001)
        }
        val sites=weatherSites(track.path)
        assertTrue(sites.isNotEmpty())
        val cells=sites.map{track.path.cursor(it)!!.forecastCell()}
        assertEquals(cells.size,cells.distinct().size)
    }
    @Test fun parkWeatherUsesOneHourForTheEntireLineAndRetainsRainWindAndGust(){
        val time=ZonedDateTime.parse("2026-12-15T23:00+08:00")
        val hours=(0L..2).map{i->RouteHour(time.plusHours(i),8.0,3,true,.8,48,11.1,27.2,270)}
        val forecast=RouteForecast(time,hours)
        val slot=departureSlots(hours,time.plusMinutes(58).toInstant(),0).first()
        assertEquals(slot.departure,slot.finish)
        val h=slot.at(forecast,1f)
        assertSame(slot.at(forecast,0f),h)
        assertEquals("48%",h.mapReading(WeatherMode.Rain,true))
        assertEquals("27.2 km/h",h.mapReading(WeatherMode.Wind,true))
        assertEquals("11.1 km/h",h.mapReading(WeatherMode.Wind,false))
        assertEquals(90,h!!.downwindDegrees)
        assertEquals(.8,h.rain!!,0.0)
    }
    @Test fun refreshingStatusDoesNotReplaceIdenticalMapButReloadsChangedTracks()=runBlocking{
        val current=row()
        val closed=refreshCatalogDetail(current){row(document(condition="closed",advisory="维护中"))}
        assertSame(current.park!!.track,closed.row!!.parkInfo!!.track)
        assertEquals(ParkCondition.CLOSED,closed.row.parkInfo!!.conditionAt(start,true))
        val changed=refreshCatalogDetail(current){row(document().replace("1125","1130"))}
        assertNotSame(current.park.track,changed.row!!.parkInfo!!.track)
    }
    @Test fun timeoutKeepsOnlyUnverifiedPreviewWithdrawalAndBadDataClearIt()=runBlocking{
        val current=row()
        val timeout=refreshCatalogDetail(current){throw IOException()}
        assertSame(current,timeout.row)
        assertTrue(timeout.error.isNotBlank())
        assertEquals(ParkCondition.UNKNOWN,timeout.row!!.parkInfo!!.conditionAt(start,timeout.error.isBlank()))
        val removed=refreshCatalogDetail(current){throw CatalogUnavailable()}
        assertNull(removed.row)
        assertTrue(removed.error.isNotBlank())
        assertNull(refreshCatalogDetail(current){row(document(distance=123))}.row)
        val cancelled=runCatching{refreshCatalogDetail(current){throw CancellationException()}}
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
    }
}
