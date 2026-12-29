// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from Gadgetbridge 0.95.1 Weather.java and HuaweiWeatherManager.java.
package com.codezyu.band.ble

import com.codezyu.band.weather.Forecast
import com.codezyu.band.wire.HuaweiConstants
import com.codezyu.band.wire.HuaweiPacket
import com.codezyu.band.wire.HuaweiTLV
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

private const val WEATHER=0x0f

private fun Session.weatherPacket(command:Int,fields:HuaweiTLV)=HuaweiPacket(params).apply {
    serviceId=WEATHER.toByte()
    commandId=command.toByte()
    setTlv(fields)
    complete=true
}

internal class WeatherSupport(private val basic:Int,private val extra:Int,private val extendedHourly:Boolean) {
    private val temperatures get()=basic and 8!=0
    val current get()=basic and 0x20!=0
    private val icons get()=extra and 4!=0
    val providesTemperature get()=temperatures || current

    fun now(report:Forecast):HuaweiTLV {
        val body=HuaweiTLV()
        val condition=HuaweiTLV()
        if(icons) condition.put(2,report.now.sky.icon.toByte())
        if(basic and 2!=0){
            // The device packs direction (1=NE ... 8=N) and Beaufort force into a short.
            val direction=((report.windDirection+22)/45)%8
            val force=listOf(2,6,12,20,29,39,50,62,75,89,103,118).count {report.windSpeed>it}
            val wind=((if(direction==0)8 else direction) shl 8) or force
            condition.put(3,wind.toShort())
        }
        if(icons || basic and 2!=0) body.put(0x81,condition)
        if(temperatures) body.put(0x85,HuaweiTLV().put(6,report.today.low.toByte()).put(7,report.today.high.toByte()))
        if(basic and 0x10!=0) body.put(8,"当前位置")
        if(current) body.put(9,report.now.temperature.toByte())
        if(basic and 0x40!=0) body.put(0x0a,0.toByte())
        if(extra and 1!=0) body.put(0x0c,report.now.time)
        if(extra and 2!=0) body.put(0x0e,"Open-Meteo")
        if(extendedHourly) body.put(0x10,report.humidity.toByte()).put(0x11,report.windSpeed.roundToInt())
            .put(0x12,report.feelsLike)
        return body
    }

    fun forecast(report:Forecast):HuaweiTLV {
        val payload=HuaweiTLV()
        val hours=HuaweiTLV()
        for(hour in report.hours){
            val fields=HuaweiTLV().put(3,hour.time)
            if(icons) fields.put(4,hour.sky.icon.toByte())
            if(providesTemperature) fields.put(5,hour.temperature.toByte())
            hours.put(0x82,fields)
        }
        if(report.hours.isNotEmpty()) payload.put(0x81,hours)
        val days=HuaweiTLV()
        report.days.forEachIndexed { index,day->
            val fields=HuaweiTLV().put(0x12,report.now.time+index*86400)
            val sky=if(index==0) report.now.sky else day.sky
            if(icons) fields.put(0x13,sky.icon.toByte())
            if(temperatures) fields.put(0x14,day.high.toByte()).put(0x15,day.low.toByte())
            days.put(0x91,fields)
        }
        return payload.put(0x90,days)
    }
}

internal suspend fun Session.sendWeather(data:Forecast,enabled:()->Boolean):String {
    if(!supports(WEATHER,1)) throw BandError("手环没有报告天气推送能力")
    // 0F/09 is a preamble, not the temperature write. A silent or rejected preamble
    // can still be followed by the device's own 0F/02 capability response.
    send(weatherPacket(9,HuaweiTLV().put(1,3.toByte())).serialize())
    try {
        withTimeoutOrNull(1100){ receive(WEATHER,9) }
    } catch(e:CommandRejected) {
        if(e.service!=WEATHER || e.command!=9 || e.status!=0x186a4) throw e
    }
    if(!enabled())return ""
    if(supports(WEATHER,5)) optional { ask(weatherPacket(5,HuaweiTLV().put(1,0.toByte())),1600) }
    suspend fun capability(command:Int)=ask(weatherPacket(command,HuaweiTLV().put(1)),3000).tlv.getAsInteger(1)
    val basic=capability(2)
    val extra=if(supports(WEATHER,6)) optional {capability(6)} ?: 0 else 0
    val fields=WeatherSupport(basic,extra,hasExtension(0xc0))
    if(!fields.providesTemperature) throw BandError("手环未报告支持温度显示")
    if(!enabled()) return ""
    val receipt=ask(weatherPacket(1,fields.now(data)),4000)
    val status=receipt.tlv?.getAsInteger(0x7f,-1)
    val acknowledged=status==0 || status==HuaweiConstants.RESULT_SUCCESS_INT
    val summary=when {
        !acknowledged -> "天气已发送，手环未确认（0F/01）"
        !fields.current -> "手环已接收高低温，未报告当前气温显示能力"
        else -> "已更新手环天气"
    }
    if(supports(WEATHER,8) && enabled()){
        val result=optional { ask(weatherPacket(8,fields.forecast(data)),4000) }
        if(result==null && acknowledged && fields.current) return "气温已更新，预报未确认"
    }
    return summary
}
