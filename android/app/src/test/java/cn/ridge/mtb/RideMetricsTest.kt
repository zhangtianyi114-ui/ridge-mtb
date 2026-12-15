package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class RideMetricsTest {
    @Test fun tinyDifferencesDontTriggerZeroSecondBests(){
        val lap=Lap(0L,20331L,0.0,152.0,19.0,27.0,true,true,priorBestMs=20332L)
        assertFalse(lap.improved)
        assertFalse(lap.copy(priorBestMs=20430L).improved)
        assertTrue(lap.copy(priorBestMs=20431L).improved)
        assertEquals("持平",gapTime(0L))
        assertEquals("差距小于 0.1 秒",gapTime(-1L))
        assertEquals("差距小于 0.1 秒",gapTime(99L))
        assertEquals("+0.1 秒",gapTime(100L))
    }
    private fun fix(t:Int,x:Double,h:Double?=null,seg:Boolean=false) =
        Fix(0.0,x/111195.0,h,4f,t*1000L,t*1000L,8.0,seg,t*1000L,max(0.0,550-(h?:550.0)))

    private val base=Ride(1L,setup=RideSetup(RideMode.ENDURO))
    private fun LapCounter.feed(p:Fix){
        advance(base.copy(durationMs=p.monoMs),p)
    }

    @Test fun automaticRejectsFlatAndShortDrops(){
        val counter=LapCounter(base)
        for(i in 0..100)counter.feed(fix(i,i*8.0,550+(i%4).toDouble()))
        for(i in 101..108)counter.feed(fix(i,i*8.0,550-(i-100)*1.5))
        counter.pause()
        assertTrue(counter.laps.isEmpty())
    }

    @Test fun automaticExcludesClimbAndUsesBottomTime(){
        val counter=LapCounter(base)
        for(i in 0..20)counter.feed(fix(i,i*8.0,540+i*1.0))
        for(i in 21..40)counter.feed(fix(i,i*8.0,560-(i-20)*1.0))
        for(i in 41..55)counter.feed(fix(i,i*8.0,540+(i-40)*1.0))
        val lap=counter.laps.single()
        assertEquals(20000L,lap.start)
        assertEquals(40000L,lap.end)
        assertEquals(160.0,lap.meters,.05)
        assertTrue(lap.automatic)
    }

    @Test fun brokenGpsIsNotALapOrACrossGapGrade(){
        val c=LapCounter(base)
        for(i in 0..14)c.feed(fix(i,i*7.0,550-i.toDouble()))
        c.feed(fix(90,16000.0,401.0,true))
        assertNull(c.series.last().grade)
        c.pause()
        assertTrue(c.laps.isEmpty())
        assertEquals(98.0,c.series.last().meters,.1)
    }

    @Test fun missingAltitudeIsUnknown(){
        val c=LapCounter(base)
        for(i in 0..50)c.feed(fix(i,i*7.0))
        assertNull(c.series.last().grade)
        assertNull(c.live(base.copy(durationMs=50000)).altitude)
        assertTrue(c.laps.isEmpty())
    }

    @Test fun markLapDoesNotAffectGpxSegments(){
        val manual=Ride(42)
        val c=LapCounter(manual)
        for(i in 0..20)c.feed(fix(i,i*10.0,400.0))
        c.mark(manual.copy(durationMs=20000))
        c.mark(manual.copy(durationMs=20000))
        for(i in 21..40)c.feed(fix(i,i*10.0,400.0))
        val saved=c.finished(manual.copy(durationMs=40000))
        assertEquals(listOf(20000L,20000L),saved.laps.map{it.duration})
        assertEquals(1,c.series.count{it.split})
        assertNull(saved.laps.last().priorBestMs)
        assertFalse(saved.laps.first().matches(saved.laps.last()))
    }

    @Test fun interruptedManualLapCannotEarnBest(){
        val c=LapCounter(Ride(7L))
        for(i in 0..40)c.feed(fix(i,i*6.0,500.0,i==15))
        c.mark(Ride(7L,durationMs=40000))
        assertFalse(c.laps.single().continuous)
        assertFalse(c.laps.single().matches(c.laps.single()))
    }

    @Test fun onlyComparableDirectionAndInteriorQualifyForPersonalBest(){
        val c=LapCounter(Ride(9L))
        for(i in 0..20)c.feed(fix(i,i*6.0,500.0))
        val lap=c.finished(Ride(9L,durationMs=20000)).laps.single()
        assertTrue(lap.matches(lap))
        assertFalse(lap.matches(lap.copy(gates=lap.gates.reversed())))
        assertFalse(lap.matches(lap.copy(gates=lap.gates.mapIndexed{i,p->if(i==3)Gate(.005,p.lon) else p})))
        val c2=LapCounter(Ride(12L),previous=listOf(lap))
        for(i in 0..15)c2.feed(fix(i,i*8.0,500.0))
        val fast=c2.finished(Ride(12L,durationMs=15000)).laps.single()
        assertTrue(fast.improved)
        assertEquals(20000L,fast.priorBestMs)
    }

    @Test fun profileUsesMetersAndNoInterpolationThroughPauses(){
        val profile=mutableListOf<RidePoint>()
        profile.addFix(fix(0,0.0,550.0))
        profile.addFix(fix(2,20.0,548.0))
        profile.addFix(fix(4,40.0,546.0))
        assertEquals(-10.0,profile.last().grade!!,.01)
        assertEquals(3000L,profile.valueAt(30.0).ms)
        profile.addFix(fix(100,800.0,905.0,true))
        assertEquals(40.0,profile.last().meters,.01)
        assertEquals(546.0,profile.atTime(5000).height!!,.01)
        assertNull(profile.last().grade)
    }

    @Test fun timedReplayHoldsTheLastFixUntilTheResumedSample(){
        val fixes=listOf(fix(0,0.0,510.0),fix(5,50.0,505.0),
            fix(20,800.0,700.0,true),fix(21,810.0,701.0))
        val data=rideSeries(base,fixes)
        val plot=project(fixes)
        val cut=(data[1].meters/data.last().meters).toFloat()
        assertEquals(data[1].meters,data[2].meters,0.0)
        for(time in listOf(5000L,9000L,19999L)){
            val current=data.replayAt(time,cut)
            assertEquals(data[1],current)
            assertEquals(plot.nodes[1],plot.locate(current.gps!!))
            assertNotEquals(plot.nodes[2],plot.locate(current.gps!!))
        }
        assertEquals(data[2],data.replayAt(20000L,cut))
        assertEquals(data[2],data.replayAt(null,cut))
        assertEquals(data[3],data.replayAt(21000L,0f))
        assertEquals(805.0,data.replayAt(20500L,1f).gps!!.lon*111195.0,.001)
    }

    @Test fun repeatedCoordinatesBeforeAGapNeverPickAFutureSample(){
        val data=rideSeries(base,listOf(fix(0,0.0,540.0),fix(2,20.0,530.0),
            fix(4,20.0,532.0),fix(24,1000.0,200.0,true),fix(26,1020.0,201.0)))
        val current=data.replayAt(3000L,.5f)
        assertEquals(3000L,current.ms)
        assertEquals(20.0,current.gps!!.lon*111195.0,.001)
        assertEquals(531.0,current.height!!,.0001)
        assertEquals(data[2],data.replayAt(23999L,.5f))
        assertEquals(data[3],data.replayAt(24000L,.5f))
    }

    @Test fun pauseAndStationaryTimeAreNotMovingTime(){
        val m=Meter(Ride(123L),0L)
        m.accept(fix(0,0.0,150.0))
        for(i in 1..20)m.accept(fix(i,i*8.0,150-i.toDouble()))
        for(i in 21..60)m.accept(fix(i,160.0,130.0).copy(deviceMps=0.0))
        m.accept(fix(61,168.0,130.0))
        m.pause(62000)
        m.resume(102000)
        m.accept(fix(103,1000.0,500.0))
        val r=m.snapshot(103000)
        assertEquals(63000,r.durationMs)
        assertEquals(103000,r.elapsedMs)
        assertEquals(21000,r.movingMs)
        assertTrue(r.descent in 14.0..21.0)
        assertEquals(0.0,r.ascent,.01)
        assertEquals(168.0,r.distance,.1)
    }

    @Test fun missingGpsDoesNotFinishAnAutomaticDescent(){
        val moving=LapCounter(base)
        for(i in 0..20)moving.feed(fix(i,i*8.0,550-i.toDouble()))
        moving.advance(base.copy(durationMs=39000L),receiving=false)
        assertTrue(moving.laps.isEmpty())
        moving.pause()
        assertTrue(moving.laps.isEmpty())
        val stopped=LapCounter(base)
        for(i in 0..20)stopped.feed(fix(i,i*8.0,550-i.toDouble()))
        stopped.advance(base.copy(durationMs=39000L),receiving=true)
        assertEquals(20000L,stopped.laps.single().duration)
    }

    @Test fun isolatedAltitudeSpikesCannotCreateAnAutomaticDescent(){
        val m=Meter(base,0)
        val c=LapCounter(base)
        for(i in 0..65){
            val h=when (i){8->635.0;50->440.0;else->550.0}
            val f=requireNotNull(m.accept(fix(i,i*8.0,h)))
            c.feed(f)
            if(i==8 || i==50)assertNull(f.altitude)
        }
        c.pause()
        assertTrue(c.laps.isEmpty())
        assertEquals(0.0,m.snapshot(65000).ascent,0.0)
        assertEquals(0.0,m.snapshot(65000).descent,0.0)
    }

    @Test fun finishCanBeRetriedWithoutCreditingTheLastManualLapTwice(){
        val r=Ride(33L,durationMs=22000)
        val c=LapCounter(r)
        for(i in 0..22)c.feed(fix(i,i*7.0,550.0))
        val first=c.finished(r)
        assertEquals(1,first.laps.size)
        assertEquals(first,c.finished(r))
        assertTrue(c.laps.isEmpty())
        c.feed(fix(23,161.0,550.0))
        assertEquals(23000L,c.finished(r.copy(durationMs=23000)).laps.single().duration)
    }

    @Test fun overlappingRunsMayBeComparedWithoutEarningAPersonalBest(){
        val a=LapCounter(Ride(1L))
        val b=LapCounter(Ride(2L))
        for(i in 0..26)a.feed(fix(i,i*10.0+20.0))
        for(i in 0..28)b.feed(fix(i,i*10.0))
        val short=a.finished(Ride(1L,durationMs=26000L)).laps.single()
        val long=b.finished(Ride(2L,durationMs=28000L)).laps.single()
        assertTrue(short.comparableTo(long))
        assertFalse(short.matches(long))
        assertFalse(short.comparableTo(long.copy(gates=long.gates.reversed())))
        assertFalse(short.comparableTo(long.copy(continuous=false)))
        assertFalse(short.comparableTo(long.copy(gates=long.gates.dropLast(1))))
    }

    @Test fun pauseAtManualBoundaryDoesNotInterpolateTwoLocations(){
        val c=LapCounter(Ride(5L))
        for(i in 0..12)c.feed(fix(i,i*8.0,550.0))
        c.mark(Ride(5L,durationMs=12000))
        c.feed(fix(14,600.0,480.0,true))
        for(i in 15..29)c.feed(fix(i,600.0+(i-14)*8,480.0))
        val laps=c.finished(Ride(5L,durationMs=29000)).laps
        assertEquals(2,laps.size)
        assertEquals(550.0,c.series.sliceLap(laps.first()).last().height!!,.01)
        assertFalse(laps[1].continuous)
        assertFalse(laps[1].matches(laps.first()))
    }

    @Test fun exampleHasNoRealFixesAndUsesAnIntegratedTimeAxis(){
        val r=exampleRide
        val all=rideSeries(r,emptyList())
        assertTrue(r.isDemo)
        assertTrue(all.none{it.gps!=null})
        assertEquals(18640.0,all.last().meters,.001)
        assertEquals(r.durationMs,all.last().ms)
        assertTrue(all.zipWithNext().all{(a,b)->a.meters<b.meters && a.ms<b.ms})
        assertEquals(listOf(222000L,208000L,199000L),r.laps.map{it.duration})
        r.laps.forEach { lap->
            val data=all.sliceLap(lap)
            assertEquals(1840.0,data.last().meters,.001)
            val ms=data.zipWithNext().sumOf{(a,b)->(b.meters-a.meters)*7200/(a.kph+b.kph)}
            assertEquals(lap.duration.toDouble(),ms,.01)
            assertEquals(lap.top,data.maxOf{it.kph},.001)
        }
        assertTrue(r.laps[2].improved)
        assertTrue(r.laps[1].matches(r.laps[2]))
    }
}
