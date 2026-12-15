package cn.ridge.mtb

import kotlin.math.*

// A map observation is independent of the line stored in the ride journal.
// No last-known location is carried across a pause or a loss of signal.
internal fun Meter.livePosition(now:Long):Fix? =
    lastGood?.takeIf{ !isPaused && now-it.monoMs in 0L..LIVE_FIX_AGE_MS }

// Lay the accuracy disk out in metres so zoom, device density and latitude
// don't change its meaning. The last vertex closes the polygon exactly.
internal fun Fix.accuracyRing():List<Gate> {
    if(accuracy !in .01f..MAP_ERROR_M || lat !in -90.0..90.0 || lon !in -180.0..180.0)
        return emptyList()
    val lat0=Math.toRadians(lat)
    val arc=accuracy/6371000.0
    val r=sin(arc)
    val z=cos(arc)
    val s=sin(lat0)
    val c=cos(lat0)
    return buildList {
        repeat(48) { i->
            val angle=-i*PI/24
            val north=r*cos(angle)
            val east=r*sin(angle)
            val x=c*z-s*north
            val y=s*z+c*north
            add(Gate(Math.toDegrees(atan2(y,hypot(x,east))),
                (lon+Math.toDegrees(atan2(east,x))+540.0)%360.0-180.0))
        }
        add(first())
    }
}

// A map fix is never passed to Meter. Keep recent GPS readings in preference to
// a less accurate update from a network provider, but expire a stale blue dot.
internal const val MAP_ERROR_M=3500f
internal const val MAP_AGE_MS=30000L

internal fun Fix?.freshMapFix(now:Long):Fix? = this?.takeIf {
    it.accuracy in .01f..MAP_ERROR_M && it.lat in -90.0..90.0 && it.lon in -180.0..180.0 &&
        now-it.monoMs in 0..MAP_AGE_MS
}

internal fun preferredMapFix(readings:List<Fix>,now:Long):Fix? =
    readings.mapNotNull{it.freshMapFix(now)}.sortedWith(compareBy<Fix>{it.monoMs}.thenBy{it.accuracy})
        .fold(null as Fix?){best,fix->chooseMapFix(best,fix,now)}

internal fun chooseMapFix(old:Fix?,candidate:Fix?,now:Long):Fix? {
    val previous=old.freshMapFix(now)
    val next=candidate.freshMapFix(now)?:return previous
    if(previous==null)return next
    val elapsed=next.monoMs-previous.monoMs
    if(elapsed<0){
        // A provider can deliver a GPS fix just after a newer network estimate.
        // Use it only within the same second and inside the coarse error circle.
        return if(elapsed>=-1000L && next.accuracy<previous.accuracy*.5f &&
            geoDistance(previous,next)<=previous.accuracy+next.accuracy+6)next else previous
    }
    if(elapsed==0L && next.accuracy>=previous.accuracy)return previous
    if(elapsed<=LIVE_FIX_AGE_MS){
        if(next.accuracy>previous.accuracy*1.5f)return previous
        if(next.accuracy>=previous.accuracy*.65f &&
            geoDistance(previous,next)>previous.accuracy+next.accuracy+40*elapsed/1000.0+6)return previous
    }
    return next
}
// Keep the marker accurate at every fix while avoiding constant camera
// animations from sub-metre jitter. Compare against the last camera target,
// not the previous GPS callback, so slow continuous motion still accumulates.
internal fun shouldFollowFix(anchor:Fix?,next:Fix?):Boolean {
    if(next==null || anchor==null)return true
    if(abs(mapZoom(next.accuracy)-mapZoom(anchor.accuracy))>.35)return true
    if(next.monoMs-anchor.monoMs !in 0L..MAP_AGE_MS)return true
    return geoDistance(anchor,next)>min(anchor.accuracy,next.accuracy).toDouble().times(.20).coerceIn(.75,5.0)
}

// Exclude both system bars and the sheet before allocating touch targets.
// A 58 dp title, 32 dp attribution band and 8 dp gap stay clear at any stop.
internal fun mapToolCount(usableHeight:Float):Int =
    ((usableHeight-98f+7f)/51f).toInt().coerceIn(0,3)

internal fun mapZoom(error:Float):Double =
    (16.15-log2((error/24.0).coerceAtLeast(1.0))).coerceIn(8.0,16.15)
