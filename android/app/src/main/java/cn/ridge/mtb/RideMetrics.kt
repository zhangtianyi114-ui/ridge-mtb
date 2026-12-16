package cn.ridge.mtb

import kotlin.math.*

enum class RideMode(val label:String, val title:String, val detail:String, val downhill:Boolean=false) {
    FREE("日常","日常骑行","不限定路线或玩法，记录里程、用时和爬升。"),
    ROAD("公路","公路骑行","关注均速、用时与爬升，方便和上次骑行比较。"),
    LEISURE("休闲","休闲骑行","轻松走走停停，记录沿途风景和里程。"),
    COMMUTE("通勤","城市通勤","记录每天往返的距离和用时，暂停时不跨段计程。"),
    TOUR("长途","长途骑行","查看累计里程、用时与海拔，按需手动分段。"),
    XC("XC","XC 越野","适合越野爬坡和绕圈训练，可查看移动均速和累计爬升。"),
    TRAIL("Trail","林道骑行","记录起伏路段的坡度、海拔和下降量。"),
    ENDURO("Enduro","耐力速降","保留上坡转场，分别统计每趟下坡用时。",true),
    DH("DH","山地速降","下坡独立计时，接驳时可暂停整次骑行。",true),
    FR("FR","FR 自由骑","适合落差、跳台和自选线路。记录下坡轨迹和下降量，不测腾空高度。",true);

    companion object {
        fun parse(value:String?)=entries.firstOrNull{it.name==value}?:FREE
    }
}

data class RideSetup(
    val mode:RideMode=RideMode.FREE, val bike:String="自行车",
    val auto:Boolean=mode.downhill, val guideRoute:Int?=null, val privateId:Long?=null
)

// Kept in the private ride database only. Never include checkpoints in social summaries.
data class Gate(val lat:Double,val lon:Double)
data class Lap(
    val start:Long, val end:Long, val fromM:Double, val toM:Double, val descent:Double,
    val top:Double, val automatic:Boolean, val continuous:Boolean, val gates:List<Gate> = emptyList(),
    val priorBestMs:Long?=null
) {
    val meters get()=toM-fromM
    val duration get()=end-start
    // Differences smaller than the displayed tenth of a second should not
    // interrupt a ride with a personal-best sheet. Keep the raw times intact.
    val improved get()=priorBestMs!=null && priorBestMs-duration>=100L
}

data class LapOrigin(val ms:Long,val meters:Double,val down:Double)

internal data class RidePoint(
    val ms:Long,val meters:Double,val kph:Double,val height:Double?,val down:Double,
    val split:Boolean=false,val gps:Fix?=null,val grade:Double?=null
)

private fun gateDistance(a:Gate,b:Gate):Double {
    val x=(a.lon-b.lon+540.0)%360.0-180
    return hypot((a.lat-b.lat)*111195.0,x*111195.0*cos(Math.toRadians(a.lat)))
}

// A short split, two equal-length rides, or two runs on opposite sides of a
// switchback are not enough for a PR. Check direction and interior points too.
internal fun Lap.comparableTo(other:Lap):Boolean {
    val shorter=min(meters,other.meters)
    if(!continuous || !other.continuous || shorter<80 ||
        abs(meters-other.meters)>max(12.0,min(40.0,shorter*.11)) ||
        gates.size!=9 || other.gates.size!=9)return false
    return gates.indices.all { i ->
        gateDistance(gates[i],other.gates[i])<=if(i==0 || i==8) 28.0 else 38.0
    }
}

// A visual overlay can tolerate a small lead-in. Never award a record on
// that basis. Require matching starts and finishes as well as similar length.
internal fun Lap.matches(other:Lap):Boolean = comparableTo(other) &&
    abs(meters-other.meters)<=max(6.0,min(25.0,min(meters,other.meters)*.045)) &&
    gateDistance(gates.first(),other.gates.first())<=15.0 &&
    gateDistance(gates.last(),other.gates.last())<=15.0

private fun List<RidePoint>.indexFor(meters:Double):Int {
    var l=0
    var h=lastIndex
    while(l<h) {
        val mid=(l+h+1) ushr 1
        if(this[mid].meters<=meters)l=mid else h=mid-1
    }
    return l
}

internal fun List<RidePoint>.valueAt(meters:Double):RidePoint {
    val i=indexFor(meters)
    val a=this[i]
    val b=getOrNull(i+1)?:return a
    if(b.split || b.meters<=a.meters || meters<=a.meters)return a
    val f=((meters-a.meters)/(b.meters-a.meters)).coerceIn(0.0,1.0)
    return interpolateRide(a,b,f,a.ms+((b.ms-a.ms)*f).roundToLong(),meters)
}

