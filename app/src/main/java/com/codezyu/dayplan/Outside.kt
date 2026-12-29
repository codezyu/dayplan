package com.codezyu.dayplan

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

internal data class OutdoorAdvice(val label: String, val advice: String)

/** Hourly model values in SI units. Coordinates and the original HTTP response are never cached. */
internal data class Outside(
    val hour: Long,
    val temperature: Double?,
    val apparent: Double?,
    val humidity: Int?,
    val wind: Double?,
    val direction: Int?,
    val gust: Double?,
    val rain: Double?,
    val code: Int?,
    val aqi: Int?,
    val pm25: Double?,
    val pm10: Double?,
) {
    val hasWeather
        get() =
            temperature != null ||
                apparent != null ||
                humidity != null ||
                wind != null ||
                rain != null ||
                code != null

    val hasAir
        get() = aqi != null || pm25 != null || pm10 != null

    fun json() =
        JSONObject().apply {
            put("hour", hour)
            put("temperature", temperature)
            put("apparent", apparent)
            put("humidity", humidity)
            put("wind", wind)
            put("direction", direction)
            put("gust", gust)
            put("rain", rain)
            put("code", code)
            put("aqi", aqi)
            put("pm25", pm25)
            put("pm10", pm10)
        }

    val windFrom
        get() =
            direction?.let {
                listOf("北", "东北", "东", "东南", "南", "西南", "西", "西北")[((it + 22.5) / 45).toInt() % 8] +
                    "风"
            }

    val airLabel
        get() =
            when (aqi) {
                null -> "暂无指数"
                in 0..50 -> "优"
                in 51..100 -> "中等"
                in 101..150 -> "敏感人群需留意"
                in 151..200 -> "不健康"
                in 201..300 -> "很不健康"
                else -> "危险"
            }

    companion object {
        fun decode(o: JSONObject) =
            Outside(
                o.getLong("hour"),
                o.numeric("temperature"),
                o.numeric("apparent"),
                o.whole("humidity"),
                o.numeric("wind"),
                o.whole("direction"),
                o.numeric("gust"),
                o.numeric("rain"),
                o.whole("code"),
                o.whole("aqi"),
                o.numeric("pm25"),
                o.numeric("pm10"),
            )
    }
}

private fun JSONObject.numeric(name: String) =
    (opt(name) as? Number)?.toDouble()?.takeIf { it.isFinite() }

