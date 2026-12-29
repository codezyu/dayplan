package com.codezyu.band

import com.codezyu.band.ble.WeatherSupport
import com.codezyu.band.weather.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class WeatherTest {
    private val sample="""{
        "current":{"time":1798351200,"temperature_2m":-2.2,"weather_code":71,
          "wind_speed_10m":12.6,"wind_direction_10m":270,"relative_humidity_2m":41,"apparent_temperature":-4.7},
        "daily":{"time":[1798300800,1798387200],"weather_code":[2,45],
          "temperature_2m_min":[-8.6,-6],"temperature_2m_max":[0.9,3]},
        "hourly":{"time":[1798351200,1798354800],"temperature_2m":[-2.2,-1.8],"weather_code":[71,73]}
    }"""

    @Test fun sendsRoundedCoordinatesAndWeatherParametersOnly(){
        val previous=Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val url=weatherUrl(39.90786,-116.402139)
            assertTrue(url.startsWith("https://api.open-meteo.com/v1/forecast?latitude=39.9&longitude=-116.4&"))
            assertEquals(listOf("latitude","longitude","current","daily","hourly","forecast_hours","forecast_days",
                "timezone","timeformat"),url.substringAfter('?').split('&').map { it.substringBefore('=') })
        }finally {Locale.setDefault(previous)}
    }

    @Test fun celsiusAndBasicCapabilities(){
        val data=parseForecast(sample)
        assertEquals("-2°C · 小雪",data.summary)
        val basic=WeatherSupport(0x69,0,false).now(data)
        assertEquals(-2,basic.getByte(9).toInt())
        assertEquals(0,basic.getByte(10).toInt())
        val range=basic.getObject(0x85)
        assertEquals(-9,range.getByte(6).toInt())
        assertEquals(1,range.getByte(7).toInt())
        for(tag in listOf(8,0x81,0x0c,0x0e,0x10,0x11,0x12))assertFalse(basic.contains(tag))
        assertFalse(WeatherSupport(1,0,false).providesTemperature)
    }

    @Test fun extendedCurrentAndForecastUseTheWatchFields(){
        val data=parseForecast(sample)
        val features=WeatherSupport(0x7b,7,true)
        val now=features.now(data)
        assertEquals(0x0e,now.getObject(0x81).getAsInteger(2))
        assertEquals(0x0603,now.getObject(0x81).getAsInteger(3))
        assertEquals("当前位置",now.getString(8))
        assertEquals("Open-Meteo",now.getString(14))
        assertEquals(1798351200,now.getInteger(12))
        assertEquals(41,now.getAsInteger(16))
        assertEquals(13,now.getInteger(17))
        assertEquals(-5,now.getInteger(18))
        val body=features.forecast(data)
        val hours=body.getObject(0x81).getObjects(0x82)
        val days=body.getObject(0x90).getObjects(0x91)
        assertEquals(2,hours.size)
        assertEquals(2,days.size)
        assertEquals(0x0f,hours.last().getAsInteger(4))
        assertEquals(-2,hours.first().getByte(5).toInt())
        assertEquals(1798351200+86400,days.last().getInteger(0x12))
        assertEquals(0x12,days.last().getAsInteger(0x13))
        assertEquals(3,days.last().getByte(0x14).toInt())
        assertEquals(-6,days.last().getByte(0x15).toInt())
        assertEquals(5,sky(99).icon)
        assertEquals(0x63,sky(-1).icon)
    }
}
