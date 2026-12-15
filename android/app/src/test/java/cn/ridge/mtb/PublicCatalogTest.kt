package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class PublicCatalogTest {
    private val api=PublicCatalog
    private val posts=CatalogKind.POSTS
    private val trails=CatalogKind.TRAILS
    private val trail="""{"id":"16","name":"示例线","city":"杭州","difficulty":3,"distanceM":2500,"ascentM":270,"publishedAt":"2026-12-14T00:06:00Z"}"""
    private fun post(id:Long)=
        """{"id":"$id","title":"小雨","author":"样本","trailId":"16","publishedAt":"2026-12-14T00:05:00Z","preview":"注意路滑"}"""

    @Test fun publicReadsOnlyUseSupportedPaths(){
        assertEquals("https://trails.maplezhang.top/v1/community/posts",api.endpoint(posts))
        assertTrue(api.endpoint(trails,32).endsWith("/v1/trails?cursor=32"))
        assertTrue(api.endpoint(trails,id=42).endsWith("/v1/trails/42"))
        assertTrue(runCatching{api.endpoint(posts,2,1)}.isFailure)
        assertTrue(runCatching{api.endpoint(posts,id=0)}.isFailure)
    }
    @Test fun liveEmptyShapeAndLinkedPostAreDistinctFromLocalSamples(){
        val empty="""{"items":[],"nextCursor":null}"""
        for(kind in listOf(trails,posts))assertEquals(CatalogPage(emptyList(),null),api.decodePage(kind,empty))
        val result=api.decodePage(posts,"""{"items":[${post(42)},${post(37)}],"nextCursor":"37"}""")
        assertEquals(37L,result.next)
        val first=result.rows.first() as CatalogRow.Post
        assertEquals(16L,first.trailId)
        assertEquals("注意路滑",first.text)
        val full=post(42).replace("preview","body").replace("注意路滑","完整内容")
        assertEquals("完整内容",api.decodeDetail(posts,42,full).text)
        val noTrail=full.replace("\"16\"","null")
        assertNull((api.decodeDetail(posts,42,noTrail) as CatalogRow.Post).trailId)
    }
    @Test fun routeSummaryNeverNeedsInventedCoordinates(){
        val r=api.decodePage(trails,"""{"items":[$trail],"nextCursor":null}""").rows.single() as CatalogRow.Trail
        assertEquals(3,r.difficulty)
        assertEquals(2500,r.distance)
        assertEquals(270,r.climb)
        val json=trail.dropLast(1)+""","description":"集合点"}"""
        assertEquals("集合点",api.decodeDetail(trails,16,json).text)
    }
    @Test fun invalidCursorDuplicateAndMissingIdsDoNotEnterFeed(){
        val invalid=listOf(
            """{"items":[${post(11)},${post(11)}],"nextCursor":"11"}""",
            """{"items":[${post(12)}],"nextCursor":"15"}""",
            """{"items":[${post(12)}],"nextCursor":null}""",
            """{"items":[{}],"nextCursor":null}"""
        )
        invalid.forEach{assertTrue(runCatching{api.decodePage(posts,it,12L)}.isFailure)}
        assertTrue(runCatching{api.decodeDetail(posts,41,post(42).replace("preview","body"))}.isFailure)
    }
}
