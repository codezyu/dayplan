// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band.ble

import com.codezyu.band.wire.*
import java.time.LocalTime
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class AlarmSlot(val id:Int,val time:LocalTime,val repeat:Int,val name:String,val enabled:Boolean)
data class Face(val name:String,val version:String,val current:Boolean,val factory:Boolean,val title:String?=null)
enum class Setting(val label:String,val service:Int,val command:Int){
    HEART("连续心率监测",7,0x17),
    REALTIME("实时心率监测",7,0x1c),
    SPO("自动血氧监测",7,0x24),
    SLEEP("科学睡眠",7,0x16),
    STRESS("自动压力监测",0x20,9),
    HIGH("心率过高提醒",7,0x1d),
    LOW("心率过低提醒",7,0x22),
    OXYGEN("低血氧提醒",7,0x25),
    INACTIVE("久坐提醒",7,7),
    LIFT("抬腕亮屏",1,9),
    ROTATE("转腕切换",1,0x1b),
    WRIST("佩戴手腕",1,0x1a),
    DND("定时勿扰",1,10)
}

data class SettingValue(val enabled:Boolean,val number:Int=0,val from:LocalTime=LocalTime.of(8,0),
                        val to:LocalTime=LocalTime.of(22,0)){
    fun encode()=listOf(enabled,number,from,to).joinToString("|")
    companion object {
        fun parse(s:String):SettingValue {
            val a=s.split("|")
            return SettingValue(a[0].toBoolean(),a[1].toInt(),LocalTime.parse(a[2]),LocalTime.parse(a[3]))
        }
    }
}
private fun LocalTime.wire()=byteArrayOf(hour.toByte(),minute.toByte())

suspend fun Session.setting(key:Setting, v:SettingValue,calibration:HuaweiStressParser.StressData?) {
    if(!supports(key.service,key.command)) throw BandError("当前固件未报告支持此设置")
    val on=v.enabled
    val n=v.number.toByte()
    val cmd=when(key){
        Setting.HEART -> FitnessData.EnableAutomaticHeartrate.Request(params,on)
        Setting.REALTIME -> FitnessData.EnableRealtimeHeartRate.Request(params,on)
        Setting.SPO -> FitnessData.EnableAutomaticSpo.Request(params,on)
        Setting.SLEEP -> FitnessData.TruSleep.Request(params,on)
        Setting.HIGH -> FitnessData.HighHeartRateAlert.Request(params,on,n)
        Setting.LOW -> FitnessData.LowHeartRateAlert.Request(params,on,n)
        Setting.OXYGEN -> FitnessData.LowSpoAlert.Request(params,on,n)
        Setting.INACTIVE -> FitnessData.ActivityReminder.Request(params,on,n,v.from.wire(),v.to.wire(),127)
        Setting.LIFT -> DeviceConfig.ActivateOnLiftRequest(params,on)
        Setting.ROTATE -> DeviceConfig.NavigateOnRotateRequest(params,on)
        Setting.WRIST -> DeviceConfig.WearLocationRequest(params,if(on) 1 else 0)
        Setting.DND -> {
            ask(DeviceConfig.DndDeleteRequest(params))
            DeviceConfig.DndAddRequest(params,on,v.from.wire(),v.to.wire(),127,0,supports(1,0x1d))
        }
        Setting.STRESS -> if(on) {
            val data=calibration ?: throw BandError("需要手环提供已有的压力校准记录。请先同步，未校准时无法开启。")
            Stress.AutomaticStress.Request(params,1,data.score,data.features,(data.endTime/1000).toInt())
        } else Stress.AutomaticStress.Request(params,2,0,null,0)
    }
    ask(cmd)
}

suspend fun Session.alarms():List<AlarmSlot>{
    val reply=ask(Alarms.EventAlarmsList.Request(params)) as Alarms.EventAlarmsList.Response
    return reply.eventAlarms.filter { it.startHour.toInt() in 0..23 && it.startMinute.toInt() in 0..59 }.map {
        AlarmSlot(it.index.toInt(),LocalTime.of(it.startHour.toInt(),it.startMinute.toInt()),
            it.repeat.toInt() and 127,it.name,it.status)
    }.sortedBy { it.id }
}
suspend fun Session.writeAlarms(slots:List<AlarmSlot>){
    val packet=Alarms.EventAlarmsRequest(params)
    for(a in slots) packet.addEventAlarm(Alarms.EventAlarm(a.id.toByte(),a.enabled,a.time.hour.toByte(),
        a.time.minute.toByte(),a.repeat.toByte(),a.name))
    ask(packet)
}

