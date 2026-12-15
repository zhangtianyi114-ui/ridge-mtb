package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class TrackCameraTest {
    @Test fun draggingStopsRecenteringUntilUserAsksToFollow(){
        val c=TrackCamera()
        assertTrue(c.reframe(true,0,true))
        assertFalse(c.reframe(false,0,true))
        assertTrue(c.reframe(true,0,true))
        assertTrue(c.browse())
        assertFalse(c.browse())
        repeat(500){assertFalse(c.reframe(true,0,true))}
        assertTrue(c.reframe(false,1,true))
        assertFalse(c.manual)
        assertTrue(c.reframe(true,1,true))
    }
    @Test fun overviewHonorsZoomAndAllowsExplicitRefit(){
        val c=TrackCamera()
        assertTrue(c.reframe(true,0,false))
        assertTrue(c.browse())
        assertFalse(c.reframe(true,0,false))
        assertTrue(c.reframe(false,1,false))
        c.browse()
        assertTrue(c.reframe(false,1,true))
        assertFalse(c.manual)
    }
}

class BrowseCameraTest{
    @Test fun releaseFollowAfterDraggingDoesNotSnapBackToOverview(){
        val camera=TrackCamera()
        assertTrue(camera.reframe(true,0,true))
        assertTrue(camera.browse())
        assertFalse(camera.reframe(true,0,false))
        assertTrue(camera.manual)
        assertTrue(camera.reframe(false,1,false))
        assertFalse(camera.manual)
    }
}
