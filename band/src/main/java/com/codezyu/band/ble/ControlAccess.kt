// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band.ble

import com.codezyu.band.wire.AccountRelated
import com.codezyu.band.wire.DeviceConfig
import com.codezyu.band.wire.HuaweiPacket

internal const val NO_PERMISSION = 100004
internal const val CONTROL_DENIED = "手环未授予控制权限"

// Also recognize failures persisted by 0.8.0/0.8.1, which used both hex and decimal.
internal fun String.isControlDenial() =
    contains(CONTROL_DENIED) || contains("· 186A4") || contains("· 100004") || contains("（100004）")

/** The owner is supplied explicitly for one existing pairing. Never guess, log or send an
 * empty account. A phone's BT address and an Android account are not the band's owner ID. */
internal class BandOwner(val number:String, val agreements:Boolean) {
    init { require(valid(number)) }
    companion object {
        fun valid(input:String) = input.length==17 && input.all { it in '0'..'9' }
    }
}

internal val Session.acceptsOwner get() = supports(0x1a,5) && supports(0x1a,6)

/** Use only the capabilities reported by this device. Never request an account switch (1A/06).
 * These packets run once per connection, following the normal encrypted pairing handshake. */
internal suspend fun Session.setupOwner(owner:BandOwner,deviceName:String) {
    if(!acceptsOwner) throw BandError("当前连接未报告账号核对功能，请核对手环固件和配对状态")
    report("正在核对手环控制权限…")
    val reply=ask(AccountRelated.SendExtendedAccountToDevice.Request(params,hasExtension(0xac),owner.number))
    if(reply.tlv?.getAsInteger(2,0)==1)
        throw BandError("手环提示账号不一致。请取消手环上的切换或重置提示，保留原配对。")
    if(owner.agreements && supports(1,0x30)) ask(DeviceConfig.AcceptAgreement.Request(params))
    if(hasExtension(109)) {
        // Some devices apply 01/3E without an acknowledgement. Check real reads below.
        try { ask(DeviceConfig.SetUpDeviceStatusRequest(params,1,deviceName),3000) }
        catch(_:ResponseTimeout) { }
    }
}

/** Only reads are used to verify access. No test alarm, vibration, file registration or upload. */
internal data class ControlCheck(
    val alarms:List<AlarmSlot>?,
    val faces:List<Face>?,
    val alarmFailure:String?,
    val faceFailure:String?,
) {
    val denied get()=listOfNotNull(alarmFailure,faceFailure).any { it.isControlDenial() }
    val verified get() = alarms!=null || faces!=null
    val description get() = listOf(
        if(alarms==null) "闹钟 · $alarmFailure" else "闹钟 · 已读到 ${alarms.size} 个",
        if(faces==null) "表盘 · $faceFailure" else "表盘 · 已读到 ${faces.size} 个",
    ).joinToString("\n")
}

internal suspend fun Session.checkControls():ControlCheck {
    suspend fun <T> probe(block:suspend ()->T):Pair<T?,String?> = try { block() to null }
        catch(e:CommandRejected) { null to if(e.status==NO_PERMISSION) "无权限（100004）" else "手环拒绝（${e.status}）" }
        catch(_:ResponseTimeout) { null to "手环未及时响应" }
        catch(_:BandError) { null to "未能读取" }
        catch(_:HuaweiPacket.ParseException) { null to "回复格式不完整" }
    report("正在核对闹钟…")
    val (alarms,alarmFailure)=probe { alarms() }
    report("正在核对已安装的表盘…")
    val (faces,faceFailure)=probe { faces() }
    return ControlCheck(alarms,faces,alarmFailure,faceFailure)
}
