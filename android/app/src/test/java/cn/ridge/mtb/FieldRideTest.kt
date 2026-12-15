package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class FieldRideTest {
    private fun fix(t:Int,x:Double,y:Double=0.0,h:Double?=null,err:Float=4f,split:Boolean=false)=
        Fix(y/111195.0,x/111195.0,h,err,t*1000L,t*1000L,startSegment=split)
    private val dh=Ride(1L,setup=RideSetup(RideMode.DH,guideRoute=100))
    @Test fun preserveLastStraightStepButNeverChargeTheGapOrAStoppedOffset(){
        val m=Meter(dh,0)
        val track=mutableListOf<Fix>()
        fun send(f:Fix){m.accept(f)?.let{track+=it}}
        for(i in 0..15)send(fix(i,i*5.0))
        for(i in 16..22)send(fix(i,i*5.0,err=92f))
        for(i in 0..8)send(fix(23+i,140+i*5.0))
        assertEquals(115.0,m.snapshot(31000).distance,.01)
        assertEquals(2,TrackGeometry(track).lines.size)
        send(fix(32,180.0,5.0))
        assertEquals(115.0,m.snapshot(32000).distance,.01)
        send(fix(33,180.0,5.0))
        send(fix(34,180.0,5.0))
        send(fix(35,185.0,5.0))
        assertEquals(115.0,m.snapshot(35000).distance,.01)
    }
    @Test fun twoDownhillsAroundATransferAreTwoRunsNotThree(){
        for(oneMissing in listOf(false,true)){
            val c=LapCounter(dh)
            val m=Meter(dh,0)
            for(i in 0..60){
                val h=when{
                    i==11 && oneMissing->null
                    i<=20->600.0-i
                    i<=40->580.0+i-20
                    else->600.0-(i-40)
                }
                val accepted=m.accept(fix(i,i*8.0,h=h).copy(deviceMps=8.0,speedErrorMps=.2))
                c.advance(m.snapshot(i*1000L),accepted)
            }
            c.pause()
            val ride=c.finished(m.snapshot(60000))
            assertEquals(listOf(0L,40000L),ride.laps.map{it.start})
            assertEquals(listOf(20000L,60000L),ride.laps.map{it.end})
            for(l in ride.laps){
                assertEquals(160.0,l.meters,.01)
                assertEquals(20.0,l.descent,1.1)
                assertTrue(l.continuous && l.automatic)
            }
            assertEquals("下降",ride.verticalName)
            assertEquals("40",ride.verticalText)
            assertEquals(20.0,ride.ascent,.05)
            assertFalse(Readout.UP in readoutOrder(RideMode.DH,""))
        }
    }
    @Test fun summitWaitIsRideTimeButNotDownhillTime(){
        val c=LapCounter(dh)
        val m=Meter(dh,0)
        for(t in 0..35){
            val step=(t-15).coerceAtLeast(0)
            val f=fix(t,step*8.0,h=560.0-step).copy(deviceMps=if(step==0)0.0 else 8.0,speedErrorMps=.2)
            val saved=m.accept(f)
            c.advance(m.snapshot(t*1000L),saved,true)
        }
        val pending=c.decorated(m.snapshot(35000))
        assertEquals(35000L,pending.durationMs)
        assertEquals(20000L,pending.movingMs)
        assertEquals(15000L,pending.openAuto!!.ms)
        assertEquals(20000L,c.live(pending).ms)
        val recovered=LapCounter(pending,c.series.toMutableList())
        recovered.restore(pending)
        assertEquals(20000L,recovered.laps.single().duration)
        c.pause()
        val lap=c.laps.single()
        assertEquals(15000L,lap.start)
        assertEquals(35000L,lap.end)
        assertEquals(160.0,lap.meters,.02)
        assertEquals(20.0,lap.descent,.01)
        assertTrue(lap.continuous)
        assertEquals(9,lap.gates.size)
    }
    @Test fun missingHeightCannotBridgeTwoDifferentElevationBaselines(){
        val c=LapCounter(dh)
        for(i in 0..16){
            val p=fix(i,i*8.0,h=when{ i==8->null;i<8->300.0-i;else->160.0-i})
            c.advance(dh.copy(durationMs=i*1000L),p)
        }
        c.pause()
        assertTrue(c.laps.isEmpty())
    }
    @Test fun detoursNeedSustainedPreciseLocationsAndNeverBridgeGpxBreaks(){
        val g=TrackGeometry(listOf(fix(0,0.0),fix(1,100.0),fix(2,300.0,split=true),fix(3,400.0)))
        assertEquals(100.0,g.separation(fix(4,200.0))!!,.05)
        assertEquals(12.0,g.separation(fix(4,50.0,12.0))!!,.05)
        val c=DeviationCheck(g)
        assertNull(c.update(fix(0,50.0,12.0)))
        for(i in 1..4)assertNull(c.update(fix(i,50.0,60.0)))
        val alert=c.update(fix(5,50.0,60.0))!!
        assertTrue(alert.previouslyOnRoute)
        assertEquals(60,alert.metres)
        assertNotNull(c.update(fix(6,50.0,34.0)))
        assertNull(c.update(fix(7,50.0,21.0)))
        for(i in 8..20)assertNull(c.update(fix(i,50.0,80.0,err=92f)))
        assertNull(c.update(fix(21,50.0,90.0)))
        assertNull(c.update(fix(28,50.0,90.0)))
        assertNull(c.update(null))
    }
    @Test fun mappedPostKeepsGuideButDoesNotPublishTrackByDefault(){
        val post=Publication(Category.RIDE,dh.name(),"",dh.setup.guideRoute,emptyList(),dh.copy(fixes=132),
            Visibility.PUBLIC,true,emptyList(),"",.5f)
        assertTrue(post.valid)
        assertEquals("龙井山环线",post.title)
        assertNull(post.trackId)
        assertFalse(post.copy(route=99).valid)
        assertFalse(post.copy(route=104).valid)
        assertEquals(1L,post.copy(hidden=false).trackId)
    }
}
