package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class PublicationTest {
    private val post=Publication(Category.RIDE,"North run","",null,
        listOf("post_a.jpg","post_b.jpg","post_c.jpg"),Ride(12L,fixes=25),Visibility.PUBLIC,
        true,emptyList(),"",.5f)

    @Test fun noGpsReferenceUnlessExplicitlyOptedIn(){
        assertTrue(post.valid)
        assertNull(post.trackId)
        assertEquals(12L,post.copy(hidden=false).trackId)
        assertNull(post.copy(hidden=false,ride=Ride(3L,fixes=1)).trackId)
        assertNull(post.copy(category=Category.GEAR,hidden=false).trackId)
        assertNull(post.copy(category=Category.DAILY).linkedRide)
    }

    @Test fun coverChangesPreserveOrderAndEveryFile(){
        assertEquals(listOf("post_c.jpg","post_a.jpg","post_b.jpg"),post.media.coverFirst(2))
        assertEquals(post.media,post.media.coverFirst(0))
        assertEquals(post.media,post.media.coverFirst(-1))
    }

    @Test fun templatesEnforceRequiredFieldsAndMaximumPhotos(){
        assertEquals(7,Category.entries.size)
        assertFalse(post.copy(ride=null).valid)
        assertFalse(post.copy(title=" ").valid)
        assertFalse(post.copy(media=List(10){"post_$it.jpg"}).valid)
        val invite=post.copy(category=Category.MEET)
        assertFalse(invite.valid)
        assertTrue(invite.copy(details=listOf("周六","山下")).valid)
        val condition=post.copy(category=Category.CONDITION,condition="碎石较多")
        assertFalse(condition.valid)
        assertTrue(condition.copy(route=0).valid)
        assertTrue(condition.copy(route=100,position=.13f).valid)
        assertFalse(condition.copy(route=999).valid)
        assertFalse(condition.copy(route=0,position=1.2f).valid)
    }

    @Test fun defaultsAndDuplicateCellsAreStable(){
        RideMode.entries.forEach{mode->
            val order=readoutOrder(mode,"???")
            assertEquals(4,order.distinct().size)
            val changed=order.withCell(0,order[2])
            assertEquals(order[0],changed[2])
            assertEquals(order[2],changed[0])
            assertEquals(changed,readoutOrder(mode,changed.joinToString(","){it.name}))
        }
        assertEquals(Readout.DROP,readoutOrder(RideMode.DH,"").first())
        assertEquals(4,readoutOrder(RideMode.TRAIL,"DROP,DROP,SLOPE").distinct().size)
    }
}
