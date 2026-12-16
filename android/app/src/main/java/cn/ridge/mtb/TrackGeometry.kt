package cn.ridge.mtb

import kotlin.math.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

// A GPX preview never creates a Ride. Only read track / route geometry,
// discard metadata, preserve all segment breaks and reject partial bad files.
internal fun readGpx(stream:InputStream,maxBytes:Int=8*1024*1024,maxPoints:Int=50000,readActivity:Boolean=false):List<Fix> {
    val bytes=ByteArrayOutputStream()
    val buf=ByteArray(8192)
    while(true) {
        val count=stream.read(buf)
        if(count<0)break
        require(count>0 && count<=maxBytes-bytes.size()){"size"}
        bytes.write(buf,0,count)
    }
    val xml=bytes.toString("UTF-8").removePrefix("\uFEFF")
    require('\u0000' !in xml && !xml.contains("<!DOCTYPE",ignoreCase=true) &&
        !xml.contains("<!ENTITY",ignoreCase=true)){"document"}
    val points=ArrayList<Fix>()
    val names=ArrayList<String>()
    var move=true
    var pointDepth=-1
    val elevation=StringBuilder()
    val timestamp=StringBuilder()
    val handler=object:DefaultHandler(){
        override fun startElement(uri:String,local:String,qName:String,attributes:Attributes) {
            val name=local.ifEmpty{qName.substringAfter(':')}
            require(names.size<48 && (names.isNotEmpty() || name=="gpx")){"format"}
            val parent=names.lastOrNull()
            val segment=names.size==2 && name=="trkseg" && parent=="trk"
            val route=names.size==1 && name=="rte"
            if(segment || route)move=true
            if(name=="trkpt" && names.size==3 && parent=="trkseg" && names[1]=="trk" ||
                name=="rtept" && names.size==2 && parent=="rte"){
                require(points.size<maxPoints){"points"}
                val lat=requireNotNull(attributes.getValue("lat")?.toDoubleOrNull())
                val lon=requireNotNull(attributes.getValue("lon")?.toDoubleOrNull())
                require(lat in -90.0..90.0 && lon in -180.0..180.0){"coordinates"}
                points+=Fix(lat,lon,null,0f,0L,0L,startSegment=move)
                move=false
                pointDepth=names.size+1
            }
            if(name=="ele" && names.size==pointDepth)elevation.clear()
            if(name=="time" && names.size==pointDepth)timestamp.clear()
            names.add(name)
        }
        override fun characters(ch:CharArray,start:Int,length:Int) {
            if(readActivity && names.size==pointDepth+1 && names.lastOrNull()=="time" && timestamp.length<64)
                timestamp.append(ch,start,minOf(64-timestamp.length,length))
            if(names.size==pointDepth+1 && names.lastOrNull()=="ele" && elevation.length<64){
                elevation.append(ch,start,minOf(64-elevation.length,length))
            }
        }
        override fun endElement(uri:String,local:String,qName:String){
            if(names.size==pointDepth+1 && names.last()=="ele"){
                val height=elevation.toString().trim().toDoubleOrNull()
                // Ignore missing or corrupt optional elevation, keep a valid line.
                if(elevation.length<64 && height!=null && height in -12000.0..10000.0)
                    points[points.lastIndex]=points.last().copy(altitude=height)
            }
            if(readActivity && names.size==pointDepth+1 && names.last()=="time" && names[pointDepth-1]=="trkpt"){
                val ms=java.time.Instant.parse(timestamp.toString().trim()).toEpochMilli()
                require(ms in 1 until 4102444800000L && points.last().whenMs==0L)
                points[points.lastIndex]=points.last().copy(whenMs=ms)
            }
            if(names.size==pointDepth)pointDepth=-1
            names.removeAt(names.lastIndex)
        }
        override fun resolveEntity(publicId:String?,systemId:String?)=InputSource(StringReader(""))
    }
    val sax=SAXParserFactory.newInstance().apply{isNamespaceAware=true}.newSAXParser()
    sax.parse(InputSource(StringReader(xml)),handler)
    require(points.indices.any{it>0 && !points[it].startSegment && geoDistance(points[it-1],points[it])>.01}){"empty"}
    return points
}

// Only a contiguous segment has a length or a line to frame. A stale isolated
// fix must not send an otherwise local track halfway around the world. Retain
// every raw sample in the journal and GPX. Live follow can still show the latest.
private inline fun <T> displaySamples(input:List<T>,starts:(T)->Boolean,gps:(T)->Fix?):List<T> {
    if(input.size<=1)return input
    var filtered:ArrayList<T>?=null
    var first=0
    for(end in 1..input.size){
        if(end<input.size && !starts(input[end]))continue
        // A receiver can report the same position many times while stopped.
        // Only drop a whole stationary segment, leaving timed samples on a
        // moving segment untouched, including out-and-back tracks.
        val origin=gps(input[first])
        val stationary=(first+1 until end).none {
            val p=gps(input[it])
            origin==null || p==null || geoDistance(origin,p)>1e-7
        }
        if(stationary){
            if(filtered==null)filtered=ArrayList(input.subList(0,first))
        }else if(filtered!=null){
            filtered.addAll(input.subList(first,end))
        }
        first=end
    }
    return filtered?.ifEmpty{listOf(input.last())}?:input
}

private fun List<Fix>.withLatest(latest:Fix?):List<Fix> {
    if(latest==null || lastOrNull()===latest)return this
    // The final duplicate may follow a discarded segment boundary. Keep that
    // boundary on the display copy so follow never draws a line across a pause.
    return this + if(latest.startSegment)latest else latest.copy(startSegment=true)
}

