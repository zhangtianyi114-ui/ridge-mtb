package cn.ridge.mtb

import com.google.gson.JsonParser
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

// Nothing else about a ride may be carried to the forecast service.
internal data class ForecastCell(val latE2:Int,val lonE2:Int) {
    init {require(latE2 in -9000..9000 && lonE2 in -18000..18000)}
    fun payload()="""{"latE2":$latE2,"lonE2":$lonE2}"""
}
internal fun Fix.forecastCell():ForecastCell {
    require(lat in -90.0..90.0 && lon in -180.0..180.0)
    return ForecastCell((lat*100).roundToInt(),(lon*100).roundToInt())
}
private val hourFormat=DateTimeFormatter.ofPattern("HH:mm")
internal data class RouteHour(
    val at:ZonedDateTime, val temperature:Double?,val code:Int?,val night:Boolean?,
    val rain:Double?,val chance:Int?,val wind:Double?,val gust:Double?, val from:Int?
) {
    val label get()=at.format(hourFormat)
    val interval get()=label+"–"+at.plusHours(1).format(hourFormat)
    val direction get()=when{
        wind==0.0->"静风"
        wind!=null && from!=null->windName(from)
        else->"—"
    }
    val downwindDegrees get()=if(wind!=null && wind>0 && from!=null)(from+180).mod(360) else null
    val sky get()=when(code){
        0->Sky.Clear
        1->Sky.Fair
        2->Sky.Cloud
        3->Sky.Overcast
        51,53,55,56,57,61->Sky.Drizzle
        63,65,66,67->Sky.Rain
        80,81,82->Sky.Showers
        else->null
    }
    val condition get()=when(code){
        0->"晴"
        1->"少云"
        2->"多云"
        3->"阴"
        45,48->"雾"
        51,53,55->"毛毛雨"
        56,57,66,67->"冻雨"
        61->"小雨"
        63->"中雨"
        65->"大雨"
        71->"小雪"
        73->"中雪"
        75->"大雪"
        77->"雪粒"
        80,81,82->"阵雨"
        85,86->"阵雪"
        95->"雷暴"
        96,99->"雷暴伴冰雹"
        else->"暂无天气描述"
    }
}
internal data class RouteForecast(val retrieved:ZonedDateTime,val hours:List<RouteHour>)
internal fun RouteForecast.covers(now:Instant):Boolean {
    val start=hours.firstOrNull()?.at?.toInstant()?:return false
    return now>=start && now<start.plusSeconds(3600) && now.epochSecond-retrieved.toEpochSecond() in -300..1800
}
internal class TooManyForecasts:IOException()
// Keep at most an hour of history for an explicit, time-stamped fallback.
// Never present a past time slot as the current one when the hour rolls over.
internal fun RouteForecast.remaining(now:Instant):RouteForecast? {
    if(now.epochSecond-retrieved.toEpochSecond() !in -300..3600)return null
    val current=hours.indexOfLast{it.at.toInstant()<=now}
    if(current<0 || now>=hours[current].at.toInstant().plusSeconds(3600))return null
    return if(current==0)this else copy(hours=hours.drop(current))
}

// A public route card and its sheet can request the same grid during navigation.
// A cancelled card must not hold up the sheet or block an unrelated grid.
internal class PublicForecastCache(
    private val now:()->Instant=Instant::now,
    private val scope:CoroutineScope=CoroutineScope(SupervisorJob()+Dispatchers.IO),
    private val fetch:suspend (ForecastCell)->RouteForecast
) {
    private val recent=LinkedHashMap<ForecastCell,RouteForecast>(64,.75f,true)
    private val pending=mutableMapOf<ForecastCell,Deferred<RouteForecast>>()

    fun peek(cell:ForecastCell):RouteForecast? =
        synchronized(recent){recent[cell]}?.remaining(now())

    suspend fun load(cell:ForecastCell):RouteForecast {
        val task=synchronized(recent){
            recent[cell]?.takeIf{it.covers(now())}?.let{return it}
            pending.getOrPut(cell){
                scope.async(start=CoroutineStart.LAZY){
                    try{
                        val result=fetch(cell)
                        synchronized(recent){
                            recent[cell]=result
                            if(recent.size>64)recent.remove(recent.keys.first())
                        }
                        result
                    }finally{
                        synchronized(recent){pending.remove(cell)}
                    }
                }
            }
        }
        task.start()
        return task.await()
    }
}
internal const val weatherMaintenance="天气服务维护中，请稍后再试"
internal class ForecastPaused:IOException()

internal fun isForecastPaused(status:Int,body:String):Boolean {
    if(status!=503 || body.length>1024)return false
    return runCatching{
        val code=JsonParser.parseString(body).asJsonObject.get("error")
        code!=null && code.isJsonPrimitive && code.asJsonPrimitive.isString && code.asString=="feature_paused"
    }.getOrDefault(false)
}

