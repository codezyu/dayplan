// SPDX-License-Identifier: AGPL-3.0-or-later
// Huawei notification TLVs adapted from Gadgetbridge 0.95.1 Notifications and SendNotificationRequest.
package com.codezyu.band.alerts

import com.codezyu.band.ble.BandError
import com.codezyu.band.ble.ResponseTimeout
import com.codezyu.band.ble.Session
import com.codezyu.band.wire.HuaweiPacket
import com.codezyu.band.wire.HuaweiTLV

data class ForwardingOptions(
    val enabled:Boolean=false, val packages:Set<String> = emptySet(), val showContent:Boolean=false
) {
    fun allows(packageName:String)=enabled && packageName in packages

    /** Do not even inspect the notification extras when previews are turned off. */
    fun capture(packageName:String,appName:String,content:()->Pair<String,String>):BandNotice? {
        if(!allows(packageName))return null
        val details=if(showContent) content() else null
        return BandNotice(packageName,appName,details?.first.orEmpty(),details?.second.orEmpty())
    }
}

data class BandNotice(val source:String,val appName:String,val title:String,val text:String) {
    fun forDelivery(options:ForwardingOptions):BandNotice? = when {
        !options.allows(source) -> null
        !options.showContent -> copy(title="",text="")
        else -> this
    }
}

internal fun String.fitUtf8(maxBytes:Int):String {
    var used=0
    var i=0
    while(i<length) {
        val cp=codePointAt(i)
        used+=when {cp<128->1;cp<2048->2;cp<65536->3;else->4}
        if(used>maxBytes) break
        i+=Character.charCount(cp)
    }
    return substring(0,i)
}

private fun notificationPacket(params:HuaweiPacket.ParamsProvider,command:Int,fields:HuaweiTLV) =
    HuaweiPacket(params).apply {
        serviceId=2
        commandId=command.toByte()
        setTlv(fields)
        complete=true
    }

internal fun BandNotice.asPacket(params:HuaweiPacket.ParamsProvider,id:Short,maxBytes:Int,
                                 timestamp:Boolean,keys:Boolean):HuaweiPacket {
    val texts=HuaweiTLV()
    fun field(kind:Int,value:String){
        val element=HuaweiTLV().put(0x0e,kind.toByte()).put(0x0f,2.toByte())
        if(value.isNotEmpty()) element.put(0x10,value)
        texts.put(0x8d,element)
    }
    field(3,title.ifBlank { appName }.fitUtf8(96))
    field(2,"")
    field(1,text.ifBlank { if(title.isBlank())"收到新通知" else appName }.fitUtf8(maxBytes))
    val body=HuaweiTLV().put(1,id).put(2,0x7f.toByte()).put(3,true)
        .put(0x84,HuaweiTLV().put(0x8c,texts)).put(0x11,source.fitUtf8(127))
    if(timestamp)body.put(0x15,(System.currentTimeMillis()/1000).toInt())
    // Use local IDs instead of forwarding Android keys, account IDs or channel names.
    if(keys)body.put(0x19,"band-$id").put(0x1a,id.toInt()).put(0x1b,"")
    return notificationPacket(params,1,body)
}

internal class NotificationsUnavailable:BandError("手环未报告通知推送能力")

internal suspend fun Session.configureNotices():Int {
    if(!supports(2,1))throw NotificationsUnavailable()
    val limit=optional {
        val constraints=ask(notificationPacket(params,2,HuaweiTLV().put(1)),2000)
        val kinds=constraints.tlv.getObject(0x81).getObject(0x82).getObject(0x90).getObjects(0x91)
        kinds.firstOrNull { it.getAsInteger(0x12)==1 }?.getAsInteger(0x14)
    }?.takeIf { it>0 } ?: 256
    if(supports(2,4)) {
        val enable=HuaweiTLV().put(0x81,HuaweiTLV().put(2,true).put(3,true))
        send(notificationPacket(params,4,enable).serialize())
        try { receive(2,4,600) } catch(_:ResponseTimeout) { /* receipt optional */ }
    }
    return limit
}
