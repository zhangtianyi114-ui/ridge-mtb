package cn.ridge.mtb

import java.io.Writer
import java.time.Instant
import java.util.Locale
import kotlin.math.*

data class Fix(val lat:Double,val lon:Double,val altitude:Double?,val accuracy:Float,
               val whenMs:Long,val monoMs:Long,val deviceMps:Double?=null,val startSegment:Boolean=false,
               val activeMs:Long?=null,val downM:Double?=null,
               val speedErrorMps:Double?=null,
               // Transient hint for automatic laps. Only the resulting start
               // time, never extra stationary samples, goes in the journal.
               val departureMs:Long?=null)

data class Ride(
    val id:Long, val trail:Int=-1, val durationMs:Long=0, val distance:Double=0.0,
    val ascent:Double=0.0,val topKph:Double=0.0,val photo:String="",val fixes:Int=0,
    val setup:RideSetup=RideSetup(), val descent:Double=0.0, val movingMs:Long=0L,
    val elapsedMs:Long=durationMs, val laps:List<Lap> = emptyList(),
    val manualOrigin:LapOrigin?=null, val openAuto:LapOrigin?=null,
    val hasMetrics:Boolean=true,
    val hasElevation:Boolean=trail>=0 || ascent>0.0 || descent>0.0,
    val hasDistance:Boolean=trail>=0 || distance>0.0
) {
    val seconds get() = (durationMs/1000).toInt()
    val km get() = distance/1000.0
    val isDemo get() = trail>=0
    val verticalName get()=if(setup.mode.downhill)"下降" else "爬升"
    val verticalText get()=if(setup.mode.downhill)downText else upText
    val upText get()=if(hasElevation)ascent.roundToInt().toString() else "—"
    val downText get()=if(hasElevation)descent.roundToInt().toString() else "—"
    val kmText get()=if(hasDistance)decimal(km,2) else "—"
    val peakText get()=if(hasDistance)decimal(topKph) else "—"
    val averageText get()=if(hasDistance && durationMs>0)decimal(avg) else "—"
    val movingAvg get()=if(movingMs>0L)distance*3600/movingMs else 0.0
    val avg get()=if(durationMs<=0)0.0 else distance*3600/durationMs
}

fun geoDistance(a:Fix, b:Fix):Double {
    val rad = Math.PI/180
    val angle = sin((b.lat-a.lat)*rad/2).pow(2)+
            cos(a.lat*rad)*cos(b.lat*rad)*sin((b.lon-a.lon)*rad/2).pow(2)
    return 12742000.0*asin(sqrt(angle.coerceIn(0.0,1.0)))
}

// Same freshness window for GPS status and the speed readout. Do not
// bridge long gaps even if the recovered coordinate is physically plausible.
internal const val LIVE_FIX_AGE_MS=5000L
// A slow climb may accumulate several seconds of individually fresh fixes.
private const val SPEED_CHECK_WINDOW_MS=12000L
internal const val MAX_FIX_ERROR_M=24f

