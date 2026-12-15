package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class MapLocationTest {
    private val point=Fix(30.2,120.1,null,92f,0,21000)
    @Test fun lateFixCompletesRequestOnceAfterTimeout(){
        val map=MapLocation()
        map.seek()
        map.timeout()
        for(t in 16..20)map.observe(null,t*1000L)
        assertTrue(map.message.contains("暂时无法定位"))
        map.observe(point,21000)
        assertTrue(map.following)
        assertEquals(1,map.request)
        assertTrue(map.message.contains("92 米"))
        map.observe(null,23000)
        assertEquals(1,map.request)
        map.observe(null,51001)
        assertNull(map.fix)
        assertTrue(map.message.contains("重新定位"))
    }
    @Test fun manualBrowseCancelsPendingRecenterEvenAfterTimeout(){
        for(full in listOf(false,true)){
            val map=MapLocation()
            map.seek()
            map.timeout()
            if(full)map.overview() else map.browse()
            map.observe(point,21000)
            assertFalse(map.following)
            assertEquals(if(full)1 else 0,map.request)
            assertEquals(point,map.fix)
            assertEquals("",map.message)
            map.seek()
            map.observe(null,22000)
            assertTrue(map.following)
        }
    }
}
