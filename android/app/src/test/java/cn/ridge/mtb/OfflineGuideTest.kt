package cn.ridge.mtb

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs

class OfflineGuideTest {
    private fun fix(x:Double,y:Double=0.0,split:Boolean=false)=
        Fix(y/111195.0,x/111195.0,null,4f,0,0,startSegment=split)

    @Test fun beforeFirstGpsFixShowGuideWithoutAddingDistance(){
        val guide=listOf(fix(500.0),fix(700.0),fix(700.0,500.0))
        val ref=guide.first()
        val plan=project(guide,reference=ref)
        val ride=project(emptyList(),reference=ref)
        val frame=OfflineFrame(ride,plan)
        assertTrue(ride.nodes.isEmpty())
        assertTrue(ride.cumulative.isEmpty())
        assertNull(ride.visibleEnd(1f))
        assertEquals(200f,frame.spanX,.01f)
        assertEquals(500f,frame.spanY,.01f)
        assertEquals(100f,frame.center.x,.01f)
        assertEquals(-250f,frame.center.y,.01f)
        val coarse=fix(640.0,10.0).copy(accuracy=92f)
        assertEquals(plan.locate(coarse),ride.locate(coarse))
        assertNotEquals(Offset.Zero,ride.locate(coarse))
    }

    @Test fun actualAndPlannedSegmentsStaySeparateAndUseSameScale(){
        val origin=fix(0.0)
        val raw=listOf(origin,fix(60.0),fix(105.0,0.0,true),fix(125.0))
        val ride=project(raw,reference=origin)
        val plan=project(listOf(fix(-120.0,100.0),fix(60.0),fix(230.0,0.0,true),fix(230.0,-150.0)),reference=origin)
        val frame=OfflineFrame(ride,plan)
        assertEquals(ride.nodes[1],plan.nodes[1])
        assertEquals(setOf(2),ride.splits)
        assertEquals(setOf(2),plan.splits)
        assertEquals(80.0,ride.cumulative.last(),.01)
        assertEquals(80.0,TrackGeometry(raw).meters,.01)
        assertEquals(350f,frame.spanX,.01f)
        assertEquals(250f,frame.spanY,.01f)
        assertEquals(125f,OfflineFrame(ride,null).spanX,.01f)
    }

    @Test fun everyBundledGuideFitsAlongsideASeparateRide(){
        mappedTrails.forEach { route->
            val points=File("src/main/assets/route-${route.id}.gpx").inputStream().use{readGpx(it)}
            val origin=points.first().copy(lat=points.first().lat+.05)
            val ride=project(listOf(origin,origin.copy(lon=origin.lon+.05,startSegment=false)),reference=origin)
            val plan=project(points,reference=origin)
            val frame=OfflineFrame(ride,plan)
            for(p in ride.nodes+plan.nodes){
                assertTrue(abs(p.x-frame.center.x)<=frame.spanX/2+.01f)
                assertTrue(abs(p.y-frame.center.y)<=frame.spanY/2+.01f)
            }
            assertEquals(ride.locate(points.first()),plan.nodes.first())
            assertEquals(ride.locate(points.last()),plan.nodes.last())
        }
    }
}
