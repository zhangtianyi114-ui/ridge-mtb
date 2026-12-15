package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class RiderProfileTest {
    @Test fun nicknameLimitsCountCodePoints(){
        assertTrue(validRiderName("🚵".repeat(20)))
        assertFalse(validRiderName("🚵".repeat(21)))
        assertEquals(3,"林🚵道".riderLength())
        assertTrue(validRiderText("",100))
        assertTrue(validRiderText("骑".repeat(100),100))
        assertFalse(validRiderText("骑".repeat(101),100))
    }

    @Test fun rejectEmptyNamesAndHiddenFormatting(){
        listOf("","  ","\u200d","\u200b","\u202e逆向","A\nB","A\u0000B","骑\u2068","\uD800").forEach{
            assertFalse(validRiderName(it))
        }
        assertTrue(validRiderName("小周 👩‍🚴"))
    }

    @Test fun centerCropNeverUpscales(){
        assertEquals(RiderCrop(150,0,500,500,384,384),RiderImage.Avatar.crop(800,500))
        assertEquals(RiderCrop(0,275,300,150,300,150),RiderImage.Cover.crop(300,700))
        assertEquals(RiderCrop(0,90,1440,720,1200,600),RiderImage.Cover.crop(1440,900))
        for(w in listOf(2,13,32,641,1440))for(h in listOf(1,120,367,1100)){
            val c=RiderImage.Cover.crop(w,h)
            assertTrue(c.left>=0 && c.top>=0 && c.left+c.width<=w && c.top+c.height<=h)
            assertTrue(c.width>=c.targetWidth && c.height>=c.targetHeight)
            assertEquals(c.targetWidth,2*c.targetHeight)
        }
    }

    @Test fun inMemoryEditorSeparatesAccountsAndRevisions(){
        val owner=java.util.UUID.randomUUID()
        fun current(user:java.util.UUID=owner,revision:Long=3)=RiderDetails(
            user,true,revision,"原昵称","原签名",null,null,emptyList(),0)
        val state=RiderEditState()
        val draft=state.forProfile(current())
        draft.name.value="新昵称"
        assertSame(draft,state.forProfile(current()))
        assertEquals("新昵称",state.forProfile(current()).name.value)
        assertEquals("原昵称",state.forProfile(current(revision=4)).name.value)
        state.forProfile(current()).bio.value="未发布的签名"
        assertEquals("原签名",state.forProfile(current(java.util.UUID.randomUUID())).bio.value)
        state.forProfile(current()).name.value="清除"
        state.clearDraft()
        assertEquals("原昵称",state.forProfile(current()).name.value)
    }
}
