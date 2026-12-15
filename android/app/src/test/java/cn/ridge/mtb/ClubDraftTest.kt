package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class ClubDraftTest {
    @Test fun coarseAreaWaitsForNewGpsAndRejectsOldCaches(){
        val network=Fix(39.21,-123.22,null,110f,0,15000)
        val gps=Fix(30.21,120.12,null,5f,0,16600)
        assertNull(postAreaFromFix(network,15000,0))
        assertEquals("杭州一带",clubAreaLabel(postAreaFromFix(gps,16700,1700)!!))
        assertEquals("39.2,-123.2",postAreaFromFix(network,17500,2500))
        assertNull(postAreaFromFix(gps,30000,10000))
        assertNull(postAreaFromFix(null,30000,14999))
    }
    @Test fun neverTransmitsPrecisionOrAddresses(){
        assertEquals("30.2,120.2",clubArea(30.249313,120.165246))
        assertEquals("0.0,0.0",clubArea(-.01,-.04))
        assertEquals("0.0,-120.0",clubArea(.01,-120.02))
        assertEquals("杭州一带",clubAreaLabel("30.2,120.1"))
        assertEquals("安吉一带",clubAreaLabel("30.6,119.7"))
        assertEquals("临安一带",clubAreaLabel("30.3,119.7"))
        assertEquals("30.2°N  120.2°E 附近",clubAreaLabel("30.2,120.2"))
        assertTrue(validClubArea("-90.0,180.0"))
        for(a in listOf("30.123,120.123","西湖区","0.0,181.0","-90.1,120.2","0.0,1.2\n")){
            assertFalse(validClubArea(a))
            assertThrows(IllegalArgumentException::class.java){ClubDraft(area=a)}
        }
    }
    @Test fun preservesPicturesAndTextButNeverRawTrack(){
        val old=Post("A","我",0,"","图文","周末","记得带水",null,listOf(0),
            mine=true,media=listOf("post_a.jpg","post_b.jpg","@hero"),trackId=90123001,
            category=Category.MEET,details=listOf("地点 · 山顶"),visibility=Visibility.TEAM)
        val draft=old.asDraft()
        assertEquals(listOf("post_a.jpg","post_b.jpg"),draft.media)
        assertFalse(draft.text.contains("90123001"))
        assertTrue(draft.text.contains("地点 · 山顶"))
        assertEquals("约骑",draft.topic)
        assertTrue(draft.legacy)
        assertTrue(draft.area.isEmpty())
        assertThrows(IllegalArgumentException::class.java){old.copy(mine=false).asDraft()}
    }
    @Test fun idempotentUntilEdited(){
        val draft=ClubDraft(text="急需补胎工具",topic="求助",area="30.2,120.3")
        val same=draft.editedCopy(draft.text,draft.topic,draft.area,draft.media)
        assertEquals(draft.client,same.client)
        val changed=draft.editedCopy(draft.text,draft.topic,"",draft.media)
        assertEquals(draft.id,changed.id)
        assertNotEquals(draft.client,changed.client)
        assertNotEquals(draft.client,draft.editedCopy(draft.text,draft.topic,draft.area,listOf("ride_xyz.jpg")).client)
        assertThrows(IllegalArgumentException::class.java){draft.copy(media=listOf("../secret.jpg"))}
        assertThrows(IllegalArgumentException::class.java){draft.copy(topic="任意")}
        assertTrue(draft.copy(text="🚵".repeat(2000)).ready)
        assertFalse(draft.copy(text="🚵".repeat(2001)).ready)
    }
    @Test fun uploadBudgetFitsTwoMiBWithBase64AndMetadata(){
        for(count in 1..9) {
            val b=perPhotoBudget(count)
            assertTrue(b in 1..clubPhotoLimit)
            assertTrue((b+2)/3*4*count+65536<2*1024*1024)
        }
    }
}
