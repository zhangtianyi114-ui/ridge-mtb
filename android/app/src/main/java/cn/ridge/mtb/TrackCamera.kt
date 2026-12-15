package cn.ridge.mtb

/** Only an explicit framing command may leave a user-selected viewport. */
internal class TrackCamera {
    var manual=false
        private set
    private var lastRequest:Int?=null
    private var lastFollow=false

    fun browse():Boolean {
        if(manual)return false
        manual=true
        return true
    }

    fun reframe(changed:Boolean,request:Int,follow:Boolean):Boolean {
        val explicit=lastRequest!=request || lastFollow!=follow && (!manual || follow)
        lastRequest=request
        lastFollow=follow
        if(explicit)manual=false
        return explicit || (changed && !manual)
    }
}

// The user can read a switchback without fighting GPS or losing follow forever.
// A recording returns to follow sooner than a route preview. Pausing suspends it.
internal fun recenterDelayMs(recording:Boolean,paused:Boolean)=when {
    paused -> 0L
    recording -> 7_000L
    else -> 12_000L
}

// Fitting is north-up, flat and unrotated. Web Mercator projects each axis
// monotonically, so preserve the points with the four extremes exactly. Retain
// all coordinates at the date line to let the SDK choose the wrapping direction.
internal fun frameIndices(points:List<Fix>):List<Int>{
    if(points.size<5)return points.indices.toList()
    var south=0;var north=0;var west=0;var east=0
    points.forEachIndexed { index,p->
        if(p.lat<points[south].lat)south=index
        if(p.lat>points[north].lat)north=index
        if(p.lon<points[west].lon)west=index
        if(p.lon>points[east].lon)east=index
    }
    if(points[east].lon-points[west].lon>180)return points.indices.toList()
    return listOf(south,north,west,east).distinct()
}
