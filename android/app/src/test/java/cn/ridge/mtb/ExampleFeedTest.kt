package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class ExampleFeedTest {
    @Test fun filtersCoverEveryTopicAndDoNotBecomeRemoteThreads(){
        assertEquals(clubTopics.toSet(),exampleThreads("").map{it.topic}.toSet())
        assertTrue(exampleThreads("未知").isEmpty())
        assertEquals(feedExamples.size,feedExamples.distinctBy{it.route}.size)
        for(topic in clubTopics){
            val filtered=exampleThreads(topic)
            assertTrue(filtered.isNotEmpty())
            for(post in filtered){
                assertEquals(topic,post.topic)
                assertTrue(post.route.startsWith("example-"))
                assertNull(post.route.toLongOrNull())
                assertTrue(post.discussion.isNotEmpty())
                assertTrue(post.discussion.all{(user,text)->text.isNotBlank() && feedExamples.any{it.author==user}})
            }
        }
    }
}
