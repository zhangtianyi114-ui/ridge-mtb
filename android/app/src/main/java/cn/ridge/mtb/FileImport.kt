package cn.ridge.mtb

import com.garmin.fit.*
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.*

internal data class ImportedTrack(val points:List<Fix>,val ride:Ride?,val format:String,val meters:Double)

internal fun parseFile(input:InputStream):ImportedTrack {
    val raw=java.io.ByteArrayOutputStream()
    val buf=ByteArray(8192)
    while(true) {
        val n=input.read(buf)
        if(n<0)break
        require(n>0 && raw.size()+n<=8*1024*1024)
        raw.write(buf,0,n)
    }
    val bytes=raw.toByteArray()
    val fit=bytes.size>=14 && String(bytes,8,4,Charsets.US_ASCII)==".FIT"
    val points=if(fit)readFit(bytes) else readGpx(bytes.inputStream(),readActivity=true)
    return importTrack(points,if(fit)"fit" else "gpx")
}

private fun readFit(bytes:ByteArray):List<Fix>{
    require(Decode().checkFileIntegrity(bytes.inputStream()))
    val decoder=Decode()
    val bus=MesgBroadcaster(decoder)
    val result=ArrayList<Fix>()
    var split=true
    var course=false
    var otherSport=false
    bus.addListener(FileIdMesgListener{ course=it.type==com.garmin.fit.File.COURSE })
    bus.addListener(SessionMesgListener{
        val sport=it.sport
        if(sport!=null && sport!=Sport.CYCLING && sport!=Sport.E_BIKING && sport!=Sport.GENERIC)otherSport=true
    })
    bus.addListener(EventMesgListener{ if(it.event==Event.TIMER) split=true })
    bus.addListener(RecordMesgListener{ point ->
        val lat=point.positionLat
        val lon=point.positionLong
        if(lat==null || lon==null){split=true;return@RecordMesgListener}
        require(result.size<BACKUP_MAX_FIXES)
        val scale=180.0/2147483648.0
        result+=Fix(lat*scale,lon*scale,(point.enhancedAltitude?:point.altitude)?.toDouble(),
            0f,if(course)0 else point.timestamp?.date?.time?:0,0,startSegment=split)
        split=false
    })
    require(decoder.read(bytes.inputStream(),bus,bus))
    // A session is often encoded *after* all position records.
    return if(course || otherSport)result.map{it.copy(whenMs=0)} else result
}

// A route has no time axis. Do not invent dates, speed or elapsed time to turn it into an activity.
internal fun importTrack(points:List<Fix>,format:String):ImportedTrack {
    require(points.size in 2..BACKUP_MAX_FIXES)
    require(points.all{it.lat in -90.0..90.0 && it.lon in -180.0..180.0 &&
        (it.altitude==null || it.altitude in -12000.0..10000.0) && it.whenMs in 0 until 4102444800000L})
    val timed=points.all{it.whenMs>0}
    var meters=0.0;var up=0.0;var down=0.0;var top=0.0
    var active=0L;var moving=0L;var hasAlt=false
    val normalized=points.mapIndexed { i,p ->
        val split=i==0 || p.startSegment
        val prev=points[max(0,i-1)]
        val delta=p.whenMs-prev.whenMs
        if(timed && i>0)require(delta>=0)
        val distance=if(split)0.0 else geoDistance(prev,p)
        meters+=distance
        if(!split && p.altitude!=null && prev.altitude!=null){
            hasAlt=true
            val d=p.altitude-prev.altitude
            up+=max(0.0,d);down+=max(0.0,-d)
        }
        val speed=if(timed && !split && delta>0)distance*1000/delta else null
        if(speed!=null) {
            top=max(top,speed*3.6)
            active+=delta
            if(speed>=0.8)moving+=delta
        }
        p.copy(whenMs=if(timed)p.whenMs else 0,monoMs=active,activeMs=if(timed)active else null,
            deviceMps=speed,startSegment=split,downM=if(timed)down else null)
    }
    require(meters in 0.01..10000000.0)
    val ride=if(!timed)null else {
        val elapsed=points.last().whenMs-points.first().whenMs
        require(elapsed in 1..31536000000L && active>0 && top<=1000)
        Ride(points.first().whenMs,durationMs=active,distance=meters,ascent=up,descent=down,
            topKph=top,fixes=points.size,elapsedMs=elapsed,movingMs=moving,hasElevation=hasAlt)
    }
    return ImportedTrack(normalized,ride,format,meters)
}

// Only route geometry is retained. Neither FIT device details nor timestamps are stored here.
internal fun routeBytes(points:List<Fix>):ByteArray {
    require(points.size in 2..BACKUP_MAX_FIXES)
    val b=ByteBuffer.allocate(13*points.size)
    points.forEachIndexed { index,p ->
        b.putInt((p.lat*1e7).roundToInt()).putInt((p.lon*1e7).roundToInt())
            .putInt(p.altitude?.let{(it*100).roundToInt()}?:Int.MIN_VALUE)
            .put(if(index==0 || p.startSegment)1 else 0)
    }
    return b.array()
}
internal fun routePoints(bytes:ByteArray):List<Fix> {
    require(bytes.size%13==0 && bytes.size/13 in 2..BACKUP_MAX_FIXES)
    val b=ByteBuffer.wrap(bytes)
    return List(bytes.size/13){
        Fix(b.int/1e7,b.int/1e7,b.int.takeUnless{it==Int.MIN_VALUE}?.div(100.0),0f,0,0,startSegment=b.get().toInt()==1)
    }
}
