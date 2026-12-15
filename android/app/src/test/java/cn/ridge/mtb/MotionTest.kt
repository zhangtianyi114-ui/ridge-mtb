package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import androidx.compose.ui.geometry.Offset

class MotionTest {
    @Test fun quickPullCommitsButSmallOrReversedMotionCancels(){
        assertFalse(commitPull(12f,1250f))
        assertTrue(commitPull(44f,1240f))
        assertTrue(commitPull(100f,100f))
        assertFalse(commitPull(130f,-710f))
    }
    @Test fun adaptiveSheetStopsRemainOrdered(){
        for(h in listOf(325f,512f,930f,1280f))for(w in listOf(350f,430f,680f)){
            val stops=sheetStops(h,w,180f,106f)
            assertEquals(stops,stops.sorted().distinct())
            assertTrue(stops.first()>=0 && stops.last()<=h)
            assertEquals(0,targetStop(stops.first(),-5000f,stops))
            assertEquals(stops.lastIndex,targetStop(stops.last(),5000f,stops))
        }
        val s=sheetStops(900f,420f,180f,104f)
        assertEquals(3,s.size)
        assertEquals(0,targetStop(s[1],-690f,s))
        assertEquals(2,targetStop(s[1],590f,s))
        assertEquals(1,targetStop(s[1]+5f,80f,s))
    }
    @Test fun playbackSkipsMissingSamples(){
        val p=Plot(listOf(Offset(0f,0f),Offset(10f,0f),Offset(90f,0f),Offset(100f,0f)),setOf(0,2))
        assertEquals(20.0,p.cumulative.last(),.01)
        assertEquals(5f,p.visibleEnd(.25f)!!.second.x,.01f)
        assertEquals(90f,p.visibleEnd(.5f)!!.second.x,.01f)
        assertEquals(95f,p.visibleEnd(.75f)!!.second.x,.01f)
        assertEquals(100f,p.visibleEnd(1f)!!.second.x,.01f)
    }
    private fun fix(lat:Double,lon:Double,split:Boolean=false)=Fix(lat,lon,null,3f,0L,0L,startSegment=split)

    @Test fun offlineTraceAndCursorAgreeAtPolesAcrossDateLineAndPauses(){
        val raw=listOf(fix(78.0,179.0,true),fix(78.0,-179.0),fix(79.0,-170.0),
            fix(80.0,150.0,true),fix(81.5,151.0),fix(90.0,90.0))
        val data=TrackGeometry(raw)
        val plot=project(raw)
        assertArrayEquals(data.distances,plot.cumulative,0.0)
        assertEquals(Offset.Zero,plot.nodes.first())
        for((i,p) in raw.withIndex()){
            assertEquals(plot.nodes[i],plot.locate(p))
            assertEquals(geoDistance(raw.first(),p),plot.nodes[i].getDistance().toDouble(),.25)
        }
        val cut=(data.distances[2]/data.meters).toFloat()
        assertEquals(3,plot.visibleEnd(cut)!!.first)
        assertEquals(3,plot.visibleEnd(Math.nextUp(cut))!!.first)
        assertEquals(1,plot.visibleEnd(Math.nextDown(cut))!!.first)
        for(p in (0..100).map{it/100f}+listOf(cut,Math.nextDown(cut),Math.nextUp(cut),Float.NaN)){
            val tip=plot.visibleEnd(p)!!
            assertEquals(data.indexAt(p),tip.first)
            assertEquals(plot.locate(data.cursor(p)!!),tip.second)
        }
    }
    @Test fun liveLocationDoesNotChangeRecordedBoundsOrDistance(){
        val origin=fix(70.0,179.999)
        val plot=project(listOf(origin,fix(70.001,179.999)))
        val current=fix(70.0,-179.999)
        val before=plot.cumulative.copyOf()
        val marker=plot.locate(current)
        assertTrue(marker.x in 76f..76.2f)
        assertTrue(marker.y<0f)
        assertEquals(geoDistance(origin,current),marker.getDistance().toDouble(),.001)
        assertEquals(2,plot.nodes.size)
        assertEquals(0f,plot.right,0f)
        assertArrayEquals(before,plot.cumulative,0.0)
        assertEquals(Offset.Zero,project(emptyList()).locate(current))
        assertNull(project(emptyList()).visibleEnd(1f))
    }
    @Test fun shortStepsRetainTheirDistanceAfterALongTrack(){
        val nodes=listOf(Offset.Zero,Offset(20000000f,0f),Offset.Zero,Offset(.125f,0f))
        val plot=Plot(nodes,setOf(2))
        assertEquals(20000000.125,plot.cumulative.last(),0.0)
        assertEquals(nodes.last(),plot.visibleEnd(1f)!!.second)
    }
    @Test fun elevationAndWindUseContinuousInterpolation(){
        val a=listOf(15,21,3)
        assertEquals(18f,heightAt(a,.25f),.0001f)
        assertEquals(3f,heightAt(a,1.12f),.0001f)
        assertEquals(11f,bearingDelta(356f,7f),.001f)
        assertEquals(-14f,bearingDelta(9f,355f),.001f)
    }
}
