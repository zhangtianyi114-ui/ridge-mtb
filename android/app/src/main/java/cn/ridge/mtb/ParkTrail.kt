package cn.ridge.mtb

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class ParkCondition(val title:String){
    OPEN("开放"), CLOSED("封闭"), UNKNOWN("待确认")
}

// A park route is a licensed, read-only preview, never a recorded ride or a
// bundled route. The list contains metadata only. Prepare geometry on the same
// worker as the detail parser to keep chart construction off the UI thread.
internal class ParkTrack(val path:TrackGeometry) {
    val elevation=ElevationProfile.from(path)
}

internal data class ParkTrail(
    val name:String,
    val condition:ParkCondition,
    val advisory:String,
    val checkedAt:Instant,
    val validUntil:Instant,
    val samples:Int,
    val track:ParkTrack?
) {
    val recheckAt:Instant=checkedAt.plusSeconds(7L*24*60*60)
    fun visible(now:Instant)=now<validUntil

    fun conditionAt(now:Instant,connected:Boolean)=when {
        !visible(now)->ParkCondition.UNKNOWN
        condition==ParkCondition.CLOSED->ParkCondition.CLOSED
        !connected || now<checkedAt || now>=recheckAt->ParkCondition.UNKNOWN
        else->condition
    }

    // A former "open" advisory can contradict the badge after a week or when
    // connectivity is lost. Keep closures visible even during an outage.
    fun notice(now:Instant,connected:Boolean):String {
        if(!visible(now))return ""
        return when(conditionAt(now,connected)){
            ParkCondition.CLOSED->advisory.ifBlank{"路线封闭，请勿进入。"}
            ParkCondition.OPEN->advisory
            ParkCondition.UNKNOWN->when {
                !connected->"暂时无法更新路况，出发前请向车场确认。"
                now<checkedAt || now>=recheckAt || advisory.isBlank()->"开放情况待确认，请以车场现场公告为准。"
                else->advisory
            }
        }
    }
}

internal val CatalogRow.parkInfo:ParkTrail? get()=(this as? CatalogRow.Trail)?.park

internal fun CatalogRow.visibleInCatalog(now:Instant,parksOnly:Boolean)=
    parkInfo?.visible(now)?:!parksOnly

private fun JsonElement.integer(range:IntRange):Int {
    require(isJsonPrimitive && asJsonPrimitive.isNumber)
    return asString.toInt().also{require(it in range)}
}

internal fun decodePark(obj:JsonObject,detail:Boolean,distanceM:Int):ParkTrail? {
    val park=obj["park"]?.takeUnless{it.isJsonNull}?.asString?.trim().orEmpty()
    if(park.isEmpty()){
        // Older routes carry no license. Do not fall back to the legacy
        // renderer for a partial licensed record with a missing park name.
        require(listOf("validUntil","points","samples").all{obj[it]?.isJsonNull!=false})
        return null
    }
    val samples=obj["samples"].integer(2..5000)
    val checked=Instant.parse(obj["checkedAt"].asString)
    val expires=Instant.parse(obj["validUntil"].asString)
    val status=when(obj["status"].asString){
        "closed"->ParkCondition.CLOSED
        "open"->ParkCondition.OPEN
        else->ParkCondition.UNKNOWN
    }
    val note=obj["advisory"]?.takeUnless{it.isJsonNull}?.asString?.trim().orEmpty()
    require(distanceM in 10..300000)
    val track=if(!detail)null else {
        val points=obj.getAsJsonArray("points")
        require(points.size()==samples)
        val fixes=ArrayList<Fix>(samples)
        for(p in points){
            val point=p.asJsonArray
            require(point.size()==3)
            val lat=point[0].integer(-85_051_128..85_051_128)/1e6
            val lon=point[1].integer(-180_000_000..180_000_000)/1e6
            val altitude=point[2].takeUnless{it.isJsonNull}?.integer(-5_000..90_000)?.div(10.0)
            val fix=Fix(lat,lon,altitude,0f,0L,0L,startSegment=fixes.isEmpty())
            // The publisher calculates distance from these same rounded E6
            // points, without unwrapping jumps across the date line.
            if(fixes.isNotEmpty()){
                val last=fixes.last()
                require(abs(last.lon-fix.lon)<=180.0 && geoDistance(last,fix)<=1000.0)
            }
            fixes+=fix
        }
        val path=TrackGeometry(fixes)
        require(path.lines.size==1 && path.meters in 10.0..300000.0 && path.meters.roundToInt()==distanceM)
        ParkTrack(path)
    }
    return ParkTrail(park,status,note,checked,expires,samples,track)
}


internal fun decodeSubmission(obj:JsonObject,detail:Boolean,distance:Int):List<Fix>{
    require(listOf("park","validUntil","samples","checkedAt","status","advisory").all{obj[it]?.isJsonNull!=false})
    require(distance in 10..300000)
    if(!detail){require(!obj.has("points"));return emptyList()}
    val points=obj.getAsJsonArray("points")
    require(points.size() in 2..5000)
    val result=points.mapIndexed{i,row->
        val pair=row.asJsonArray
        require(pair.size()==2)
        Fix(pair[0].integer(-85_051_128..85_051_128)/1e6,pair[1].integer(-180_000_000..180_000_000)/1e6,
            null,0f,0L,0L,startSegment=i==0)
    }
    require(result.zipWithNext().all{(a,b)->geoDistance(a,b)<=1000.0})
    require(abs(TrackGeometry(result).meters-distance)<=1.0)
    return result
}
