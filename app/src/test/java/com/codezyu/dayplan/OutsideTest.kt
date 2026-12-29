package com.codezyu.dayplan

import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OutsideTest {
    private val now = Instant.ofEpochSecond(3605)

    @Test
    fun alignPartialSeriesAndKeepNoPosition() {
        val wx =
            JSONObject(
                """{"latitude":32.55,"longitude":107.9734,"hourly":{"time":[3600,7200],"temperature_2m":[23.5,24.5],"apparent_temperature":[null,25.2],"relative_humidity_2m":[51,null],"wind_direction_10m":[90,360],"wind_speed_10m":[0,4.9],"wind_gusts_10m":[5.2,15.2],"weather_code":[0,63]}}"""
            )
        val air =
            JSONObject(
                """{"hourly":{"time":[0,3600,7200],"us_aqi":[25,88,173],"pm2_5":[32.3,0,null]}}"""
            )
        val report = Forecast.parse(now, wx, air)!!
        val first = report.at(now)!!
        assertEquals(88, first.aqi)
        assertNull(first.apparent)
        assertEquals(51, first.humidity)
        assertEquals("东风", first.windFrom)
        assertEquals(0.0, first.pm25)
        assertEquals(0.0, first.wind)
        val later = report.at(Instant.ofEpochSecond(7201))!!
        assertEquals("北风", later.windFrom)
        assertEquals(173, later.aqi)
        assertNull(later.humidity)
        assertNull(later.pm25)
        assertEquals(report, Forecast.decode(report.encode()))
        assertFalse(report.encode().contains("latitude"))
        assertFalse(report.encode().contains("107.9734"))
        assertNull(report.at(Instant.ofEpochSecond(3604)))
        assertNull(report.at(Instant.ofEpochSecond(10801)))
        assertNotNull(Forecast.parse(now, null, air)?.at(now)?.aqi)
        assertNull(Forecast.parse(now, wx, null)?.at(now)?.aqi)
        assertNull(Forecast.parse(now, null, null))
        assertNull(
            Forecast.parse(
                now,
                JSONObject("""{"hourly":{"time":[3600],"temperature_2m":[null]}}"""),
                null,
            )
        )
    }

    @Test
    fun bandUsesOnlyCurrentForecastValuesAndDoesNotReadLocationInTheBackground() {
        val weather =
            JSONObject(
                """{"latitude":29.4321,"longitude":81.65,"daily":{"time":[0,86400],"weather_code":[2,61],"temperature_2m_min":[17.5,16],"temperature_2m_max":[26,25]},"hourly":{"time":[3600,7200],"temperature_2m":[21,23],"apparent_temperature":[22,24],"relative_humidity_2m":[60,55],"wind_speed_10m":[5,4],"wind_direction_10m":[90,270],"weather_code":[2,3]}}"""
            )
        val source = Forecast.parse(now, weather, null)!!
        val cached = Forecast.decode(source.encode())!!
        val outgoing = cached.forBand(now)!!
        assertFalse(outgoing.contains("29.4321"))
        assertEquals(
            18.0,
            JSONObject(outgoing).getJSONObject("current").getDouble("wind_speed_10m"),
            0.001,
        )
        assertEquals(2, JSONObject(outgoing).getJSONObject("daily").getJSONArray("time").length())
        assertNull(cached.forBand(now.plusSeconds(86400)))
    }

    @Test
    fun roundedQueriesOnlyAskForWeatherOrAir() {
        val url = Forecast.url(false, 11.27583, -23.41234)
        assertTrue(url.contains("latitude=11.3&longitude=-23.4"))
        assertTrue(url.contains("wind_speed_unit=ms"))
        val air = Forecast.url(true, 11.27583, -23.41234)
        assertTrue(air.contains("us_aqi,pm2_5,pm10"))
        assertFalse(air.contains("11.27583"))
    }
}
