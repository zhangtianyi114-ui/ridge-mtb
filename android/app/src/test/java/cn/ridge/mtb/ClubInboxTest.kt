package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class ClubInboxTest {
    private fun post(id:String,mine:Boolean=true,scope:Visibility=Visibility.PUBLIC)=
        Post(id,"骑友",0,"刚刚","图文","行程","照片",null,listOf(0),mine=mine,visibility=scope)
    private fun like(id:Long,count:Int=1)=ClubNotice(id,id,"我的内容",count,0)

    @Test fun localPostsExcludeArchiveAndPrivateNotes(){
        val local=post("local")
        val archived=post("old",false).copy(likes=99,shares=21,replies=10).archivedSample()
        assertTrue(archived.time.isEmpty())
        assertEquals(0,archived.likes+archived.shares+archived.replies)
        val rows=listOf(archived,post("team",scope=Visibility.TEAM),local,post("secret",scope=Visibility.PRIVATE))
        assertEquals(listOf(local),localCommunityPosts(rows))
    }
    @Test fun mergeRefreshReplacesPagesAndUpdatesDuplicateWithoutReordering(){
        val first=listOf(like(3),like(2))
        val next=mergeClubInbox(first,listOf(like(2,3),like(1)),2)
        assertEquals(listOf(like(3),like(2,3),like(1)),next)
        assertEquals(listOf(like(7)),mergeClubInbox(next,listOf(like(7)),0))
        assertTrue(mergeClubInbox(next,emptyList(),0).isEmpty())
    }
    @Test fun likeOnCommentKeepsOriginalPostAndNeverInventsATime(){
        val n=ClubNotice(88,10,"带好补给",2,0)
        assertEquals(10L,n.thread)
        assertNull(n.latestAt)
        assertEquals("2 个赞",n.summary)
        assertEquals("3 条评论  ·  2 个赞",ClubNotice(10,10,"集合",2,3,"骑友 A","山脚见",1L).summary)
    }
    @Test fun rejectMalformedInteractions(){
        assertThrows(IllegalArgumentException::class.java){like(-1)}
        assertThrows(IllegalArgumentException::class.java){like(1,0)}
        assertThrows(IllegalArgumentException::class.java){ClubNotice(4,4,"a",1,1)}
        assertThrows(IllegalArgumentException::class.java){ClubNotice(4,1,"a",1,0,"someone","fake",1L)}
    }
}
