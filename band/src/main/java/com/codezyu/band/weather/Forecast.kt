package com.codezyu.band.weather

import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

internal data class Sky(val icon:Int,val label:String)

// Open-Meteo WMO codes to the band's numeric conditions.
internal fun sky(code:Int):Sky=when(code){
    0 -> Sky(0,"晴")
    1,2 -> Sky(1,"多云")
    3 -> Sky(2,"阴")
    45,48 -> Sky(0x12,"雾")
    51,53,55,61 -> Sky(7,"小雨")
    56,57,66,67 -> Sky(0x13,"冻雨")
    63 -> Sky(8,"中雨")
    65 -> Sky(9,"大雨")
    71,77 -> Sky(0x0e,"小雪")
    73 -> Sky(0x0f,"中雪")
    75 -> Sky(0x10,"大雪")
    80,81,82 -> Sky(3,"阵雨")
    85,86 -> Sky(0x0d,"阵雪")
    95 -> Sky(4,"雷雨")
    96,99 -> Sky(5,"雷雨伴冰雹")
    else -> Sky(0x63,"天气未知")
}

internal data class DayForecast(val low:Int,val high:Int,val sky:Sky)
internal data class HourForecast(val time:Int,val temperature:Int,val sky:Sky)
internal data class Forecast(
    val now:HourForecast,val days:List<DayForecast>,val hours:List<HourForecast>,
    val windSpeed:Double,val windDirection:Int,val humidity:Int,val feelsLike:Int
){
    val today get()=days.first()
    val summary get()="${now.temperature}°C · ${now.sky.label}"
}

internal fun weatherUrl(latitude:Double,longitude:Double):String =
    "https://api.open-meteo.com/v1/forecast?"+String.format(Locale.ROOT,"latitude=%.1f&longitude=%.1f",latitude,longitude)+
    "&current=temperature_2m,weather_code,wind_speed_10m,wind_direction_10m,relative_humidity_2m,apparent_temperature"+
    "&daily=weather_code,temperature_2m_max,temperature_2m_min"+
    "&hourly=temperature_2m,weather_code&forecast_hours=24&forecast_days=7&timezone=auto&timeformat=unixtime"

internal fun parseForecast(json:String):Forecast {
    val root=JSONObject(json)
    val now=root.getJSONObject("current")
    val daily=root.getJSONObject("daily")
    val days=List(daily.getJSONArray("time").length().coerceAtMost(7)) { i->
        DayForecast(daily.getJSONArray("temperature_2m_min").getDouble(i).roundToInt(),
            daily.getJSONArray("temperature_2m_max").getDouble(i).roundToInt(),
            sky(daily.getJSONArray("weather_code").getInt(i)))
    }
    require(days.isNotEmpty())
    val hours=root.optJSONObject("hourly")?.let { block->
        List(block.getJSONArray("time").length().coerceAtMost(24)) { i->
            HourForecast(block.getJSONArray("time").getInt(i),
                block.getJSONArray("temperature_2m").getDouble(i).roundToInt(),sky(block.getJSONArray("weather_code").getInt(i)))
        }
    }.orEmpty()
    return Forecast(HourForecast(now.getInt("time"),now.getDouble("temperature_2m").roundToInt(),sky(now.getInt("weather_code"))),
        days,hours,now.getDouble("wind_speed_10m"),now.getInt("wind_direction_10m"),
        now.getInt("relative_humidity_2m"),now.getDouble("apparent_temperature").roundToInt())
}
