package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class DockMotionTest {
    @Test fun slotsIncludeEndsAndClampOutsideDrags() {
        val centers=listOf(56f,156f,256f,356f,456f)
        centers.forEachIndexed { i,x ->
            assertEquals(i.toFloat(),dockPosition(x,512f,5,6f),.0001f)
            assertEquals(i,dockSlot(x,512f,5,6f))
        }
        assertEquals(0,dockSlot(-200f,512f,5,6f))
        assertEquals(4,dockSlot(800f,512f,5,6f))
        assertEquals(0,dockSlot(105.9f,512f,5,6f))
        assertEquals(1,dockSlot(106.1f,512f,5,6f))
    }

    @Test fun magnifierExpandsAndStretchesSymmetricallyWhileMoving() {
        fun shape(press:Float,lag:Float)=lensGeometry(412f,65f,6f,5,1.5f,press,lag)
        val still=shape(0f,0f)
        val held=shape(1f,0f)
        val moving=shape(1f,1f)
        assertEquals(166f,held.center,.001f)
        assertEquals(80f,still.width,.001f)
        assertTrue(held.height>65f && held.width>still.width)
        assertEquals(moving,shape(1f,-1f))
        assertTrue(moving.width>held.width && moving.height<held.height)
        assertEquals(still,shape(-.2f,3f))
        assertEquals(shape(1.05f,1.15f),shape(2f,5f))
    }

    @Test fun lensInkMagnifiesWithoutChangingTheBaseRow() {
        assertEquals(1f,lensIconScale(-1f),.0001f)
        assertEquals(1.1f,lensIconScale(.5f),.0001f)
        assertEquals(1.2f,lensIconScale(1f),.0001f)
        assertEquals(1.2f,lensIconScale(3f),.0001f)
    }
    @Test fun crossingLensFocusDoesNotPopNeighbouringIcons(){
        var previous=1f
        for(step in 0..130){
            val d=step/100f
            val weight=lensCoverage(d)
            assertEquals(weight,lensCoverage(-d),.0001f)
            assertTrue(weight<=previous && previous-weight<.02f)
            previous=weight
        }
        assertEquals(1f,lensIconScale(1f,lensCoverage(1.1f)),0f)
        assertEquals(1.2f,lensIconScale(1f,lensCoverage(0f)),0f)
    }
}
