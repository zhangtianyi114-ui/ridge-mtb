package cn.ridge.mtb

import kotlin.math.*

// Negative ID is reserved for the in-memory lesson. No stub ride or GPS fix is
// inserted into the user's journal, history, GPX files, or personal bests.
internal const val EXAMPLE_ID=-101L
internal const val RUN_SHAPE="M54 30 C75 23 71 39 93 37 Q122 35 117 49 L113 57 Q110 66 125 57 L148 40 C159 30 179 28 168 45 L154 66 Q150 76 161 71 L208 44 C223 35 229 43 216 55 L193 78 C185 88 196 90 210 86 L257 68 C280 61 284 71 267 80 L229 99 C217 105 222 112 241 110 L279 103 Q302 101 295 111 L273 128 Q269 133 276 137 L310 140 C331 141 332 149 318 153 L296 162 C286 166 290 174 299 178 L336 191 Q351 198 372 187"

internal val exampleRide:Ride by lazy {
    var seconds=0L
    var meters=0.0
    val laps=listOf(222,208,199).mapIndexed { i,s ->
        seconds+=listOf(1130,1219,1174)[i]
        meters+=listOf(4210,4620,4290)[i]
        val lap=Lap(seconds*1000,(seconds+s)*1000,meters,meters+1840,184.0,
            listOf(42.6,45.2,46.8)[i],true,true,
            List(9){Gate(0.0,it*230.0/111195)},listOf(null,222000L,208000L)[i])
        seconds+=s
        meters+=1840
        lap
    }
    Ride(EXAMPLE_ID,0,durationMs=4152000,distance=18640.0,ascent=642.0,topKph=46.8,
        setup=RideSetup(RideMode.ENDURO,"Enduro 29″"),descent=642.0,movingMs=4152000,
        elapsedMs=5192000,laps=laps)
}

// Build a speed trace whose integral gives exactly the displayed distance,
// while keeping the peak and finishing time of each example run.
internal fun exampleSeries():List<RidePoint> = buildList {
    var baseMs=0L
    var baseM=0.0
    val samples=600
    exampleRide.laps.forEachIndexed { i,lap ->
        val climb=lap.fromM-baseM
        val climbTime=lap.start-baseMs
        for(j in (if(i==0)0 else 1)..300) {
            val u=j/300.0
            val height=498+214*min(u/.85,1.0)-30*max(0.0,(u-.85)/.15)
            add(RidePoint(baseMs+(climbTime*u).roundToLong(),baseM+u*climb,
                climb*3600/climbTime,height,i*214+30*max(0.0,(u-.85)/.15),
                grade=if(u<.85)21400/(.85*climb) else -3000/(.15*climb)))
        }
        removeAt(lastIndex)
        val rhythm=DoubleArray(samples+1){ j ->
            val x=j*2.0*PI/samples
            .5-.22*cos(x*6.4)-.11*sin(x*11.5)-.07*cos(x*21)-.032*sin(x*49+i)+
                (2-i)*(.041*sin(j*.145+i)+.044*cos(j*.065+2*i))-
                (2-i)*.088*exp(-((j-348)/12.0).pow(2))
        }
        val min=rhythm.min()
        val span=rhythm.max()-min
        val rel=rhythm.map{(it-min)/span}
        fun speed(j:Int,low:Double)=low+(lap.top-low)*rel[j]
        fun time(j:Int,low:Double)=lap.meters*7200/samples/(speed(j-1,low)+speed(j,low))
        var low=2.0
        var high=lap.top
        repeat(34) {
            val mid=(low+high)/2
            if((1..samples).sumOf{time(it,mid)}>lap.duration)low=mid else high=mid
        }
        var ms=0.0
        fun altitude(u:Double)=682-184*u+4.3*sin(u*4*PI)+1.8*sin(u*12*PI)+.59*sin(u*22*PI)
        for(j in 0..samples) {
            val u=j.toDouble()/samples
            if(j>0)ms+=time(j,high)
            val grade=(altitude(u+.008)-altitude(u-.008))*100/(.016*lap.meters)
            add(RidePoint(lap.start+ms.roundToLong(),lap.fromM+u*lap.meters,speed(j,high),
                altitude(u),i*214+30+u*184,grade=grade))
        }
        baseMs=lap.end
        baseM=lap.toM
    }
}

// Regular interactive simulator, independent of the lesson. It advances in
// actual elapsed time and uses the same descent detector as the GPS service.
internal fun simulatedClimb(m:Double)=floor(m/720)*36+(m%720-360).coerceAtLeast(0.0)*.10

internal fun simulatedPoint(ms:Long,trail:Int):RidePoint {
    val t=ms/1000.0
    val meters=(24.8*t+18.4*(1-cos(t/4))+33.0*(1-cos(t/15)))/3.6
    val speed=24.8+sin(t/4.0)*4.6+sin(t/15)*2.2
    val phase=meters%720
    val down=floor(meters/720)*36+min(360.0,phase)*.10
    val altitude=trails[trail].high+simulatedClimb(meters)-down
    return RidePoint(ms,meters,speed,altitude,down,grade=if(phase<360)-10.0 else 10.0)
}

internal fun demoGate(trail:Int,meters:Double):Gate {
    val turn=meters/(trails[trail].km*1000)*2*PI
    val radius=trails[trail].km*1000/(2*PI*111195)
    return Gate(trail+sin(turn)*radius,cos(turn)*radius)
}

internal fun demoSeries(ride:Ride):List<RidePoint> = buildList {
    for(ms in 0L until ride.durationMs step 1000L)add(simulatedPoint(ms,ride.trail))
    add(simulatedPoint(ride.durationMs,ride.trail))
}
