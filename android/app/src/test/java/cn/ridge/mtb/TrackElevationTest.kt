package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.StringWriter

class TrackElevationTest {
    private fun fix(x:Double,height:Double?,split:Boolean=false)=
        Fix(0.0,x,height,3f,100L,100L,startSegment=split)
    @Test fun importedElevationMovesWithPhysicalDistance(){
        val src=listOf(fix(1.0,12.5,true),fix(1.001,22.5),fix(1.003,52.5))
        val output=StringWriter()
        writeGpx(output,src)
        val g=TrackGeometry(readGpx(output.toString().byteInputStream()))
        assertEquals(src.map{it.altitude},g.fixes.map{it.altitude})
        assertEquals(30.0,g.cursor(.5f)!!.altitude!!,.0001)
        assertEquals(12.5,ElevationProfile.from(g)!!.min,0.0)
        assertEquals(52.5,ElevationProfile.from(g)!!.max,0.0)
    }
    @Test fun noLineAcrossMissingHeightOrPause(){
        val g=TrackGeometry(listOf(fix(1.0,21.0),fix(1.001,33.0),
            fix(1.002,null),fix(1.003,1000.0),fix(1.008,110.0,true),fix(1.009,97.0)))
        val chart=ElevationProfile.from(g)!!
        assertEquals(listOf(0..1,4..5),chart.spans)
        assertEquals(110.0,chart.max,.0)
        assertNull(g.cursor(.45f)!!.altitude)
        assertTrue(g.cursor(.8f)!!.lon>=1.008)
        assertNull(ElevationProfile.from(TrackGeometry(listOf(fix(1.0,0.0),fix(1.1,null)))))
    }
    @Test fun cursorAndLabelIgnoreHeightsOutsideTheDrawnProfile(){
        val g=TrackGeometry(listOf(fix(1.0,20.0),fix(1.001,30.0),fix(1.002,null),
            fix(1.003,1000.0),fix(1.004,null)))
        val profile=ElevationProfile.from(g)!!
        assertEquals(listOf(0..1),profile.spans)
        assertEquals(20.0,profile.altitudeAt(g,0f)!!,.001)
        assertEquals(30.0,profile.altitudeAt(g,(g.distances[1]/g.meters).toFloat())!!,.001)
        assertNull(profile.altitudeAt(g,(g.distances[3]/g.meters).toFloat()))
        assertNull(profile.altitudeAt(g,.35f))
        assertNull(profile.altitudeAt(g,1f))
    }
    @Test fun isolatedElevationAtEitherEndOrOnResumingNeverShowsAsAChartDot(){
        val data=TrackGeometry(listOf(
            fix(0.0,-9000.0), fix(.001,null), fix(.002,10.0), fix(.003,20.0),
            fix(.1,6000.0,true), fix(.101,null), fix(.102,30.0), fix(.103,40.0),
            fix(.104,null), fix(.105,5000.0)))
        val profile=ElevationProfile.from(data)!!
        assertEquals(listOf(2..3,6..7),profile.spans)
        assertEquals(10.0,profile.min,0.0)
        assertEquals(40.0,profile.max,0.0)
        assertNull(profile.altitudeAt(data,0f))
        assertNull(profile.altitudeAt(data,(data.distances[4]/data.meters).toFloat()))
        assertNull(profile.altitudeAt(data,1f))
        assertEquals(35.0,profile.altitudeAt(data,.6875f)!!,.0001)
    }
    @Test fun profileScrubbingUsesGreatCircleDistanceFraction(){
        val g=TrackGeometry(listOf(
            Fix(70.0,0.0,100.0,3f,0,0),
            Fix(70.0,90.0,300.0,3f,1,1)))
        val p=ElevationProfile.from(g)!!
        assertEquals(200.0,p.altitudeAt(g,.5f)!!,.001)
    }
    @Test fun skipExtensionElevationAndBadValues(){
        val doc="""<gpx><rte><rtept lat="1" lon="0"><ele>-5.5</ele>
          <extensions><ele>2000</ele></extensions></rtept>
          <rtept lat="1" lon="1"><ele>NaN</ele></rtept>
          <rtept lat="1" lon="2"><ele>6.7</ele></rtept></rte></gpx>"""
        assertEquals(listOf(-5.5,null,6.7),readGpx(doc.byteInputStream()).map{it.altitude})
    }
    @Test fun sampleHasOneContinuousProfile(){
        val g=TrackGeometry(File("src/main/assets/dongping-demo.gpx").inputStream().use{readGpx(it)})
        val chart=ElevationProfile.from(g)!!
        assertEquals(listOf(0..166),chart.spans)
        assertTrue(chart.min<chart.max)
    }
    @Test fun longSegmentedRouteKeepsSplitsAndEnds(){
        val g=TrackGeometry(List(50000){i->fix(118.0+i*.00001,40.0+(i%200),i%10000==0)})
        val map=MapPath(g)
        assertEquals(5,map.line!!.coordinates().size)
        assertEquals(5,ElevationProfile.from(g)!!.spans.size)
        assertEquals(g.fixes.last(),g.cursor(1f))
        assertEquals(g.fixes.first(),g.cursor(0f))
        for(i in 0..500)assertTrue(g.cursor(i/500f)!!.altitude!! in 40.0..239.0)
    }
}
