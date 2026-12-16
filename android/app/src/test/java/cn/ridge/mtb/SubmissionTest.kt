package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class SubmissionTest {
    private fun p(i:Int,split:Boolean=false)=Fix(30.0+i*.0001,120.0,8.0,5f,123,456,startSegment=split,activeMs=10)
    @Test fun previewNeverJoinsAcrossHiddenCirclesOrBreaks(){
        val raw=(0..120).map{p(it)}+(119 downTo 0).map{p(it)}+(1..150).map{p(it,it==100)}
        val public=croppedRoute(raw,300)
        assertTrue(public.isNotEmpty())
        assertTrue(public.all{geoDistance(it,raw.first())>=300 && geoDistance(it,raw.last())>=300})
        assertTrue(public.all{it.altitude==null && it.whenMs==0L && it.activeMs==null && it.accuracy==0f})
        assertTrue(public.zipWithNext().all{(a,b)->geoDistance(a,b)<12})
        assertEquals(1,public.count{it.startSegment})
        assertTrue(croppedRoute((0..40).map{p(it)},300).isEmpty())
        assertTrue(croppedRoute(listOf(p(0),p(35),p(-35),p(0)),300).isEmpty())
    }
    @Test fun approvedPublicGeometryHasNoAltitudeOrTimestamp(){
        val data="""{"id":"32","name":"环线","city":"测试","difficulty":2,"distanceM":111,"ascentM":0,
        "publishedAt":"2026-12-12T00:00:00Z","category":"road","points":[[30000000,120000000],[30001000,120000000]]}"""
        fun read(json:String)=PublicCatalog.decodeDetail(CatalogKind.TRAILS,32,json) as CatalogRow.Trail
        assertEquals(2,read(data).sharedPath.size)
        assertTrue(runCatching{read(data.replace("120000000]","120000000,12]"))}.isFailure)
        assertTrue(runCatching{read(data.replace("road","other"))}.isFailure)
        assertTrue(runCatching{read(data.replace("111","999"))}.isFailure)
    }
}