internal data class Forecast(
    val checked: Long,
    val slots: List<Outside>,
    val days: List<OutdoorDay> = emptyList(),
) {
    fun at(now: Instant): Outside? {
        val time = now.epochSecond
        if (time - checked !in 0 until 24 * 3600L) return null
        return slots.firstOrNull { time - it.hour in 0 until 3600L }
    }

    val fetchedTime: String
        get() =
            Instant.ofEpochSecond(checked)
                .atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("MM/dd HH:mm"))

    fun encode() =
        JSONObject()
            .put("checked", checked)
            .put("hours", JSONArray(slots.map { it.json() }))
            .put("days", JSONArray(days.map { it.json() }))
            .toString()

    companion object {
        fun decode(text: String): Forecast? =
            if (text.isEmpty()) null
            else
                runCatching {
                        val o = JSONObject(text)
                        Forecast(
                            o.getLong("checked"),
                            o.getJSONArray("hours").objects().map(Outside::decode),
                            o.optJSONArray("days").objects().map {
                                OutdoorDay(
                                    it.getLong("t"),
                                    it.getDouble("min"),
                                    it.getDouble("max"),
                                    it.getInt("code"),
                                )
                            },
                        )
                    }
                    .getOrNull()

        private fun index(response: JSONObject?): Map<Long, JSONObject> {
            val h = response?.optJSONObject("hourly") ?: return emptyMap()
            val times = h.optJSONArray("time") ?: return emptyMap()
            val result = linkedMapOf<Long, JSONObject>()
            val keys = h.keys().asSequence().toList()
            for (i in 0 until times.length()) {
                val hour = (times.opt(i) as? Number)?.toLong() ?: continue
                val row = JSONObject()
                for (k in keys) {
                    val value = h.optJSONArray(k)?.opt(i) as? Number ?: continue
                    row.put(k, value)
                }
                result[hour] = row
            }
            return result
        }

        fun parse(now: Instant, weather: JSONObject?, air: JSONObject?): Forecast? {
            val w = index(weather)
            val a = index(air)
            val hours =
                (w.keys + a.keys).sorted().mapNotNull { time ->
                    val x = w[time] ?: JSONObject()
                    val y = a[time] ?: JSONObject()
                    Outside(
                            time,
                            x.numeric("temperature_2m"),
                            x.numeric("apparent_temperature"),
                            x.numeric("relative_humidity_2m")?.roundToInt()?.takeIf {
                                it in 0..100
                            },
                            x.numeric("wind_speed_10m"),
                            x.numeric("wind_direction_10m")?.roundToInt()?.takeIf { it in 0..360 },
                            x.numeric("wind_gusts_10m"),
                            x.numeric("precipitation"),
                            x.whole("weather_code"),
                            y.numeric("us_aqi")?.roundToInt()?.takeIf { it >= 0 },
                            y.numeric("pm2_5"),
                            y.numeric("pm10"),
                        )
                        .takeIf { it.hasWeather || it.hasAir }
                }
            val daily = weather?.optJSONObject("daily")
            val days =
                if (daily == null) emptyList()
                else {
                    (0 until (daily.optJSONArray("time")?.length() ?: 0)).mapNotNull { index ->
                        fun value(name: String) = daily.optJSONArray(name)?.opt(index) as? Number
                        OutdoorDay(
                            value("time")?.toLong() ?: return@mapNotNull null,
                            value("temperature_2m_min")?.toDouble() ?: return@mapNotNull null,
                            value("temperature_2m_max")?.toDouble() ?: return@mapNotNull null,
                            value("weather_code")?.toInt() ?: return@mapNotNull null,
                        )
                    }
                }
            return Forecast(now.epochSecond, hours, days).takeIf { it.at(now) != null }
        }

        fun url(air: Boolean, lat: Double, lon: Double): String {
            val endpoint =
                if (air) "air-quality-api.open-meteo.com/v1/air-quality"
                else "api.open-meteo.com/v1/forecast"
            val fields =
                if (air) "us_aqi,pm2_5,pm10"
                else
                    "temperature_2m,apparent_temperature,relative_humidity_2m,wind_speed_10m,wind_direction_10m,wind_gusts_10m,precipitation,weather_code&wind_speed_unit=ms"
            val grid = String.format(Locale.ROOT, "latitude=%.1f&longitude=%.1f", lat, lon)
            val daily =
                if (air) ""
                else "&daily=weather_code,temperature_2m_max,temperature_2m_min&forecast_days=7"
            return "https://$endpoint?$grid&hourly=$fields&forecast_hours=24&timeformat=unixtime&timezone=auto$daily"
        }
    }
}

internal data class OutdoorDay(val start: Long, val low: Double, val high: Double, val code: Int) {
    fun json() = JSONObject().put("t", start).put("min", low).put("max", high).put("code", code)
}

/** Reuse only weather values from the local forecast. The watch expects wind in km/h. */
internal fun Forecast.forBand(now: Instant): String? {
    val current = at(now) ?: return null
    val index = days.indexOfLast { it.start <= now.epochSecond }
    if (index < 0 || now.epochSecond - days[index].start >= 25 * 3600L) return null
    val daily = days.drop(index)
    val hours =
        slots.filter { it.hour >= current.hour && it.temperature != null && it.code != null }
    val weather =
        JSONObject()
            .put("time", current.hour)
            .put("temperature_2m", current.temperature ?: return null)
            .put("weather_code", current.code ?: return null)
            .put("wind_speed_10m", (current.wind ?: return null) * 3.6)
            .put("wind_direction_10m", current.direction ?: return null)
            .put("relative_humidity_2m", current.humidity ?: return null)
            .put("apparent_temperature", current.apparent ?: return null)
    return JSONObject()
        .put("current", weather)
        .put(
            "daily",
            JSONObject()
                .put("time", JSONArray(daily.map { it.start }))
                .put("temperature_2m_min", JSONArray(daily.map { it.low }))
                .put("temperature_2m_max", JSONArray(daily.map { it.high }))
                .put("weather_code", JSONArray(daily.map { it.code })),
        )
        .put(
            "hourly",
            JSONObject()
                .put("time", JSONArray(hours.map { it.hour }))
                .put("temperature_2m", JSONArray(hours.map { it.temperature }))
                .put("weather_code", JSONArray(hours.map { it.code })),
        )
        .toString()
}