internal fun displayFixes(input:List<Fix>,includeLatest:Boolean=false):List<Fix> {
    val fixes=displaySamples(input,{it.startSegment}){it}
    return if(includeLatest)fixes.withLatest(input.lastOrNull()) else fixes
}

internal fun displayAnalysis(input:List<RidePoint>)=
    displaySamples(input,{it.split || it.gps?.startSegment==true}){it.gps}

// Distances are physical distances within segments. Neither the preview slider
// nor the line geometry connects samples taken before and after a pause.
internal class TrackGeometry(input:List<Fix>){
    val rawCount=input.size
    val latest=input.lastOrNull()
    val fixes=displayFixes(input)
    // A rider resuming after a pause needs the new point immediately,
    // even though an isolated sample must not determine the overview bounds.
    val following=fixes.withLatest(latest)
    val distances=DoubleArray(fixes.size)
    val lines:List<IntRange>
    val meters get()=distances.lastOrNull()?:0.0
    init {
        var start=0
        lines=buildList {
            for(i in 1 until fixes.size){
                val p=fixes[i]
                distances[i]=distances[i-1]
                if(p.startSegment){
                    if(i-start>=2)add(start until i)
                    start=i
                }else distances[i]+=geoDistance(fixes[i-1],p)
            }
            if(fixes.size-start>=2)add(start until fixes.size)
        }
    }

    fun indexAt(progress:Float)=distances.indexAt(progress)
    fun fractionAt(i:Int,progress:Float)=distances.fractionAt(i,progress)

    fun cursor(progress:Float):Fix? {
        val i=indexAt(progress)
        val start=fixes.getOrNull(i)?:return null
        val part=fractionAt(i,progress)
        if(part==0.0)return start
        return start.interpolateArc(fixes[i+1],part)
    }
}

// The online marker, offline trace and elevation chart must all choose
// the same leg at a pause, including when the slider rounded its progress.
internal fun DoubleArray.indexAt(progress:Float):Int {
    if(isEmpty())return -1
    if(progress.isNaN() || progress<=0f)return 0
    val meters=last()
    if(progress>=1f || meters<=0.0)return lastIndex
    var lo=0
    var hi=lastIndex
    while(lo<hi){
        val mid=(lo+hi+1) ushr 1
        if((this[mid]/meters).toFloat()<=progress)lo=mid else hi=mid-1
    }
    return lo
}

internal fun DoubleArray.fractionAt(i:Int,progress:Float):Double {
    if(i<0 || i>=lastIndex || progress.isNaN() || progress<=0f)return 0.0
    val span=this[i+1]-this[i]
    val meters=last()
    if(span<=0.0 || progress==(this[i]/meters).toFloat())return 0.0
    return ((meters*progress-this[i])/span).coerceIn(0.0,1.0)
}

// Work in axes local to the first point. The tangent direction stays precise
// for short GPS steps, near the poles and across the 180° meridian.
internal fun Fix.interpolateArc(end:Fix,part:Double):Fix {
    if(part<=0.0)return this
    if(part>=1.0)return end
    val a=Math.toRadians(lat)
    val b=Math.toRadians(end.lat)
    val delta=Math.toRadians(end.lon-lon)
    val forward=cos(b)*cos(delta)
    val east=cos(b)*sin(delta)
    val north=cos(a)*sin(b)-sin(a)*forward
    val radial=sin(a)*sin(b)+cos(a)*forward
    val norm=hypot(north,east)
    val arc=atan2(norm,radial)*part
    // Exactly antipodal points admit many arcs. Choose due east consistently.
    val e=if(norm<1e-14)sin(arc) else east/norm*sin(arc)
    val n=if(norm<1e-14)0.0 else north/norm*sin(arc)
    val x=cos(a)*cos(arc)-sin(a)*n
    val z=sin(a)*cos(arc)+cos(a)*n
    val height=if(altitude!=null && end.altitude!=null)
        altitude+(end.altitude-altitude)*part else null
    return copy(lat=Math.toDegrees(atan2(z,hypot(x,e))),
        lon=(lon+Math.toDegrees(atan2(e,x))+540.0)%360.0-180.0,altitude=height,startSegment=false)
}

// Disconnected profile spans mirror missing elevations and paused segments.
// Build them once off the UI thread even for 50,000-point imports.
internal class ElevationProfile private constructor(
    val min:Double,
    val max:Double,
    val spans:List<IntRange>
) {
    fun altitudeAt(data:TrackGeometry,progress:Float):Double? {
        val index=data.indexAt(progress)
        val at=spans.binarySearch { range ->
            when {
                index<range.first -> 1
                index>range.last -> -1
                else -> 0
            }
        }
        if(at<0)return null
        val start=data.fixes[index].altitude?:return null
        val fraction=data.fractionAt(index,progress)
        if(fraction==0.0)return start
        if(index==spans[at].last)return null
        val end=data.fixes[index+1].altitude?:return null
        return start+(end-start)*fraction
    }

    companion object {
        fun from(data:TrackGeometry):ElevationProfile? {
            var low=Double.POSITIVE_INFINITY
            var high=Double.NEGATIVE_INFINITY
            var first=-1
            val ranges=ArrayList<IntRange>()
            fun close(end:Int) {
                if(first>=0 && end>first && data.distances[end]>data.distances[first]){
                    ranges.add(first..end)
                    for(i in first..end){
                        val h=data.fixes[i].altitude?:continue
                        low=minOf(low,h)
                        high=maxOf(high,h)
                    }
                }
                first=-1
            }
            data.fixes.forEachIndexed { i,p ->
                val valid=p.altitude?.isFinite()==true
                if(p.startSegment || !valid)close(i-1)
                if(valid && first<0)first=i
            }
            close(data.fixes.lastIndex)
            if(ranges.isEmpty())return null
            return ElevationProfile(low,high,ranges)
        }
    }
}