suspend fun Session.find(start:Boolean) {
    if (!hasExtension(79)) throw BandError("此固件未提供查找手环功能")
    val item=HuaweiTLV().put(5,900100002).put(6,(if(start) 2 else 1).toByte())
    val command=HuaweiPacket(params).apply {
        serviceId=0x37
        commandId=1
        setTlv(HuaweiTLV().put(1,"hw.unitedevice.finddevice").put(2,"findDevice")
            .put(0x83,HuaweiTLV().put(0x84,item)))
        complete=true
    }
    send(command.serialize())
}

/** Config replies share 37/01 with other features. A sent request alone cannot prove vibration. */
internal suspend fun Session.locate(durationMs:Long=5000):String {
    find(true)
    var acknowledged=false
    var rejected=false
    try {
        withTimeoutOrNull(durationMs) {
            while(true) {
                val packet=next()
                if(packet.serviceId.toInt()!=0x37 || packet.commandId.toInt()!=1){
                    handleEvent(packet)
                    continue
                }
                val fields=packet.tlv ?: continue
                val named=(1..2).filter { fields.contains(it) }.map { fields.getString(it) }
                if(named.isNotEmpty() && named.none { it=="findDevice" || it=="hw.unitedevice.finddevice" }) continue
                val result=fields.getAsInteger(0x7f,-1)
                if(result>0 && result!=HuaweiConstants.RESULT_SUCCESS_INT){
                    rejected=true
                    if(result==NO_PERMISSION) throw CommandRejected(0x37,1,result)
                    throw BandError("手环拒绝查找指令（37/01 · %X）".format(result))
                }
                if(!fields.contains(0x83)) continue
                val replies=fields.getObject(0x83).getObjects(0x84)
                if(replies.any { it.getAsInteger(5,-1)==900100002 && it.getAsInteger(6,-1)==2 }){
                    acknowledged=true
                    report("手环已回应查找指令")
                    awaitCancellation()
                }
            }
        }
    } finally {
        if(!rejected) withContext(NonCancellable){ find(false) }
    }
    return if(acknowledged) "手环已回应，查找结束" else "查找指令已发送，手环未回执，请确认是否振动"
}

private suspend fun Session.readFaceList():Watchface.DeviceWatchInfo.Response {
    // Ask for watchface parameters only when this connection first needs the list.
    if(watchfaceListMode==null && supports(0x27,1)) {
        optional { ask(Watchface.WatchfaceParams.Request(params),2500) }
    }
    // Production list requests use tag 06 = 3 or 1. Remember only a mode the band accepted.
    var mode:Byte=watchfaceListMode ?: 3
    while(true) {
        try {
            val reply=ask(Watchface.DeviceWatchInfo.Request(params,mode)) as Watchface.DeviceWatchInfo.Response
            watchfaceListMode=mode
            return reply
        } catch(e:CommandRejected) {
            if(e.service!=0x27 || e.command!=2 || e.status!=NO_PERMISSION || mode.toInt()==1) throw e
            mode=1
        }
    }
}

suspend fun Session.faces():List<Face>{
    val reply=readFaceList()
    val installed=reply.watchfaceInfoList
    if(installed.isEmpty()) return emptyList()
    val names=optional {
        val request=Watchface.WatchfaceNameInfo.Request(params,installed)
        (ask(request,2500) as Watchface.WatchfaceNameInfo.Response).watchFaceNames
    }
    return installed.map {
        Face(it.fileName,it.version,it.isCurrent,it.isFactory,names?.get(it.fileName)?.takeIf { n->n.isNotBlank() })
    }
}
suspend fun Session.selectFace(face:Face,remove:Boolean){
    val action=if(remove) Watchface.WatchfaceOperation.operationDelete else Watchface.WatchfaceOperation.operationActive
    val cmd=Watchface.WatchfaceOperation.Request(params,face.name+"_"+face.version,action)
    send(cmd.serialize())
    // Some firmware sends a confirm event instead of a direct operation acknowledgement.
    kotlinx.coroutines.delay(650)
}
