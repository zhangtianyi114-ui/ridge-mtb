package cn.ridge.mtb

import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class DockInteractionTest {
    @Test fun solidIsDefaultAndBothGlassChoicesCanBeRestored() {
        assertEquals(DockStyle.SOLID,DockStyle.read(""))
        assertEquals(DockStyle.SOLID,DockStyle.read("unknown"))
        for(style in DockStyle.entries)assertEquals(style,DockStyle.read(style.name))
    }

    @Test fun solidBarReservesItsOwnHeightWithoutCountingSystemInsetsTwice() {
        for(bottom in listOf(0.dp,24.dp,48.dp))for(label in listOf(17.dp,34.dp)){
            val fixed=DockLayout(DockStyle.SOLID,bottom,label)
            assertTrue(fixed.height>=64.dp && fixed.height>=44.dp+label)
            assertEquals(bottom+fixed.height,fixed.reserved)
            assertEquals(8.dp,fixed.clearance(false))
            assertTrue(fixed.miniBottom>fixed.height)
            for(style in listOf(DockStyle.BLUE,DockStyle.SILVER)){
                val overlay=DockLayout(style,bottom,label)
                assertEquals(0.dp,overlay.reserved)
                assertTrue(overlay.clearance(false)>=bottom+90.dp)
                for(dock in listOf(fixed,overlay)){
                    assertTrue(dock.reserved+dock.clearance(true)>=bottom+dock.miniBottom+48.dp)
                }
            }
        }
    }

    @Test fun interruptedPushAndCancelledDragRestoreTheCommittedTabs() {
        assertEquals(1f,dockVisibility(1),0f)
        assertEquals(0f,dockVisibility(2),0f)
        assertEquals(1f,dockVisibility(1),0f)
        for(i in 0..100){
            val p=i/100f
            assertEquals(1f-p,dockVisibility(1,2,p),.0001f)
            assertEquals(p,dockVisibility(2,1,p),.0001f)
            assertEquals(0f,dockVisibility(3,2,p),0f)
            assertEquals(1f,dockVisibility(1,null,p),0f)
            assertEquals(0f,dockVisibility(2,null,p),0f)
        }
        assertEquals(1f,dockVisibility(1,2,Float.NaN),0f)
    }
    @Test fun edgeResistanceIsContinuousSymmetricAndBounded() {
        assertEquals(.999f,elasticPosition(.999f,5),.00001f)
        assertEquals(-.001f,elasticPosition(-.001f,5),.00001f)
        var last=0f
        var increment=1f
        for(i in 1..100) {
            val x=i/20f
            val overshoot=-elasticPosition(-x,5)
            assertEquals(overshoot,elasticPosition(4f+x,5)-4f,.00001f)
            assertTrue(overshoot>last && overshoot<.23f)
            assertTrue(overshoot-last<increment)
            increment=overshoot-last
            last=overshoot
        }
    }

    @Test fun reversingHasNoStoredTravelOrDiscontinuity() {
        for(origin in listOf(-.48f, .0f, .43f)) {
            assertEquals(0f,dragPosition(0,origin,origin),.0001f)
            var previous=0f
            val points=(0..300).map { it*.01f }
            val forward=points.map { dragPosition(0,origin,origin+it) }
            for(x in forward) {
                assertTrue(x>=previous && x-previous<.017f)
                previous=x
            }
            assertEquals(forward,points.reversed().map { dragPosition(0,origin,origin+it) }.reversed())
            assertEquals(origin+3f,forward.last(),.0001f)
        }
    }

    @Test fun rapidDirectionChangesDoNotChatterOrSelectPastTheEdge() {
        var slot=0
        val events=listOf(.49f,.51f,.56f,.5f,.46f,.44f,1.8f,3.88f,5.2f,2f,-1f)
            .map{slot=dockDetent(it,slot,5);slot}
        assertEquals(listOf(0,0,1,1,1,0,2,4,4,2,0),events)
    }

    @Test fun hapticsAreCoalescedWithoutQueuing() {
        val gate=DockFeedbackGate()
        assertTrue(gate.accept(20L,54L))
        assertFalse(gate.accept(58L,72L))
        assertTrue(gate.accept(92L,72L))
        assertFalse(gate.accept(155L,64L))
        assertTrue(gate.accept(156L,64L))
    }

    @Test fun editingPhotoInDetailSurvivesReturningAndRecreation() {
        val feed=PhotoPositions()
        assertEquals(2,feed.page("A",5,2))
        feed.update("A",3,5)
        feed.update("B",1,3)
        feed.update("C",0,1)
        feed.update("A",9,5)
        val restored=PhotoPositions()
        restored.restore(feed.snapshot())
        assertEquals(3,restored.page("A",5))
        assertEquals(1,restored.page("B",3))
        assertEquals(1,restored.page("A",2))
        assertEquals(0,restored.page("C",1))
        assertEquals(4,restored.snapshot().size)
    }

    @Test fun gravityHighlightsRejectNoiseNearFlat() {
        assertEquals(dockLightDirection(.1f,.2f,0),dockLightDirection(-.1f,.3f,0),.0001f)
        assertTrue(abs(dockLightDirection(3f,2f,1)-dockLightDirection(3f,2f,0))>1.5f)
    }
}