internal object RouteWeatherApi {
    // A channel may be paused even if automatic update checks are off. A short
    // in-memory backoff also stops prefetching the rest of the public route.
    var retryAfter by mutableLongStateOf(0L)
        private set
    fun resumeAfter(until:Long){if(retryAfter==until)retryAfter=0L}
    private suspend fun checkAllowed(){
        currentCoroutineContext().ensureActive()
        if(!BuildConfig.PREVIEW_WEATHER || ReleaseState.current?.config?.features?.weather==false ||
            retryAfter>android.os.SystemClock.elapsedRealtime())throw ForecastPaused()
    }

    // Private GPX and device locations use query() only, after confirmation.
    private val publicCache=PublicForecastCache{query(it)}
    fun peek(cell:ForecastCell)=publicCache.peek(cell)
    suspend fun cached(cell:ForecastCell)=publicCache.load(cell)

    fun parse(body:String,now:Instant):RouteForecast {
        val data=JsonParser.parseString(body).asJsonObject
        val zone=ZoneId.of(data.get("timezone").asString)
        val fetched=data.get("retrieved").asLong
        require(now.epochSecond-fetched in -300..3600)
        val units=data.getAsJsonObject("hourly_units")
        val rows=data.getAsJsonObject("hourly")
        val seconds=rows.getAsJsonArray("time").map{it.asLong}
        require(seconds.size in 25..28 && seconds.zipWithNext().all{(a,b)->b-a==3600L})
        val start=seconds.indexOfLast{it<=now.epochSecond}
        require(start>=0 && start+24<seconds.size)
        fun field(name:String,unit:String,i:Int,limits:ClosedFloatingPointRange<Double>):Double? {
            require(units.get(name).asString==unit)
            val series=rows.getAsJsonArray(name)
            require(series.size()==seconds.size)
            val v=series.get(i)
            if(v.isJsonNull || !v.isJsonPrimitive || !v.asJsonPrimitive.isNumber)return null
            return v.asDouble.takeIf{it.isFinite() && it in limits}
        }
        require(units.get("time").asString=="unixtime")
        val hours=List(24){n->
            val i=start+n
            // Accumulations, probabilities and gust maxima at i+1 cover
            // [i,i+1). Temperature and sustained wind are instantaneous at i.
            val code=field("weather_code","wmo code",i,0.0..99.0)?.roundToInt()
            RouteHour(Instant.ofEpochSecond(seconds[i]).atZone(zone),
                field("temperature_2m","°C",i,-110.0..65.0),
                code,
                field("is_day","",i,0.0..1.0)?.let{it==0.0},
                field("precipitation","mm",i+1,0.0..1000.0),
                field("precipitation_probability","%",i+1,0.0..100.0)?.roundToInt(),
                field("wind_speed_10m","km/h",i,0.0..600.0),
                field("wind_gusts_10m","km/h",i+1,0.0..600.0),
                field("wind_direction_10m","°",i,0.0..360.0)?.roundToInt()?.mod(360))
        }
        require(hours.any{it.temperature!=null || it.rain!=null || it.wind!=null})
        return RouteForecast(Instant.ofEpochSecond(fetched).atZone(zone),hours)
    }

    suspend fun query(cell:ForecastCell)=withContext(Dispatchers.IO) {
        checkAllowed()
        val http=URL("https://trails.maplezhang.top/v1/weather/hourly").openConnection() as HttpsURLConnection
        try {
            http.requestMethod="POST"
            http.useCaches=false
            http.instanceFollowRedirects=false
            http.connectTimeout=6000
            http.readTimeout=10500
            http.doOutput=true
            http.setRequestProperty("Content-Type","application/json")
            http.setRequestProperty("X-Ridge-Channel",BuildConfig.DISTRIBUTION)
            val bytes=cell.payload().toByteArray()
            http.setFixedLengthStreamingMode(bytes.size)
            checkAllowed()
            http.outputStream.use{checkAllowed();it.write(bytes)}
            val status=http.responseCode
            if(status==503){
                val body=http.errorStream?.bufferedReader()?.use{reader->
                    val text=CharArray(1025)
                    var length=0
                    while(length<text.size){
                        val n=reader.read(text,length,text.size-length)
                        if(n<=0)break
                        length+=n
                    }
                    String(text,0,length)
                }.orEmpty()
                if(isForecastPaused(status,body)){
                    withContext(Dispatchers.Main.immediate){
                        retryAfter=android.os.SystemClock.elapsedRealtime()+60_000L
                    }
                    throw ForecastPaused()
                }
            }
            if(status==429)throw TooManyForecasts()
            if(status!=200)throw IOException("forecast unavailable")
            val raw=StringBuilder()
            http.inputStream.bufferedReader().use{reader->
                val buf=CharArray(2048)
                while(true){
                    val n=reader.read(buf)
                    if(n<0)break
                    require(n>0 && raw.length+n<=32768)
                    raw.append(buf,0,n)
                }
            }
            parse(raw.toString(),Instant.now())
        }finally{http.disconnect()}
    }
}
