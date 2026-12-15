package cn.ridge.mtb

import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

// The packaged route contains an estimated total time, not a speed model.
internal data class WeatherPassage(val departure:ZonedDateTime,val minutes:Int) {
    fun arrival(position:Float):ZonedDateTime =
        departure.plusMinutes((minutes*position.coerceIn(0f,1f)).roundToInt().toLong())
    fun at(forecast:RouteForecast?,position:Float)=forecast?.hourAt(arrival(position).toInstant())
    val finish get()=arrival(1f)
}
internal fun departureSlots(hours:List<RouteHour>,now:Instant,minutes:Int):List<WeatherPassage>{
    val end=hours.lastOrNull()?.at?.plusHours(1)?:return emptyList()
    return hours.mapNotNull{h->
        val t=h.at
        val depart=if(now>t.toInstant())now.atZone(t.zone).withSecond(0).withNano(0) else t
        if(depart>=t.plusHours(1))null else WeatherPassage(depart,minutes).takeIf{it.finish<end}
    }
}
private val clockLabel=DateTimeFormatter.ofPattern("HH:mm")
internal fun ZonedDateTime.localLabel(start:ZonedDateTime):String =
    (if(toLocalDate().isAfter(start.toLocalDate()))"明天 " else "")+format(clockLabel)

internal fun RouteHour?.mapReading(mode:WeatherMode,along:Boolean):String {
    val h=this?:return "—"
    return when(mode){
        WeatherMode.Sky->h.temperature?.let{"${it.roundToInt()}°"}
        WeatherMode.Rain->h.chance?.let{"$it%"}
        WeatherMode.Wind->(if(along)h.gust else h.wind)?.let{decimal(it)+" km/h"}
    }?:"—"
}