/** Monotonic time for timing. Never count a chord across a pause or a long gap. */
class Meter(val initial:Ride,now:Long,paused:Boolean=false) {
    private val created=now
    private var started=now
    private var pausedAt=now
    private var moving=initial.movingMs
    private var descent=initial.descent
    private var held=initial.durationMs
    private var total=initial.distance
    private var climb=initial.ascent
    private var peak=initial.topKph
    private var count=initial.fixes
    private var last:Fix?=null
    private var legStart:Fix?=null
    private var lastAlt:Double?=null
    private var altPivot:Double?=null
    private var heightDirection=0
    private var priorHeight:Double?=null
    private var previousRaw:Double?=null
    private var previousStepM=0.0
    private var unconfirmedHeight:Double?=null
    private var heightTime:Long?=null
    private val elevationNoise=ArrayDeque<Double>()
    private var pivotAt=0.0
    private var hasElevation=initial.hasElevation
    private var hasDistance=initial.hasDistance
    // Keep tentative movement separate from the saved line. A single
    // offset fix after a long stop cannot establish distance or a peak.
    private var motionOrigin:Fix?=null
    private var pendingLength=0.0
    private val evidence=ArrayDeque<Fix>()
    private var pendingSteps=0
    private var stillSamples=0
    private var stoppedFix:Fix?=null
    private val stoppedAt get()=stoppedFix?.monoMs
    private var lastSpeed=0.0
    private var lastStepMps=0.0
    private var lastSensorMps:Double?=null
    private var waitingForPace=false
    private val velocity=RideSpeed()
    var lastGood:Fix?=null
        private set
    var isPaused=paused
        private set
    var photo=initial.photo
    // A fresh, measured GPS sample may already exist when the pause tap wins
    // the race with the callback. Never start a segment or project a finish.
    internal fun acceptAtPause(f:Fix,cutoff:Long):Fix? {
        val previous=lastGood?:return null
        if(isPaused || f.startSegment || cutoff-f.monoMs !in 0L..1500L ||
            cutoff-previous.monoMs !in 350L..LIVE_FIX_AGE_MS ||
            f.monoMs-previous.monoMs !in 350L..LIVE_FIX_AGE_MS)return null
        return accept(f)
    }
    fun duration(now:Long):Long = held+if(isPaused) 0 else max(0L,now-started)
    fun pause(now:Long) {
        if (isPaused) return
        held = duration(now)
        pausedAt=now
        isPaused=true
        resetLocation()
    }
    fun resume(now:Long) {
        if (!isPaused) return
        started=now
        isPaused=false
        resetLocation()
    }
    private fun resetLocation(){
        last=null
        legStart=null
        lastGood=null
        lastSensorMps=null
        resetMotion()
        lastSpeed=0.0
        resetHeight()
    }
    private fun clearEvidence(){
        motionOrigin=null
        pendingLength=0.0
        pendingSteps=0
        evidence.clear()
    }
    // Noisy fixes may zigzag even on a straight climb. Compare the centres
    // of two disjoint groups. They are only evidence, never saved points.
    private fun hasTrend(origin:Fix,f:Fix,threshold:Double):Boolean {
        if(evidence.isEmpty())evidence.add(origin)
        evidence.add(f)
        if(evidence.size>60)evidence.removeFirst()
        if(evidence.size<6)return false
        val n=min(8,evidence.size/2)
        fun center(start:Int):Fix {
            var lat=0.0
            var lonDelta=0.0
            for(i in start until start+n){
                lat+=evidence[i].lat
                lonDelta+=(evidence[i].lon-f.lon+540.0)%360.0-180.0
            }
            return f.copy(lat=lat/n,lon=(f.lon+lonDelta/n+540.0)%360.0-180.0)
        }
        // Short groups have more scatter. Ask for stronger separation until
        // enough positions have arrived to distinguish movement from drift.
        val confidence=max(threshold,max(origin.accuracy,f.accuracy)*4.65/sqrt(n.toDouble()))
        return geoDistance(center(0),center(evidence.size-n))>=confidence
    }
    private fun resetMotion(){
        waitingForPace=false
        clearEvidence()
        stillSamples=0
        stoppedFix=null
    }
    private fun resetHeight(){
        lastAlt=null
        altPivot=null
        heightDirection=0
        priorHeight=null
        previousRaw=null
        previousStepM=0.0
        unconfirmedHeight=null
        heightTime=null
        elevationNoise.clear()
        pivotAt=total
    }
    fun speedKph(now:Long):Double {
        if (isPaused) return 0.0
        if (initial.isDemo) {
            val t=duration(now)/1000.0
            return (24.8+sin(t/4.0)*4.6+sin(t/15)*2.2).coerceIn(12.0,36.0)
        }
        return if(now-(lastGood?.monoMs?:0)>LIVE_FIX_AGE_MS) 0.0 else lastSpeed
    }
    fun accept(f:Fix):Fix? {
        val recent=lastGood
        if (isPaused || initial.isDemo || f.accuracy !in 0.01f..MAX_FIX_ERROR_M ||
            f.lat !in -90.0..90.0 || f.lon !in -180.0..180.0 || f.monoMs<started ||
            (recent!=null && f.monoMs-recent.monoMs<350L))return null
        val prev=last
        val sinceGood=if(recent==null)0L else f.monoMs-recent.monoMs
        var segment=f.startSegment || prev==null || recent==null || sinceGood>LIVE_FIX_AGE_MS
        var distance=0.0
        var recordedKph=0.0
        if(!segment){
            checkNotNull(prev)
            checkNotNull(recent)
            distance=geoDistance(prev,f)
            val interval=f.monoMs-prev.monoMs
            val step=geoDistance(recent,f)
            val stepSeconds=sinceGood/1000.0
            val speed=f.deviceMps?.takeIf {
                it in 0.0..40.0 && (f.speedErrorMps==null || f.speedErrorMps in 0.0..1.5)
            }
            val precise=speed!=null && f.speedErrorMps!=null && f.speedErrorMps<=.55
            val previousSpeed=lastSpeed/3.6
            val noise=hypot(f.accuracy.toDouble(),recent.accuracy.toDouble()).coerceIn(6.0,18.0)
            // Use the last fresh position as well as the last saved point.
            // A long stop cannot make a one-second jump physically plausible.
            if(distance>40*interval/1000.0 || step>40*stepSeconds+noise)return null
            val limit=if(speed==null || speed<.45)max(15.0,previousSpeed+9)
                else max(previousSpeed,speed)+5
            if(step>limit*stepSeconds+noise)return null

            val uncertainty=max(prev.accuracy,f.accuracy).toDouble()
            val coarse=uncertainty>=7.0
            val reliableMoving=precise && speed>=1.5
            val evidenceNeeded=speed==null || speed<.45 || coarse && !reliableMoving
            val repeated=step<.25*stepSeconds
            // Batched fixes can arrive just before a stop. A repeated endpoint
            // may confirm a withheld leg only while its speed and bearing agree
            // with the preceding leg. Never infer a point beyond the GPS fix.
            val wasWaiting=waitingForPace
            waitingForPace=false
            val catchUp=wasWaiting && repeated && step<=.45 && stoppedAt==null &&
                interval in 900..4100 && sinceGood<=1800 && !coarse && recent.accuracy<7f &&
                distance>max(4.0,uncertainty*1.2) && legStart?.let { a->
                    val pace=recent.deviceMps?:return@let false
                    val average=distance*1000/interval
                    pace in 2.0..32.0 && (recent.speedErrorMps?:0.0) in 0.0..0.8 &&
                        prev.monoMs-a.monoMs in 450..3600 &&
                        abs(lastStepMps-pace)<=max(.8,pace*.28) &&
                        average in pace*.56..pace*1.12 &&
                        geoDistance(a,f)>=(geoDistance(a,prev)+distance)*.995
                }==true
            if(repeated && !catchUp){
                // At a trailhead the receiver often reports identical fixes for
                // several seconds. Keep a stable elevation reference fresh,
                // without adding height changes, distance or moving time.
                val reference=previousRaw
                val heightAt=heightTime
                if(reference!=null && heightAt!=null && f.monoMs-heightAt<=LIVE_FIX_AGE_MS &&
                    f.altitude!=null && abs(f.altitude-reference)<=1.5)heightTime=f.monoMs
                // Some receivers repeat one coordinate and catch up on the
                // next tick. Removing that one second doubles the next speed.
                stillSamples++
                if(stillSamples>=2) {
                    stoppedFix=f
                    clearEvidence()
                }
                lastSpeed=0.0
                lastGood=f
                return null
            }
            stillSamples=0
            val origin=motionOrigin?:recent.also{motionOrigin=it}
            pendingLength+=step
            pendingSteps++
            val net=geoDistance(origin,f)
            val elapsed=f.monoMs-origin.monoMs
            val minTravel=max(5.0,uncertainty*1.35)
            val trend=evidenceNeeded && hasTrend(origin,f,minTravel)
            val coherent=trend || net>=pendingLength*.95 && net>=.32*elapsed/1000.0
            val confirmed=coherent && pendingSteps>=3 && min(net,distance)>=minTravel &&
                (!evidenceNeeded || trend || net>=uncertainty*2.6 || pendingSteps>=5)
            val straight=net>=pendingLength*.998 && pendingSteps>=2 && net>uncertainty*1.5
            val movingInterval=f.monoMs-(stoppedAt?:prev.monoMs)
            // Wait for more distance when a short step falls inside the
            // error circle and well short of the receiver's speed estimate.
            val insideNoise=precise && speed>=1.5 && distance<uncertainty*1.6 &&
                distance<speed*movingInterval/1000*.88 && !confirmed
            val threshold=when {
                precise && speed>=.65 -> (uncertainty*.39).coerceIn(1.6,9.0)
                speed==null -> (uncertainty*1.15).coerceIn(3.5,17.0)
                else -> (uncertainty*.67).coerceIn(2.8,14.0)
            }
            val displaced=stoppedFix?.let{geoDistance(prev,it)>max(3.0,uncertainty*.75)}==true
            // A receiver may deliver several delayed positions in succession.
            // Independently check the previous recorded leg and both headings
            // before crediting a slightly early point on a straight traverse.
            val followsPace=speed!=null && speed>=2 && !coarse && stoppedAt==null &&
                distance>=uncertainty*1.5 && movingInterval in 650..3500 &&
                (f.speedErrorMps?:0.0) in 0.0..0.8 &&
                legStart?.let { a->
                    val span=geoDistance(a,f)
                    val previous=geoDistance(a,prev)
                    val regular=abs(previous-distance)<distance*.1
                    val tolerance=if(regular).17 else .14
                    prev.monoMs-a.monoMs in 450..3600 &&
                        abs(lastStepMps-speed)<=speed*.25 &&
                        span>=(previous+distance)*.9998 &&
                        abs(span*1000/(f.monoMs-a.monoMs)-speed)<=speed*tolerance
                }==true
            // After a late one-second fix, the following sample can cover two
            // steps at once. Only pair the intervals when the previous one was
            // measurably short on distance, both speed readings agree and the
            // combined displacement accounts for the delay on a straight line.
            val recoveredCadence=speed!=null && precise && speed in 2.5..30.0 && !coarse &&
                stoppedAt==null && !displaced && movingInterval in 650L..2200L &&
                lastSensorMps?.let { abs(it-speed)<=speed*.09 }==true &&
                lastStepMps in speed*.42..speed*.77 &&
                distance*1000/movingInterval in speed*1.15..speed*2.05 &&
                legStart?.let { a->
                    val span=f.monoMs-a.monoMs
                    val prior=geoDistance(a,prev)
                    a.accuracy<7f && span in 1800L..4200L && prior>uncertainty &&
                        geoDistance(a,f)>=(prior+distance)*.9995 &&
                        abs((prior+distance)*1000/span-speed)<=speed*.075
                }==true
            val tooFast=speed!=null && speed>=.65 && !displaced && !recoveredCadence &&
                movingInterval<SPEED_CHECK_WINDOW_MS && when {
                    precise || !coarse -> {
                        // Allow receiver batching and a persistent discrepancy, but
                        // wait for another sample on a single noisy overestimate.
                        val supported=confirmed || !coarse && (straight || prev.startSegment ||
                            abs(step/stepSeconds-lastStepMps)<.25)
                        val seconds=movingInterval/1000.0
                        val allowance=when {
                            stoppedAt!=null && movingInterval<1000 -> speed*1.10+.2
                            followsPace -> speed*1.4+.2
                            supported -> speed*1.25+.2
                            movingInterval<900 && moving>0 -> speed*1.45+1
                            precise && speed>=1.5 -> speed*1.01+.08
                            else -> speed*1.03+.18
                        }
                        distance>seconds*allowance
                    }
                    else -> movingInterval<2000L && distance>movingInterval/1000.0*(speed*1.45+1)
                }
            // Without a velocity reading, a lone fix a few metres away is
            // ambiguous. Two aligned steps of similar pace or a displacement
            // well outside the error radius across a longer interval can
            // establish motion before the longer trend window fills.
            val established=if(speed==null && !coarse){
                val steady=straight && (pendingSteps>=3 || elapsed>sinceGood &&
                    abs(step/stepSeconds-(pendingLength-step)*1000/(elapsed-sinceGood))<.35)
                // On an established straight section the last confirmed leg
                // supplies the second observation. Require matching direction
                // AND pace. Do not extend a stop, a jump or a segment break.
                val continues=legStart?.let { a->
                    pendingSteps==1 && stoppedAt==null && prev.monoMs==recent.monoMs &&
                        sinceGood in 650..1800 && prev.monoMs-a.monoMs<=4000 &&
                        lastStepMps>=1.5 && abs(step/stepSeconds-lastStepMps)<.35 &&
                        geoDistance(a,f)>=(geoDistance(a,prev)+step)*.999
                }==true
                steady || continues || pendingSteps==1 && distance>uncertainty*2.5 &&
                    (sinceGood>=1800 || stoppedAt!=null && stepSeconds<=2 &&
                        abs(step/stepSeconds-lastStepMps)<1.0)
            }else false
            // A motion estimate using the pre-stop origin does not prove the
            // first post-stop jump. Require fresh evidence after a noisy wait.
            val staleOrigin=stoppedFix?.let{it.monoMs>origin.monoMs}==true
            val justStopped=staleOrigin && evidenceNeeded && movingInterval<3000L
            if(!catchUp && (justStopped || insideNoise || distance<threshold || tooFast ||
                        evidenceNeeded && !confirmed && !established)) {
                waitingForPace=tooFast && !evidenceNeeded
                // Reject wandering positions without losing the time of a
                // coherent low-speed climb whose device speed stays at zero.
                if(evidenceNeeded && !coherent) {
                    if(pendingSteps>=60) {
                        stoppedFix=f
                        clearEvidence()
                    }else if((precise && speed<.45 && pendingSteps>=5 && elapsed>=4000 ||
                                speed==null && elapsed>=18000 && pendingSteps>=12) &&
                            net<pendingLength*.45){
                        // Keep the evidence window intact. Restarting it on every
                        // jitter sample makes three random steps look intentional.
                        stoppedFix=f
                    }
                }
                lastGood=f
                // A stationary result can still carry a valid altitude.
                // Keep the vertical window alive during a slow, coherent climb.
                if(coherent && heightTime!=null && f.altitude?.let{it in -12000.0..10000.0}==true &&
                    f.monoMs-heightTime!!<=LIVE_FIX_AGE_MS)heightTime=f.monoMs
                lastSpeed=if(!evidenceNeeded && speed>=.5 && interval<=4500 &&
                    speed<=step/stepSeconds+4) speed*3.6 else 0.0
                return null
            }
            // A static receiver may have drifted away from the recorded line.
            // Do not charge that offset to the first second back on the bike.
            if(displaced){
                segment=true
                distance=0.0
            }else{
                val estimated=distance*1000.0/movingInterval
                if(estimated>40.0)return null
                lastStepMps=if(recoveredCadence)checkNotNull(speed) else estimated
                val credible=speed?.takeIf {
                    it>=.45 && it<=estimated+max(2.0,estimated*.6) &&
                        estimated<=it*2.6+3
                }
                // A stop removes the preceding sprint from the rolling window.
                if(stoppedAt!=null)velocity.reset()
                val uncertainDirection=net<pendingLength*.95
                recordedKph=velocity.measure(distance,movingInterval,credible,
                    if(uncertainDirection)uncertainty else 0.0)*3.6
                lastSpeed=when{
                    catchUp -> 0.0
                    credible!=null -> credible*3.6
                    uncertainDirection -> recordedKph
                    else -> estimated*3.6
                }
                moving+=movingInterval
                peak=max(peak,recordedKph)
                hasDistance=true
            }
        }
        if(segment){
            lastStepMps=0.0
            velocity.reset()
            resetHeight()
            lastSpeed=0.0
        }
        val departure=if(segment)null else stoppedAt?.let{duration(it)}
        resetMotion()
        lastSensorMps=f.deviceMps?.takeIf{
            !segment && f.speedErrorMps!=null && f.speedErrorMps in 0.0..0.55 && it in 2.5..30.0
        }
        lastGood=f
        legStart=if(segment)null else prev
        total+=distance
        val elevation=height(f,distance)
        count++
        return f.copy(startSegment=segment,activeMs=duration(f.monoMs),downM=descent,
            altitude=elevation,deviceMps=recordedKph/3.6,speedErrorMps=null,departureMs=departure).also{last=it}
    }

