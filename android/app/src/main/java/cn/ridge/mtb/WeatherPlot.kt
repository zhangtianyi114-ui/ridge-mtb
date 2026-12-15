package cn.ridge.mtb

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

// The chart uses actual hour slots, even across a timezone or daylight-saving
// transition. Nulls remain gaps, never zero or an invented intermediate reading.
internal class WeatherPlot(val hours:List<RouteHour>,val mode:WeatherMode) {
    init { require(hours.isNotEmpty()) }

    val primary=hours.map{hour->
        when(mode){
            WeatherMode.Sky->hour.temperature
            WeatherMode.Rain->hour.rain
            WeatherMode.Wind->hour.wind
        }
    }
    val secondary=hours.map{hour->
        when(mode){
            WeatherMode.Sky->null
            WeatherMode.Rain->hour.chance?.toDouble()
            WeatherMode.Wind->hour.gust
        }
    }
    private val samples=if(mode==WeatherMode.Wind)(primary+secondary).filterNotNull() else primary.filterNotNull()
    val hasValues=samples.isNotEmpty() || secondary.any{it!=null}
    val low=if(mode==WeatherMode.Sky)floor(samples.minOrNull()?:0.0)-1.0 else 0.0
    val high=when(mode){
        WeatherMode.Sky->ceil(samples.maxOrNull()?:0.0)+1.0
        WeatherMode.Rain->ceil((samples.maxOrNull()?:0.0)*2).coerceAtLeast(1.0)/2
        WeatherMode.Wind->ceil((samples.maxOrNull()?:0.0)/5).coerceAtLeast(1.0)*5
    }
    private fun normalize(value:Double)=((value-low)/(high-low)).toFloat().coerceIn(0f,1f)
    val line=primary.map{it?.let(::normalize)}
    // Rain probability always uses its own 0–100% axis.
    val overlay=secondary.map{value->value?.let{if(mode==WeatherMode.Rain)it.toFloat()/100f else normalize(it)}}
    val ticks=(0..4).map{(it*hours.lastIndex/4f).roundToInt()}.distinct()

    fun indexAt(fraction:Float):Int =
        (fraction.coerceIn(0f,1f)*hours.lastIndex).roundToInt()
}
