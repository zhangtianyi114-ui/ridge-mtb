package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.StringWriter

class GeometryTest {
    private fun point(x:Double,split:Boolean=false)=Fix(0.0,x,null,3f,500,500,startSegment=split)
    private fun read(text:String)=readGpx(text.byteInputStream())
    private val points=listOf(point(1.0,true),point(1.001),point(2.0,true),point(2.001))
    @Test fun gpxRoundTripKeepsPausesAndCoordinates(){
        val buf=StringWriter()
        writeGpx(buf,points)
        val data=read(buf.toString())
        assertEquals(points.map{it.lon},data.map{it.lon})
        assertEquals(points.map{it.startSegment},data.map{it.startSegment})
        val g=TrackGeometry(data)
        assertEquals(listOf(0..1,2..3),g.lines)
        assertEquals(222.39,g.meters,.02)
        assertEquals(1.0005,g.cursor(.25f)!!.lon,.000001)
        assertTrue(g.cursor(.5f)!!.lon !in 1.002..1.999)
        assertEquals(2.0005,g.cursor(.75f)!!.lon,.000001)
        assertEquals(data.last(),g.cursor(1f))
    }
    @Test fun sampleUsesTheSameLineOnDeviceAndOnMapbox(){
        val sample=File("src/main/assets/dongping-demo.gpx").inputStream().use{readGpx(it)}
        assertEquals(167,sample.size)
        val data=TrackGeometry(sample)
        assertEquals(1,data.lines.size)
        assertTrue(data.meters in 2450.0..2470.0)
        val map=MapPath(data)
        assertEquals(sample.size,map.line!!.coordinates().single().size)
        assertEquals(sample.first().lon,map.points.first().longitude(),.0000001)
        assertEquals(sample.first().lat,map.points.first().latitude(),.0000001)
        assertEquals(data.meters,project(sample).cumulative.last().toDouble(),3.0)
    }
    @Test fun isolatedFixesNeverCreateFictitiousLines(){
        val gap=TrackGeometry(points+point(3.0,true))
        assertEquals(2,MapPath(gap).line!!.coordinates().size)
        val isolated=TrackGeometry(listOf(point(1.0),point(2.0,true)))
        assertNull(MapPath(isolated).line)
        assertEquals(0.0,isolated.meters,0.0)
        assertNull(TrackGeometry(emptyList()).cursor(.5f))
        assertNull(MapPath(TrackGeometry(emptyList())).line)
    }
    @Test fun crossingTheDateLineUsesShortArc(){
        val g=TrackGeometry(listOf(point(179.99),point(-179.99)))
        assertTrue(g.meters in 2200.0..2240.0)
        assertEquals(180.0,kotlin.math.abs(g.cursor(.5f)!!.lon),.000001)
    }
    @Test fun longHighLatitudeReplayFollowsTheGreatCircle(){
        val start=Fix(70.0,0.0,100.0,3f,0,0)
        val end=Fix(70.0,90.0,300.0,3f,1,1)
        val geometry=TrackGeometry(listOf(start,end))
        val cursor=geometry.cursor(.5f)!!
        assertEquals(75.567245,cursor.lat,.000001)
        assertEquals(45.0,cursor.lon,.001)
        assertEquals(200.0,cursor.altitude!!,.001)
        assertEquals(.5,geoDistance(start,cursor)/geometry.meters,.00001)
        assertEquals(end,geometry.cursor(1f))
        assertEquals(start,geometry.cursor(0f))
        assertEquals(start,geometry.cursor(Float.NaN))
    }
    @Test fun zeroLengthRemoteSegmentDoesNotAffectOverviewButRawSamplesRemain(){
        val local=listOf(point(118.01,true),point(118.011))
        val remote=listOf(point(-122.0,true),point(-122.0))
        val resumed=listOf(point(118.012,true),point(118.013))
        val raw=local+remote+resumed
        val geometry=TrackGeometry(raw)
        assertEquals(local+resumed,geometry.fixes)
        assertEquals(2,geometry.lines.size)
        assertEquals(222.39,geometry.meters,.02)
        val output=StringWriter()
        writeGpx(output,raw)
        val imported=read(output.toString())
        assertEquals(raw.map{it.lon},imported.map{it.lon})
        assertEquals(raw.map{it.startSegment},imported.map{it.startSegment})
        assertEquals(geometry.fixes,displayAnalysis(rideSeries(Ride(44L),raw)).map{it.gps})
        assertEquals(geometry.fixes,displayFixes(raw,true))
        val paused=TrackGeometry(local+remote)
        assertEquals(local,paused.fixes)
        assertEquals(remote.last(),paused.latest)
        assertEquals(local+remote.last().copy(startSegment=true),paused.following)
        assertEquals(paused.following,displayFixes(local+remote,true))
        val plot=project(paused.following,includeLatest=true)
        assertEquals(2,plot.nodes.lastIndex)
        assertTrue(2 in plot.splits)
        assertEquals(paused.meters,plot.cumulative.last().toDouble(),.001)
        assertEquals(1,TrackGeometry(remote).fixes.size)
        assertNull(MapPath(TrackGeometry(remote)).line)
    }
    @Test fun returningToStartDoesNotDiscardMovingSegment(){
        val raw=listOf(point(118.0,true),point(118.001),point(118.0))
        assertEquals(raw,displayFixes(raw))
        assertTrue(TrackGeometry(raw).meters>200.0)
    }
    @Test fun sliderSelectsTheResumedLegAtTheExactPause(){
        val data=TrackGeometry(listOf(point(0.0,true),point(.005),point(1.0,true),point(1.001)))
        val cut=(data.distances[1]/data.meters).toFloat()
        assertEquals(2,data.indexAt(cut))
        assertEquals(data.fixes[2],data.cursor(cut))
        assertTrue(data.cursor(Math.nextDown(cut))!!.lon<.006)
    }
    @Test fun polarAndAntipodalArcsAreFiniteAndProportional(){
        for((a,b) in listOf(
            point(0.0).copy(lat=90.0) to point(80.0).copy(lat=89.0),
            point(0.0).copy(lat=20.0) to point(180.0).copy(lat=-20.0),
            point(179.99).copy(lat=68.0) to point(-179.89).copy(lat=68.0),
            point(120.0).copy(lat=32.0) to point(120.0000001).copy(lat=32.0000001)
        )){
            val data=TrackGeometry(listOf(a,b))
            for(p in listOf(.1f,.25f,.5f,.75f,.9f)){
                val cursor=data.cursor(p)!!
                assertTrue(cursor.lat in -90.0..90.0 && cursor.lon in -180.0..180.0)
                assertEquals(data.meters*p,geoDistance(a,cursor),.0001)
            }
        }
    }
    @Test fun routeAndTrackInputCanBeMixed(){
        val data=read("""<gpx xmlns="http://www.topografix.com/GPX/1/1">
            <rte><rtept lat="10" lon="2"/><rtept lat="11" lon="2"/></rte>
            <trk><trkseg><trkpt lat="11" lon="3"/><trkpt lat="11" lon="4"/></trkseg></trk>
        </gpx>""")
        assertEquals(listOf(true,false,true,false),data.map{it.startSegment})
        assertEquals(2,TrackGeometry(data).lines.size)
    }
    @Test fun invalidOrExcessiveInputFailsAsAWhole(){
        val xml="""<gpx><trk><trkseg><trkpt lat="10" lon="2"/><trkpt lat="11" lon="2"/></trkseg></trk></gpx>"""
        for(doc in listOf("<gpx/>",xml.replace("11","91"),xml.replace("11","NaN"),
            "<!DOCTYPE gpx>"+xml,xml.replace("11","10"),xml.replace("lat=","invalid="))){
            assertTrue(runCatching{read(doc)}.isFailure)
        }
        assertTrue(runCatching{readGpx(xml.byteInputStream(),maxBytes=20)}.isFailure)
        assertTrue(runCatching{readGpx(xml.byteInputStream(),maxPoints=1)}.isFailure)
    }
    @Test fun remoteIsolatedFixDoesNotZoomTheTrackOutToTheEntireGlobe(){
        val stale=point(-122.0,true)
        val local=listOf(point(118.01,true),point(118.011),point(118.012))
        val raw=listOf(stale)+local+point(-75.0,true)
        val geometry=TrackGeometry(raw)
        val map=MapPath(geometry)
        assertEquals(5,geometry.rawCount)
        assertEquals(local,geometry.fixes)
        assertEquals(local.first(),geometry.cursor(0f))
        assertEquals(local.last(),geometry.cursor(1f))
        assertEquals(raw.last(),geometry.latest)
        assertEquals(local.map{it.lon},map.points.map{it.longitude()})
        assertTrue(project(raw).right-project(raw).left in 220f..225f)
        assertEquals(4,project(raw,includeLatest=true).nodes.size)
        assertEquals(5,raw.size)
    }
    @Test fun singletonsBetweenSegmentsKeepTheBreakAndAllRawPoints(){
        val raw=points.take(2)+point(-110.0,true)+points.takeLast(2)
        val geometry=TrackGeometry(raw)
        assertEquals(listOf(0..1,2..3),geometry.lines)
        assertEquals(222.39,geometry.meters,.02)
        assertEquals(2,MapPath(geometry).line!!.coordinates().size)
        val out=StringWriter()
        writeGpx(out,raw)
        assertEquals(raw.map{it.lon},read(out.toString()).map{it.lon})
        assertEquals(listOf(raw.last()),displayFixes(listOf(raw.first(),raw.last().copy(startSegment=true))).map{it.copy(startSegment=false)})
    }
    @Test fun speedColorsAndProjectedCoordinatesStayAlignedAfterPauses(){
        val raw=listOf(point(-122.0,true))+points.take(2)+point(150.0,true)+points.takeLast(2)+point(-75.0,true)
        val series=rideSeries(Ride(44L),raw)
        val view=displayAnalysis(series)
        val route=TrackGeometry(raw)
        assertEquals(7,series.size)
        assertEquals(route.fixes,view.map{it.gps})
        assertEquals(view.size,project(view.mapNotNull{it.gps}).nodes.size)
        assertEquals(route.meters,view.last().meters,.000001)
        assertEquals(route.fixes+raw.last(),route.following)
        assertEquals(raw.last(),route.following.last())
        assertEquals(2,route.lines.size)
        assertEquals(listOf(true,false,true,false),view.map{it.split})
        assertEquals(listOf(view.last()),displayAnalysis(listOf(view.first(),view.last().copy(split=true))).map{it.copy(split=false)})
    }
}