private fun interpolateRide(a:RidePoint,b:RidePoint,f:Double,time:Long,meters:Double):RidePoint {
    fun mix(x:Double,y:Double)=x+(y-x)*f
    fun mixOpt(x:Double?,y:Double?)=if(x!=null && y!=null)mix(x,y) else null
    val gps=if(a.gps!=null && b.gps!=null) {
        a.gps.interpolateArc(b.gps,f)
    }else null
    return RidePoint(time,meters,mix(a.kph,b.kph),
        mixOpt(a.height,b.height),mix(a.down,b.down),gps=gps,grade=mixOpt(a.grade,b.grade))
}

internal fun List<RidePoint>.atTime(time:Long):RidePoint {
    var low=0
    var high=lastIndex
    while(low<high) {
        val mid=(low+high+1) ushr 1
        if(this[mid].ms<=time)low=mid else high=mid-1
    }
    val a=this[low]
    val b=getOrNull(low+1)?:return a
    if(time<=a.ms || b.split || b.ms<=a.ms)return a
    // Stay within this time interval. Looking the distance up again can
    // jump across a stop or to a different segment with the same mileage.
    val fraction=(time-a.ms).toDouble()/(b.ms-a.ms)
    return interpolateRide(a,b,fraction,time,a.meters+(b.meters-a.meters)*fraction)
}

// Keep the time cursor even while playback is paused. A deliberate chart
// seek switches back to distance and resolves ties to the start of the next leg.
internal fun List<RidePoint>.replayAt(time:Long?,progress:Float):RidePoint {
    if(time!=null)return atTime(time)
    if(progress<=0f)return first()
    if(progress>=1f)return last()
    val length=last().meters
    val target=length*progress
    val i=indexFor(target)
    if((this[i].meters/length).toFloat()==progress)return this[i]
    if(i<lastIndex && (this[i+1].meters/length).toFloat()==progress)
        return valueAt(this[i+1].meters)
    return valueAt(target)
}

internal fun List<RidePoint>.sliceLap(lap:Lap?):List<RidePoint> {
    if(lap==null || isEmpty())return this
    // Keep boundary samples on the correct side of a pause with equal distances.
    var first=indexFor(lap.fromM)
    while(first>0 && this[first].ms>lap.start && this[first-1].meters>=lap.fromM)first--
    while(first<lastIndex && this[first+1].ms<=lap.start)first++
    var last=indexFor(lap.toM+.0001)
    while(last>first && this[last].ms>lap.end && this[last-1].meters>=lap.toM-.0001)last--
    if(last<=first)return emptyList()
    return subList(first,last+1).mapIndexed { i,p ->
        p.copy(ms=when(i){0->0L;last-first->lap.duration;else->(p.ms-lap.start).coerceIn(0,lap.duration)},
            meters=(p.meters-lap.fromM).coerceIn(0.0,lap.meters),split=i>0 && p.split)
    }
}

// A short distance window dampens noisy phone elevations. A missing elevation,
// gap, or an implausible grade stays unknown, never a synthetic zero.
private fun List<RidePoint>.gradeFor(p:RidePoint):Double? {
    val h=p.height?:return null
    if(p.split)return null
    for(i in lastIndex downTo 0) {
        val a=this[i]
        val d=p.meters-a.meters
        if(d>65.0 || p.ms-a.ms>45000 || a.height==null)return null
        if(d>=24.0)return ((h-a.height)*100/d).takeIf{it in -80.0..80.0}
        if(a.split)break
    }
    return null
}

internal fun MutableList<RidePoint>.addFix(f:Fix) {
    val last=lastOrNull()
    val split=f.startSegment || last==null
    val span=if(split)0.0 else geoDistance(last!!.gps!!,f)
    val dt=if(split)0L else (f.monoMs-last!!.gps!!.monoMs).coerceAtLeast(0)
    val time=f.activeMs?:((last?.ms?:0L)+dt)
    val speed=if(split)0.0 else f.deviceMps?.times(3.6) ?: if(dt>0)span*3600/dt else 0.0
    val p=RidePoint(time,(last?.meters?:0.0)+span,speed,f.altitude,f.downM?:0.0,split,f)
    add(p.copy(grade=gradeFor(p)))
}

internal fun rideSeries(ride:Ride,fixes:List<Fix>):List<RidePoint> {
    if(ride.id==EXAMPLE_ID)return exampleSeries()
    if(ride.isDemo)return demoSeries(ride)
    return ArrayList<RidePoint>(fixes.size).apply { fixes.forEach { addFix(it) } }
}