    private fun height(f:Fix,distance:Double):Double? {
        if(heightTime?.let{f.monoMs-it>LIVE_FIX_AGE_MS}==true)resetHeight()
        val raw=f.altitude?.takeIf{it in -12000.0..10000.0}?:return null
        val limit=max(8.0,distance*.8+1.5)
        if(previousRaw?.let{abs(raw-it)>limit}==true){
            if(unconfirmedHeight?.let{abs(raw-it)<=limit}!=true){
                unconfirmedHeight=raw
                return null
            }
            resetHeight()
        }
        unconfirmedHeight=null
        val a=priorHeight
        val b=previousRaw
        val earlierStep=previousStepM
        previousStepM=distance
        priorHeight=b
        previousRaw=raw
        heightTime=f.monoMs
        val ref=altPivot
        if(ref==null || b==null){
            altPivot=raw
            lastAlt=raw
            pivotAt=total
            return raw
        }
        hasElevation=true
        // Smoothing confirms a climb or reversal. Crediting only the
        // smoothed signal would cut metres from the end of every segment.
        val filtered=lastAlt!!*.65+raw*.35
        lastAlt=filtered
        if(a==null)return raw
        // Compare slopes, not absolute changes. If one sample spans a
        // longer distance, a steady grade can legitimately gain more.
        val maxChange=abs(b-a)*if(earlierStep>0.0)max(1.0,distance/earlierStep) else 1.0
        val endpoint=if((b-a)*(raw-b)>0)
            b+(raw-b).coerceIn(-maxChange,maxChange)
        else b.coerceIn(min(a,raw),max(a,raw))
        // The residual at the middle fix cancels a constant grade, even
        // with irregular spacing. Use a bounded 60th percentile so
        // a single crest or one GPS spike cannot raise the threshold for long.
        if(earlierStep>0.0 && distance>0.0){
            val prediction=a+(raw-a)*earlierStep/(earlierStep+distance)
            elevationNoise.addLast(abs(b-prediction))
            if(elevationNoise.size>15)elevationNoise.removeFirst()
        }
        val scatter=if(elevationNoise.size<3)0.0 else elevationNoise.sorted()[elevationNoise.size*3/5]
        val threshold=max(3.0,scatter*3.5)
        val stable=if(scatter>.6)filtered else endpoint
        val direction=stable.compareTo(ref)
        if(direction==0 || direction*(endpoint-ref)<=0)return raw
        if(direction!=heightDirection && (direction*(filtered-ref)<threshold ||
            direction*(endpoint-ref)<threshold))return raw
        val delta=min(abs(stable-ref),(total-pivotAt)*.65)
        if(delta>0.0){
            if(direction<0)descent+=delta else climb+=delta
            heightDirection=direction
            altPivot=stable
            pivotAt=total
        }
        return raw
    }
    fun snapshot(now:Long):Ride {
        val m=duration(now)
        val elapsed=max(m,initial.elapsedMs+((if(isPaused)pausedAt else now)-created).coerceAtLeast(0L))
        if(initial.isDemo) {
            val p=simulatedPoint(m,initial.trail)
            peak=max(peak,speedKph(now))
            return initial.copy(durationMs=m,distance=p.meters,ascent=initial.ascent+
                (simulatedClimb(p.meters)-simulatedClimb(initial.distance)).coerceAtLeast(0.0),topKph=peak,
                descent=p.down,movingMs=m,elapsedMs=elapsed,photo=photo)
        }
        // Until a second window is available the overall moving average is a
        // lower bound, not a peak sample to feed back into future intervals.
        val movingTime=min(moving,m)
        val average=if(movingTime>initial.movingMs && (initial.distance==0.0 || initial.movingMs>0L))
            total*3600/movingTime else 0.0
        return initial.copy(durationMs=m,distance=total,ascent=climb,topKph=max(peak,average),fixes=count,photo=photo,
            movingMs=movingTime,descent=descent,elapsedMs=elapsed,
            hasElevation=hasElevation,hasDistance=hasDistance)
    }
}

fun writeGpx(out:Writer, fixes:List<Fix>) {
    require(fixes.isNotEmpty())
    out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    out.write("<gpx version=\"1.1\" creator=\"RIDGE\" xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><name>RIDGE MTB</name>")
    fixes.forEachIndexed { i,f ->
        if(i==0 || f.startSegment) {
            if(i>0)out.write("</trkseg>")
            out.write("<trkseg>\n")
        }
        out.write(String.format(Locale.US,"<trkpt lat=\"%.7f\" lon=\"%.7f\">",f.lat,f.lon))
        f.altitude?.takeIf{it.isFinite()}?.let{out.write(String.format(Locale.US,"<ele>%.2f</ele>",it))}
        out.write("<time>${Instant.ofEpochMilli(f.whenMs)}</time></trkpt>\n")
    }
    out.write("</trkseg></trk></gpx>\n")
}
