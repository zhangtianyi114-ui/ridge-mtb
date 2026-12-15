package cn.ridge.mtb

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.*

enum class WeatherMode(val title:String,val detail:String) {
    Sky("天气","气温与天空状况"), Rain("降水","每小时降水量 · 概率"), Wind("风","风速与阵风 · km/h")
}

enum class Sky(val label:String) {
    Clear("晴"), Fair("晴间多云"), Cloud("多云"), Overcast("阴"), Drizzle("小雨"), Showers("阵雨"), Rain("中雨")
}

fun weatherClock():LocalDateTime=LocalDateTime.now(ZoneId.of("Asia/Shanghai")).truncatedTo(ChronoUnit.HOURS)
private val bearings=listOf("北","东北","东","东南","南","西南","西","西北")
internal fun bearingDelta(old:Float,new:Float)=(new-old+180f).mod(360f)-180f
fun windName(degrees:Int)=bearings[((degrees.mod(360)+22)/45)%8]+"风"
fun windLevel(kmh:Int)=listOf(1,6,12,20,29,39,50,62,75,89,103,118).count{kmh>=it}
fun dayName(date:LocalDateTime,today:LocalDateTime):String {
    val days=ChronoUnit.DAYS.between(today.toLocalDate(),date.toLocalDate())
    return when(days){
        0L->"今天"
        1L->"明天"
        else->"周"+"一二三四五六日"[date.dayOfWeek.value-1]
    }
}

data class HourlyWeather(
    val at:LocalDateTime, val temp:Int, val state:Sky, val probability:Int, val mm:Double,
    val speed:Int, val gust:Int, val from:Int, val visibility:Int,
    val sunrise:Int, val sunset:Int, val humidity:Int
) {
    val night get()=at.hour*60 !in sunrise until sunset
    val direction get()=windName(from)
    val hour get()=at.hour
    val hourText get()=hour.toString().padStart(2,'0')+":00"
    val windLevel get()=windLevel(speed)
    val condition get()=if(night && state==Sky.Fair)"少云" else state.label
    val apparent get()=temp-(speed/12.0).roundToInt()-(if(mm>.4)1 else 0)
}

data class DailyWeather(val hours:List<HourlyWeather>) {
    val date=hours.first().at
    val low=hours.minOf{it.temp}
    val high=hours.maxOf{it.temp}
    val amount=hours.sumOf{it.mm}
    val chance=hours.maxOf{it.probability}
    val minWind=hours.minOf{it.speed}
    val maxWind=hours.maxOf{it.speed}
    val gust=hours.maxOf{it.gust}
    val symbol=if(amount>.1)hours.maxBy{it.mm}.state else hours.minBy{abs(it.hour-13)}.state
}

data class Forecast(
    val trail:Trail, val start:LocalDateTime, val location:Int, val next:List<HourlyWeather>,
    val days:List<DailyWeather>, val recentRain:Double, val elevation:Int
) {
    val now get()=next.first()
    val today get()=days.first()
    val nextRain get()=next.indexOfFirst{it.mm>0}
    val low=days.minOf{it.low}
    val high=days.maxOf{it.high}
    val peakHour=next.maxBy{it.gust}
    val nextAmount=next.sumOf{it.mm}
}

fun clockLabel(min:Int)="${(min/60).toString().padStart(2,'0')}:${(min%60).toString().padStart(2,'0')}"
fun rainText(value:Double)=if(value<.05)"0" else decimal(value)

/**
 * Pure demo model. No permissions, weather service or geographic inference.
 * The route card, hourly charts, ten daily rows and map share the same samples.
 */
object SampleWeather {
    fun elevations(t:Trail)=listOf(t.low,(t.low+t.high)/2,t.high)
    fun locations(t:Trail)=listOf("山脚",t.hints[0],"山顶")

    fun create(t:Trail, start:LocalDateTime, location:Int=0):Forecast {
        require(location in 0..2)
        val now=start.truncatedTo(ChronoUnit.HOURS)
        val elevation=elevations(t)[location]
        val day0=now.toLocalDate().atStartOfDay()
        val prior=day0.minusDays(1)
        val hours=List(24*11) {ix->
            val at=prior.plusHours(ix.toLong())
            val day=ix/24-1
            val h=at.hour
            val region=t.id
            val seasonal=cos(2*PI*(at.dayOfYear-203)/365.25)
            val base=18+seasonal*8.5+1.7*sin(day*2.0+region)
            val cycle=cos((h-14)*PI/12)
            val gain=(elevation-t.low)/1000.0
            val temp=(base+cycle*3.8-gain*6.4-t.low*.001+region*.42).roundToInt()
            val rainScale=listOf(.82,1.0,.24,.66,.94,.04,.12,.58,.9,.30,.52,.2)[(day+1+region).mod(12)]
            val phase=(h-((now.hour+3+day*3+region*2).mod(24))+24)%24
            val distance=min(phase,24-phase).toDouble()
            val strength=(exp(-distance*distance/6.7)*.9+.13)*rainScale + .08*location
            val prob=(strength*95/5).roundToInt().times(5).coerceIn(0,95)
            val mm=if(prob<40)0.0 else ((strength-.35).coerceAtLeast(.02)*45).roundToInt()/10.0
            val cloud=sin((h+day+region)*.51)
            val state=when {
                mm>=2.2 ->Sky.Rain
                mm>=.9 ->Sky.Showers
                mm>0 ->Sky.Drizzle
                prob>=40 || cloud>.82 ->Sky.Overcast
                prob>=25 || cloud>.19 ->Sky.Cloud
                cloud>-.60 ->Sky.Fair
                else ->Sky.Clear
            }
            val wind=(9.0+region*1.6+gain*11+location*2.7+4*sin((h+day)*.45)+5*strength+2.5*cycle).roundToInt().coerceAtLeast(2)
            val gust=wind+(6+2*sin(h*.56)+3*strength+location*2.3).roundToInt()
            val from=(306+day*29+region*61+location*8+33*sin(h*.4)+9*cos(h*.75)).roundToInt().mod(360)
            val rise=(356-seasonal*49+region).roundToInt()
            val set=(1070+seasonal*48+region).roundToInt()
            HourlyWeather(at,temp,state,prob,mm,wind,gust,from,
                (23-14*strength-2*location).roundToInt().coerceIn(1,28),rise,set,
                (64+strength*30-9*cycle).roundToInt().coerceIn(32,99))
        }
        val nowIx=24+now.hour
        val next=hours.subList(nowIx,nowIx+24)
        val days=hours.drop(24).chunked(24).map(::DailyWeather)
        return Forecast(t,now,location,next,days,hours.subList(nowIx-24,nowIx).sumOf{it.mm},elevation)
    }
}
