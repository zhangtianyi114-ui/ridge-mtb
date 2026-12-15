package cn.ridge.mtb

import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.*

// Demo distances refer to the local illustration only. No device location is read.
internal data class Passage(val name:String,val km:Double,val minutes:Int,val site:Int)
internal data class AlongReading(
    val place:Passage,val km:Double,val arrival:LocalDateTime,val reading:HourlyWeather?
)

internal fun LocalDateTime.routeClock(start:LocalDateTime):String {
    val prefix=if(toLocalDate()==start.toLocalDate())"" else dayName(this,start)+" "
    return prefix+clockLabel(hour*60+minute)
}

internal fun nearestHour(arrival:LocalDateTime,hours:Map<LocalDateTime,HourlyWeather>):HourlyWeather? {
    val rounded=arrival.plusMinutes(30).truncatedTo(ChronoUnit.HOURS)
    return hours[rounded]?.takeIf{it.at==rounded}
}

internal fun routePassages(t:Trail):List<Passage>{
    val down=t.kind=="速降"
    val first=Passage("起点",0.0,0,if(down)2 else 0)
    val last=Passage("终点",t.km,t.minutes,0)
    // Calibrated to the illustrated arrival times in the Qinglan prototype.
    if(t.id==0)return listOf(first,Passage(t.hints[0],3.6,20,1),
        Passage(t.hints[1],8.1,45,2),Passage(t.section,12.4,65,1),
        Passage(t.hints[3],15.7,78,1),last)
    val landmarks=t.hints.dropLast(1).mapIndexed{i,label->
        val fraction=(i+1.0)/t.hints.size
        val ratio=t.profile[(fraction*t.profile.lastIndex).roundToInt()]
        Passage(label,(fraction*t.km*10).roundToInt()/10.0,(fraction*t.minutes).roundToInt(),
            (ratio/50.0).roundToInt().coerceIn(0,2))
    }
    return listOf(first)+landmarks+last
}

internal class AlongForecast(val initial:Forecast){
    val t=initial.trail
    val stops=routePassages(t)
    private val models=List(3){if(it==initial.location)initial else SampleWeather.create(t,initial.start,it)}
    private val hours=models.map{f->f.days.flatMap{it.hours}.associateBy{it.at}}
    fun elevation(site:Int)=models[site].elevation
    fun at(km:Double,departure:LocalDateTime):AlongReading {
        val d=km.coerceIn(0.0,t.km)
        val i=stops.indexOfFirst{it.km>=d}.coerceAtLeast(1)
        val a=stops[i-1]
        val b=stops[i]
        val portion=(d-a.km)/(b.km-a.km)
        val place=if(portion<.5)a else b
        val elapsed=a.minutes+((b.minutes-a.minutes)*portion).roundToInt()
        val arrival=departure.plusMinutes(elapsed.toLong())
        return AlongReading(place,d,arrival,nearestHour(arrival,hours[place.site]))
    }
}

internal fun nearbyConditions(reports:List<Report>,km:Double,trailKm:Double)=
    reports.filter{r->r.marker?.let{abs(it*trailKm-km)<=.500001}==true}
