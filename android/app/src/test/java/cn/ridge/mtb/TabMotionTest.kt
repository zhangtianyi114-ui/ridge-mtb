package cn.ridge.mtb

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class TabMotionTest {
    private fun verify(frame:TabFrame){
        val ordered=frame.slices.sortedBy{it.left}
        assertEquals(ordered.size,ordered.map{it.page}.distinct().size)
        assertTrue(ordered.size in 1..5)
        var last=0f
        for(s in ordered){
            assertTrue(s.left>=0 && s.right<=1 && s.left<s.right)
            assertEquals("gap in $ordered",last,s.left,.000002f)
            assertTrue(s.x<=s.left+.000002f && s.right<=s.x+1.000002f)
            last=s.right
        }
        assertEquals(1f,last,.000002f)
    }

    @Test fun everyDirectPairTravelsOneScreenWithoutIntermediateTabs(){
        for(a in Tab.entries)for(b in Tab.entries)if(a!=b){
            val motion=TabSlide(TabFrame(a),b)
            assertEquals(280,motion.durationMillis)
            val dir=if(b.ordinal>a.ordinal)1f else -1f
            var last=0f
            for(i in 0..motion.durationMillis){
                val f=motion.at(i.toFloat())
                verify(f)
                assertTrue(f.slices.all{it.page==a || it.page==b})
                val x=f.placement(a).x
                assertTrue(-dir*(x-last)>=-.00001f)
                assertEquals(dir,f.placement(b).x-x,.00001f)
                last=x
            }
            assertEquals(listOf(TabSlice(b,0f,0f,1f)),motion.at(281f).slices)
        }
    }

    @Test fun speedIsUniformInTheMiddleAndZeroAtRest(){
        val motion=TabSlide(TabFrame(Tab.Feed),Tab.Me)
        val middle=motion.at(100f).velocity
        assertTrue(middle < -4f)
        for(t in 56..184)assertEquals(middle,motion.at(t.toFloat()).velocity,.00001f)
        assertEquals(0f,motion.at(280f).velocity,0f)
        assertTrue(abs(motion.at(279f).velocity)<.01f)
    }

    @Test fun interruptionsPreserveLocationAndVelocityIncludingReversals(){
        val first=TabSlide(TabFrame(Tab.Feed),Tab.Start).at(125f)
        for(next in listOf(Tab.Feed,Tab.Routes,Tab.Teams,Tab.Me)){
            val reroute=TabSlide(first,next)
            assertSame(first,reroute.at(0f))
            val tick=reroute.at(.001f)
            assertEquals(first.velocity,tick.velocity,.001f)
            for(s in first.slices)assertEquals(s.x,tick.find(s.page)!!.x,.00001f)
            for(i in 0..reroute.durationMillis) verify(reroute.at(i.toFloat()))
            assertEquals(next,reroute.at(400f).slices.single().page)
        }
    }

    @Test fun rapidMultiTapLeavesNoHolesOrDuplicates(){
        val random=Random(534)
        var frame=TabFrame(Tab.Feed)
        repeat(3500){
            val next=Tab.entries.random(random)
            val motion=TabSlide(frame,next)
            val until=random.nextInt(5,205)
            for(t in 0..until step 9) verify(motion.at(t.toFloat()))
            frame=motion.at(until.toFloat())
            verify(frame)
            assertEquals(next,motion.at(321f).slices.single().page)
        }
    }
}
