package cn.ridge.mtb

import java.time.*
import java.time.temporal.TemporalAdjusters
import kotlin.math.*

internal data class RideTotals(
    val rides:Int, val km:Double, val duration:Long, val climb:Double?, val elevations:Int,
    val longest:Ride?, val fastest:Ride?, val highest:Ride?
)
internal data class PeriodReport(
    val start:LocalDate,val end:LocalDate,val previousStart:LocalDate,val previousEnd:LocalDate,
    val current:RideTotals,val previous:RideTotals,val records:List<String>
)
internal fun Ride.localDay(zone:ZoneId)=Instant.ofEpochMilli(id).atZone(zone).toLocalDate()

private fun totals(rides:List<Ride>):RideTotals {
    val measured=rides.filter{it.hasDistance}
    val elevations=rides.filter{it.hasElevation}
    return RideTotals(rides.size,measured.sumOf{it.km},rides.sumOf{it.durationMs},
        elevations.takeIf{it.isNotEmpty()}?.sumOf{it.ascent},elevations.size,
        measured.maxByOrNull{it.distance},measured.filter{it.durationMs>0 && it.distance>=1000}.maxByOrNull{it.avg},
        elevations.maxByOrNull{it.ascent})
}

// Calendar periods in the rider's time zone. Compare to the same elapsed days of the previous period.
internal fun periodReport(history:List<Ride>,today:LocalDate,monthly:Boolean,offset:Int=0,
                          zone:ZoneId=ZoneId.systemDefault()):PeriodReport{
    require(offset>=0)
    val start=if(monthly)today.withDayOfMonth(1).minusMonths(offset.toLong())
        else today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(offset.toLong())
    val end=if(offset==0)today else if(monthly)start.plusMonths(1).minusDays(1) else start.plusDays(6)
    val previous=if(monthly)start.minusMonths(1) else start.minusWeeks(1)
    val through=if(offset!=0)start.minusDays(1) else minOf(start.minusDays(1),previous.plusDays(end.toEpochDay()-start.toEpochDay()))
    val rides=history.filterNot{it.isDemo}.groupBy{it.localDay(zone)}
    fun range(a:LocalDate,b:LocalDate)=totals(rides.filterKeys{it in a..b}.values.flatten())
    val current=range(start,end)
    val past=totals(rides.filterKeys{it<start}.values.flatten())
    val records=buildList {
        current.longest?.let{if(it.distance>(past.longest?.distance?:0.0))add("最远单次 "+it.kmText+" km")}
        current.highest?.let{if(it.ascent>(past.highest?.ascent?:0.0))add("单次爬升 "+it.upText+" m")}
        current.fastest?.let{if(it.avg>(past.fastest?.avg?:0.0))add("最高均速 "+it.averageText+" km/h")}
    }
    return PeriodReport(start,end,previous,through,current,range(previous,through),records)
}

internal data class RouteEffort(val ride:Ride,val splits:List<Long?>)
internal data class RouteHistory(val current:RouteEffort,val matches:List<RouteEffort>)

// Reject unrelated parallel streets, backwards rides and excursions even when lengths are similar.
internal fun sameCourse(a:TrackGeometry,b:TrackGeometry):Boolean{
    val length=min(a.meters,b.meters)
    if(length<300 || abs(a.meters-b.meters)>min(250.0,length*.055))return false
    if(a.fixes.size<6 || b.fixes.size<6)return false
    val n=(length/60).roundToInt().coerceIn(24,512)
    var total=0.0
    for(i in 0..n){
        val fraction=i.toFloat()/n
        val delta=geoDistance(a.cursor(fraction)?:return false,b.cursor(fraction)?:return false)
        if(delta>if(i==0 || i==n)40 else 65)return false
        total+=delta
    }
    return total/(n+1)<=25
}

// Interpolate only within recorded legs. No guessed split when either a gap or missing time crosses it.
internal fun splitTimes(path:TrackGeometry):List<Long?> {
    val fixes=path.fixes
    if(fixes.size<2 || path.meters<=0)return List(4){null}
    val active=fixes.all{it.activeMs!=null}
    fun time(i:Int)=if(active)fixes[i].activeMs!! else fixes[i].whenMs
    fun boundary(k:Int):Long {
        val f=k/4f
        val i=path.indexAt(f)
        if(i==fixes.lastIndex)return time(i)
        return time(i)+((time(i+1)-time(i))*path.fractionAt(i,f)).roundToLong()
    }
    val missing=BooleanArray(4)
    for(i in 1..fixes.lastIndex){
        if(fixes[i].startSegment || time(i)<time(i-1) || (!active && time(i-1)<=0) ||
            (time(i)==time(i-1) && path.distances[i]>path.distances[i-1])){
            for(k in 0..3)if(path.distances[i-1]<=path.meters*(k+1)/4 && path.distances[i]>=path.meters*k/4)missing[k]=true
        }
    }
    return List(4){k->(boundary(k+1)-boundary(k)).takeIf{it>0 && !missing[k]}}
}

internal fun routeHistory(ride:Ride,history:List<Ride>,points:(Long)->List<Fix>):RouteHistory{
    val path=TrackGeometry(points(ride.id))
    val older=history.asSequence().filter{!it.isDemo && it.id<ride.id && it.durationMs>0 && it.fixes>=6 &&
        abs(it.distance-ride.distance)<=max(60.0,ride.distance*.10)}
        .sortedByDescending{it.id}.mapNotNull{r->
            val candidate=TrackGeometry(points(r.id))
            if(sameCourse(path,candidate))RouteEffort(r,splitTimes(candidate)) else null
        }.toList()
    return RouteHistory(RouteEffort(ride,splitTimes(path)),older)
}
