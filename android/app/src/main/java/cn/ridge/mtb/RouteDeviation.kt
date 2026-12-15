package cn.ridge.mtb

import kotlin.math.*

/** Horizontal distance to a short, local guide. Never project across a GPX break.
 * Distance is used only for the on-screen cue, never to modify a recorded position. */
internal fun TrackGeometry.separation(fix:Fix):Double? {
    val xScale=111195.0*cos(Math.toRadians(fix.lat))
    fun x(lon:Double) = ((lon-fix.lon+540.0)%360.0-180.0)*xScale
    var best=Double.POSITIVE_INFINITY
    for(range in lines){
        var ax=x(fixes[range.first].lon)
        var ay=(fixes[range.first].lat-fix.lat)*111195.0
        for(i in range.first+1..range.last){
            val b=fixes[i]
            val bx=x(b.lon)
            val by=(b.lat-fix.lat)*111195.0
            val dx=bx-ax
            val dy=by-ay
            if(abs(dx)<=180*xScale){
                val length=dx*dx+dy*dy
                val t=if(length==0.0)0.0 else (-(ax*dx+ay*dy)/length).coerceIn(0.0,1.0)
                val px=ax+t*dx
                val py=ay+t*dy
                best=min(best,px*px+py*py)
            }
            ax=bx
            ay=by
        }
    }
    // The local projection is for nearby segments. Use a spherical estimate
    // to the nearest vertex when the rider is far from the guide.
    return when{
        lines.isEmpty()->null
        best>25000000.0->fixes.minOf{geoDistance(fix,it)}
        else->sqrt(best)
    }
}
internal data class RouteAlert(val metres:Int,val previouslyOnRoute:Boolean)

internal class DeviationCheck(private val path:TrackGeometry){
    private var last:Long?=null
    private var first:Long?=null
    private var count=0
    private var joined=false
    private var notice:RouteAlert?=null
    private fun clear(){
        first=null
        count=0
        notice=null
    }
    fun update(f:Fix?):RouteAlert?{
        if(f==null || f.accuracy !in .01f..15f){last=null;clear();return null}
        val gap=last?.let{f.monoMs-it}
        if(gap!=null && gap<=0)return notice
        if(gap==null || gap>LIVE_FIX_AGE_MS)clear()
        last=f.monoMs
        val d=path.separation(f)?:return null
        if(d<=25){
            joined=true
            clear()
        }else if(d>=50 || notice!=null){
            if(first==null)first=f.monoMs
            if(++count>=3 && f.monoMs-first!!>=4000L)notice=RouteAlert(d.roundToInt(),joined)
        }else clear()
        return notice
    }
}