internal data class LiveLap(
    val number:Int=1, val active:Boolean=false, val ms:Long=0, val meters:Double=0.0,
    val descent:Double=0.0, val altitude:Double?=null, val grade:Double?=null,
    val targetM:Double?=null, val gapMs:Long?=null, val manuallyStarted:Boolean=false
)

/** An online state machine driven solely by accepted samples, not UI or GPS segment count. */
internal class LapCounter(
    private val initial:Ride,
    val series:MutableList<RidePoint> = ArrayList(),
    private val previous:List<Lap> = emptyList()
) {
    var laps=initial.laps
        private set
    private var manual:LapOrigin?=initial.manualOrigin ?: if(!initial.setup.auto) LapOrigin(0,0.0,0.0) else null
    private var summit:RidePoint?=null
    private var start:RidePoint?=null
    private var bottom:RidePoint?=null
    private var lastHeight:RidePoint?=null
    private var missing=false
    private var lastCompared:Lap?=null
    private var reference=emptyList<RidePoint>()

    fun restore(ride:Ride) {
        // Recovery resumes paused. A half-recorded automatic run must not
        // silently cross the process restart and acquire a personal best.
        if(ride.setup.auto && manual==null && ride.openAuto!=null) {
            val seed=ride.openAuto
            start=series.getOrNull(series.indexFor(seed.meters))?.copy(ms=seed.ms)
            bottom=series.asReversed().takeWhile{it.ms>=seed.ms}.minByOrNull{it.height?:Double.MAX_VALUE}
            finishAutomatic()
        }
    }

    private fun origin()=manual?:start?.let{LapOrigin(it.ms,it.meters,it.down)}
    fun decorated(ride:Ride)=ride.copy(laps=laps,manualOrigin=manual,
        openAuto=start?.let{LapOrigin(it.ms,it.meters,it.down)})

    fun advance(ride:Ride,fix:Fix?=null,receiving:Boolean=fix!=null) {
        if(ride.isDemo){
            var time=(series.lastOrNull()?.ms?.div(1000)?.plus(1)?:0L)*1000
            while(time<=ride.durationMs){
                series.add(simulatedPoint(time,ride.trail))
                inspect(series.last())
                time+=1000
            }
        }else if(fix!=null) {
            series.addFix(fix)
            inspect(series.last())
        }
        // Only settle at a stop if the provider still supplies fresh stationary
        // fixes. A missing signal is not a finish line.
        if(start!=null && ride.durationMs-(series.lastOrNull()?.ms?:0)>=18000L) {
            if(receiving || ride.isDemo)finishAutomatic() else reset()
        }
    }

    private fun inspect(p:RidePoint) {
        if(!initial.setup.auto || manual!=null)return
        if(p.split)reset()
        val previous=lastHeight
        if(p.height==null){
            // One missing height must not split a clean descent into two.
            // There is no synthetic elevation or gain for this fix.
            if(previous==null || p.ms-previous.ms>=3000L)reset() else missing=true
            return
        }
        if(missing && previous!=null){
            val span=p.meters-previous.meters
            if(p.ms-previous.ms>3000L || span>60.0 ||
                abs(p.height-previous.height!!)>max(4.0,span*.65))reset()
        }
        missing=false
        lastHeight=p
        // Waiting at the same summit belongs in the ride clock only. A
        // mid-run stop must never shorten an already established downhill.
        val departure=p.gps?.departureMs
        val crown=summit
        if(start==null && departure!=null && crown!=null && previous!=null &&
            abs(previous.meters-crown.meters)<.01 && departure>crown.ms && departure<p.ms){
            summit=crown.copy(ms=departure)
        }
        val peak=summit
        if(start==null){
            if(peak==null || p.height>=peak.height!! || p.meters-peak.meters>180 || p.ms-peak.ms>60000) {
                summit=p
            } else {
                val d=p.meters-peak.meters
                val drop=peak.height-p.height
                if(d>=40 && drop>=8.0 && drop/d>=.04 && p.ms-peak.ms>=4000) {
                    start=peak
                    bottom=p
                }
            }
        }else {
            val low=bottom?:p
            when {
                p.height<low.height!! -> bottom=p
                p.height-low.height>=6 && p.meters-low.meters>=25 ||
                    p.meters-low.meters>=90 || p.ms-low.ms>=25000 -> {
                    finishAutomatic()
                    summit=p
                }
            }
        }
    }

    private fun reset(){summit=null;start=null;bottom=null;lastHeight=null;missing=false}

    private fun finishAutomatic() {
        val from=origin()
        val to=bottom
        if(from!=null && to!=null && to.meters-from.meters>=79.999 &&
            (start?.height?:0.0)-(to.height?:0.0)>=10 && to.ms-from.ms>=8000) {
            close(from,to,true)
        }
        reset()
    }

    private fun close(from:LapOrigin,to:RidePoint,auto:Boolean):Boolean {
        if(series.size<2 || to.ms-from.ms<2000 || to.meters-from.meters<10)return false
        var begin=series.indexFor(from.meters)
        while(begin>0 && series[begin].ms>from.ms && series[begin-1].meters>=from.meters)begin--
        var end=series.indexFor(to.meters)
        while(end>begin && series[end].ms>to.ms && series[end-1].meters>=to.meters)end--
        if(end<=begin)return false
        val span=series.subList(begin,end+1)
        val continuous=(1 until span.size).none { span[it].split } &&
            span.first().ms-from.ms<=12000 && to.ms-span.last().ms<=12000
        val gates=if(continuous && to.meters-from.meters>=80) {
            List(9) { j->
                val p=span.valueAt(from.meters+(to.meters-from.meters)*j/8.0)
                if(initial.isDemo)demoGate(initial.trail,p.meters)
                else p.gps?.takeIf{it.accuracy<=20f}?.let{Gate(it.lat,it.lon)}
            }.filterNotNull()
        }else emptyList()
        val lap=Lap(from.ms,to.ms,from.meters,to.meters,max(0.0,to.down-from.down),
            span.maxOf{it.kph},auto,continuous,gates)
        val best=(previous.asSequence()+laps.asSequence()).filter { lap.matches(it) }.minOfOrNull { it.duration }
        laps=laps+lap.copy(priorBestMs=best)
        return true
    }

    fun mark(ride:Ride):String {
        val last=series.lastOrNull()?:return "等待有效定位后再分趟"
        if(ride.durationMs-last.ms>12000 && !ride.isDemo)return "定位中断，请等待有效轨迹点"
        val here=if(ride.isDemo)simulatedPoint(ride.durationMs,ride.trail) else last.copy(ms=ride.durationMs)
        val from=origin()
        if(from==null) {
            manual=LapOrigin(here.ms,here.meters,here.down)
            reset()
            return "已手动开始第 ${laps.size+1} 趟"
        }
        if(!close(from,here,false))return "至少骑行 10 米且满 2 秒后再分趟"
        manual=if(ride.setup.auto)null else LapOrigin(here.ms,here.meters,here.down)
        reset()
        return "已完成第 ${laps.size} 趟"
    }

    fun pause() {
        if(start!=null)finishAutomatic() else reset()
    }

    fun finished(ride:Ride):Ride {
        val from=manual
        val savedLaps=laps
        if(from!=null && series.isNotEmpty()){
            val last=if(ride.isDemo)simulatedPoint(ride.durationMs,ride.trail) else series.last().copy(ms=ride.durationMs)
            close(from,last,false)
        }
        // Stage the last lap on the snapshot. Retrying a failed disk write, or
        // resuming instead of saving, must not double-count this interval.
        val result=decorated(ride).copy(manualOrigin=null,openAuto=null)
        laps=savedLaps
        return result
    }

    fun live(ride:Ride):LiveLap {
        val point=if(ride.isDemo)simulatedPoint(ride.durationMs,ride.trail) else
            series.lastOrNull()?.takeIf{ride.durationMs-it.ms<=LIVE_FIX_AGE_MS}
        val from=origin()
        val state=LiveLap(laps.size+1,from!=null,altitude=point?.height,grade=point?.grade,
            manuallyStarted=manual!=null && ride.setup.auto)
        if(from==null)return state
        val length=(ride.distance-from.meters).coerceAtLeast(0.0)
        val duration=(ride.durationMs-from.ms).coerceAtLeast(0L)
        val prior=laps.lastOrNull()
        val current=state.copy(ms=duration,meters=length,descent=max(0.0,ride.descent-from.down))
        if(prior==null || prior.gates.size!=9 || length>prior.meters+15 || point==null)return current
        if(lastCompared!==prior) {
            lastCompared=prior
            reference=series.sliceLap(prior)
        }
        if(reference.isEmpty())return current
        fun gate(p:RidePoint)=if(ride.isDemo)demoGate(ride.trail,p.meters)
            else p.gps?.let{Gate(it.lat,it.lon)}
        val first=gate(series.valueAt(from.meters))?:return current
        if(gateDistance(first,prior.gates.first())>24.0)return current
        val at=reference.valueAt(length)
        val expected=if(ride.isDemo)demoGate(ride.trail,prior.fromM+length) else gate(at)?:return current
        if(gateDistance(gate(point)?:return current,expected)>38)return current
        return current.copy(targetM=prior.meters,gapMs=if(length>=20)duration-at.ms else null)
    }
}
