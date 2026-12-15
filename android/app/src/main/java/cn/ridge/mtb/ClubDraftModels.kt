package cn.ridge.mtb

import java.util.Locale
import java.util.UUID
import kotlin.math.abs

internal const val clubBodyLimit=2000
internal val clubTopics=listOf("求助","路况","约骑","装备","骑行","技巧","赛事","日常")
private val areaFormat=Regex("-?([0-8]?[0-9][.][0-9]|90[.]0),-?([0-9]?[0-9][.][0-9]|1[0-7][0-9][.][0-9]|180[.]0)")
private val imageName=Regex("(draft|post|ride)_[a-zA-Z0-9_-]{1,96}[.]jpg")
internal fun validClubFilename(name:String)=imageName.matches(name)
internal fun validClubArea(area:String)=areaFormat.matches(area)
// A post is a snapshot. A map can correct a provisional network fix afterwards,
// but placing a draft closes the request, so allow time for a fresh GPS sample.
internal fun postAreaFromFix(fix:Fix?,now:Long,waited:Long):String? {
    val recent=fix.freshMapFix(now)?:return null
    val age=now-recent.monoMs
    if(age>10000L)return null
    if(waited<2500L && (recent.accuracy>45f || age>2000L))return null
    return clubArea(recent.lat,recent.lon)
}

internal fun clubArea(lat:Double,lon:Double):String {
    require(lat in -90.0..90.0 && lon in -180.0..180.0)
    return String.format(Locale.US,"%.1f,%.1f",lat,lon).replace("-0.0,","0.0,").replace(",-0.0",",0.0")
}
internal fun clubAreaLabel(area:String):String {
    if(!validClubArea(area))return ""
    // These cells contain the bundled route-100..103 GPX files. Use only
    // their catalogue area names, never a network reverse-geocoder.
    when(area){
        "30.2,120.1"->return "杭州一带"
        "30.6,119.7"->return "安吉一带"
        "30.3,119.7"->return "临安一带"
    }
    val (lat,lon)=area.split(",").map{it.toDouble()}
    return "${abs(lat)}°${if(lat<0)"S" else "N"}  ${abs(lon)}°${if(lon<0)"W" else "E"} 附近"
}

internal data class ClubDraft(
    val id:String=UUID.randomUUID().toString(),
    val client:String=UUID.randomUUID().toString(),
    val text:String="",val topic:String="",val area:String="",
    val media:List<String> = emptyList(),val edited:Long=System.currentTimeMillis(),
    val legacy:Boolean=false
){
    init{
        require(id.isNotBlank() && (topic=="" || topic in clubTopics))
        require(area=="" || validClubArea(area))
        require(media.size<=MAX_PHOTOS && media.all(::validClubFilename))
    }
    val hasContent get()=text.isNotBlank() || media.isNotEmpty() || area!=""
    val ready get()=validClubText(text,clubBodyLimit)
    // Retry with the same key after a network interruption, even from the
    // draft box after app restart. Any changed attachment needs a fresh key.
    fun editedCopy(text:String,topic:String,area:String,media:List<String>):ClubDraft {
        if(text==this.text && media==this.media && area==this.area && topic==this.topic)return this
        return copy(client=UUID.randomUUID().toString(),text=text,topic=topic,area=area,media=media,
            edited=System.currentTimeMillis())
    }
}

internal fun Post.asDraft():ClubDraft{
    require(mine)
    val summary=buildList{
        if(simulated)add("模拟试骑")
        add(title)
        if(body.isNotBlank())add(body)
        trail?.let{trailById(it)}?.takeIf{it.mapped}?.let{add("${it.city} · ${it.name}")}
        addAll(details)
        if(condition.isNotBlank())add(condition)
        if(distance!=null){
            add("骑行 ${decimal(distance,2)} km · ${hms(duration)}"+
                if(downhill)descent?.let{" · 下降 $it m"}.orEmpty() else climb?.let{" · 爬升 $it m"}.orEmpty())
        }
    }
    val topic=when(category){
        Category.RIDE->"骑行"
        Category.CONDITION->"路况"
        Category.DAILY->"日常"
        Category.TIPS->"技巧"
        Category.GEAR->"装备"
        Category.EVENT->"赛事"
        Category.MEET->"约骑"
    }
    return ClubDraft(id=id,text=summary.joinToString("\n"),topic=topic,
        media=media.filter(::validClubFilename).take(MAX_PHOTOS),edited=created,legacy=true)
}

internal fun Ride.asDraft()=ClubDraft(text=buildString {
    if(isDemo)append("模拟试骑 · ")
    append(name())
    append("\n骑行时长 ${hms(seconds)}")
    if(hasDistance)append(" · $kmText km")
    if(hasElevation)append(" · $verticalName $verticalText m")
    if(laps.isNotEmpty())append(" · ${laps.size} 趟")
},topic="骑行")
