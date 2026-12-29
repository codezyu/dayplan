// SPDX-License-Identifier: AGPL-3.0-or-later
// Huawei Band 8 flow adapted from Gadgetbridge HuaweiSupportProvider (see NOTICE.md).
package com.codezyu.band.ble

import com.codezyu.band.wire.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.time.TimeSource

open class BandError(message:String):IOException(message)

internal class CommandRejected(val service:Int,val command:Int,val status:Int):
    BandError(if(status==NO_PERMISSION) "$CONTROL_DENIED（%02X/%02X · 100004）".format(service,command)
        else "手环拒绝指令（%02X/%02X · %X）".format(service,command,status))

internal class LinkTimeout:BandError("读取连接参数超时（01/01），请将手环靠近手机并确认其他运动应用已断开。")
internal class ResponseTimeout(service:Int,command:Int):
    BandError("手环响应超时（%02X/%02X）".format(service,command))

/** Only the read-only link probe may be repeated. Authentication and writes are outside its retry. */
internal suspend fun openBandLink(
    identity:PairIdentity,
    connect:suspend ()->BandLink,
    report:(String)->Unit,
    reconnect:Boolean,
    prepare:suspend (Session, DeviceConfig.LinkParams.Response)->Unit
):Session {
    var retry=false
    while(true) {
        if(retry){
            report("手环尚未响应，正在重新连接…")
            delay(450)
        }
        val link=connect()
        var prepared=false
        try {
            val session=Session(link,identity,report)
            val info=try {
                val wait=if(!reconnect) 15000L else if(retry) 10000L else 5000L
                session.ask(DeviceConfig.LinkParams.Request(session.params,GB.HuaweiDeviceType.BLE),wait)
                    as DeviceConfig.LinkParams.Response
            } catch(e:LinkTimeout) {
                if(!reconnect || retry) throw e
                retry=true
                continue
            }
            prepare(session,info)
            prepared=true
            return session
        } finally {
            if(!prepared) withContext(NonCancellable){ link.disconnect() }
        }
    }
}

class Session(val link:BandLink, val identity:PairIdentity, val report:(String)->Unit) {
    val params: HuaweiPacket.ParamsProvider = identity.params
    private val frames=Frames(params)
    private val pending=ArrayDeque<HuaweiPacket>()
    val commands=mutableMapOf<Int,Set<Int>>()
    var extensions=byteArrayOf()
    var sleepFileV2=false
    var stressFileV2=false
    internal var watchfaceListMode:Byte?=null
    internal var unfinishedUpload=false
    internal var ownerError:String?=null
        private set
    private var lastReply=TimeSource.Monotonic.markNow()
    private var checkLink=false
    fun hasExtension(n:Int) = ((extensions.getOrNull(n/8)?.toInt() ?: 0) and (1 shl (n%8))) != 0
    var power: Int?=null
        private set
    var firmware: String?=null
        private set

    fun supports(service:Int, command:Int)=commands[service]?.contains(command)==true
    suspend fun send(parts:List<ByteArray>) {
        for (part in parts) link.send(part,params.mtu)
        if(params.interval>0) delay(params.interval.toLong())
    }
    internal suspend fun next():HuaweiPacket {
        while(pending.isEmpty()) pending.addAll(frames.accept(link.read()))
        return pending.removeFirst()
    }
    /** Drain already delivered notifications between file units, using the same frame decoder. */
    internal fun pollNext():HuaweiPacket? {
        while(pending.isEmpty()) pending.addAll(frames.accept(link.poll() ?: return null))
        return pending.removeFirst()
    }
    internal suspend fun handleEvent(message:HuaweiPacket) {
        when(message) {
            is Watchface.WatchfaceConfirm.Response -> {
                message.parseTlv()
                send(Watchface.WatchfaceConfirm.Request(params,message.fileName).serialize())
            }
            is DeviceConfig.BatteryLevel.Response -> {
                message.parseTlv()
                power=message.level.toInt().takeIf { it in 0..100 }
            }
        }
    }
    suspend fun receive(service:Int,command:Int,timeout:Long=9000):HuaweiPacket {
        val result=withTimeoutOrNull(timeout){
            var message=next()
            while(message.serviceId.toInt()!=service || message.commandId.toInt()!=command) {
                handleEvent(message)
                message=next()
            }
            message
        } ?: if(service==1 && command==1) throw LinkTimeout()
             else throw ResponseTimeout(service,command)
        val status=result.tlv?.getAsInteger(0x7f,-1) ?: -1
        val weatherReady=service==0x0f && command==9 && status==0x000186a3
        if (status>0 && status!=HuaweiConstants.RESULT_SUCCESS_INT && !weatherReady && result !is DeviceConfig.SecurityNegotiation.Response) {
            if(status==NO_PERMISSION) checkLink=true
            throw CommandRejected(service,command,status)
        }
        result.parseTlv()
        lastReply=TimeSource.Monotonic.markNow()
        return result
    }
    suspend fun ask(packet:HuaweiPacket,timeout:Long=9000):HuaweiPacket {
        send(packet.serialize())
        return receive(packet.serviceId.toInt(),packet.commandId.toInt(),timeout)
    }
    suspend fun <T> optional(block:suspend ()->T):T? {
        return try { block() } catch (e:BandError) { null } catch (e:HuaweiPacket.ParseException) { null }
    }
    private suspend fun authenticate(firstStep:Request) {
        var step:Request?=firstStep
        while(step!=null){
            send(step.createRequest())
            val response=receive(step.serviceId.toInt(),step.commandId.toInt(),step.timeoutMs.toLong())
            step=step.accept(response)
        }
    }

    suspend fun pair(first:Boolean,phoneModel:String,info:DeviceConfig.LinkParams.Response) {
        report(if(first) "请在手环上确认配对" else "正在验证配对")
        params.deviceSupportType=info.deviceSupportType
        params.sliceSize=info.sliceSize.toInt() and 0xffff
        params.mtu=info.mtu.toInt() and 0xffff
        params.authVersion=info.authVersion
        params.authAlgo=info.authAlgo
        params.encryptMethod=info.encryptMethod
        val mode=params.deviceSupportType.toInt()
        val authType=if (mode in 1..4) {
            params.authMode=(if(mode==4) 4 else 2).toByte()
            val req=DeviceConfig.SecurityNegotiation.Request(params,params.authMode,identity.androidId,phoneModel)
            (ask(req) as DeviceConfig.SecurityNegotiation.Response).authType
        } else 0
        when {
            authType in listOf(0x186a0,5,6) -> {
                if(first) requestPin()
                authenticate(GetHiChainRequest(identity,first))
            }
            mode !in 1..4 || authType==1 || authType==2 -> {
                if(identity.secretKey==null) identity.secretKey=HuaweiCrypto.generateNonce()
                params.secretKey=identity.secretKey
                if(params.authMode.toInt()==2 && params.authVersion.toInt()!=2) requestPin()
                authenticate(GetAuthRequest(identity,info.serverNonce))
                val status=ask(DeviceConfig.BondParams.Request(params,identity.serial,identity.macAddress),32000)
                    as DeviceConfig.BondParams.Response
                params.setEncryptionCounter(status.encryptionCounter)
                if (params.authMode.toInt()==2 || status.status.toInt()!=1) authenticate(GetBondRequest(identity))
            }
            else -> throw BandError("此固件的配对方式暂不支持（$authType）")
        }
    }
    private suspend fun requestPin() {
        val pin=ask(DeviceConfig.PinCode.Request(params),35000) as DeviceConfig.PinCode.Response
        params.pinCode=pin.pinCode
    }

    private suspend fun readBattery(timeout:Long) {
        val battery=ask(DeviceConfig.BatteryLevel.Request(params),timeout) as DeviceConfig.BatteryLevel.Response
        power=battery.level.toInt().takeIf { it in 0..100 }
        checkLink=false
    }

    /** A connected GATT link may have lost its session. Probe only when reusing an idle or
     * rejected link, before starting an operation. Never repeat writes on another connection. */
    internal suspend fun reusable():Boolean {
        if(!checkLink && lastReply.elapsedNow().inWholeSeconds<15) return true
        return try {
            readBattery(2500)
            true
        } catch(_:IOException) { false }
          catch(_:HuaweiPacket.ParseException) { false }
    }

    internal suspend fun identify(owner:BandOwner?=null,deviceName:String="HUAWEI Band 8",
                                  expandFirst:Boolean=true) {
        report("正在读取电量与设备能力")
        // On a held Huawei connection 01/37 must precede ordinary queries. Use the previous
        // capability list when known. Discovery below still works on older devices.
        suspend fun expand() {
            optional {
                extensions=(ask(DeviceConfig.ExpandCapability.Request(params),2500)
                    as DeviceConfig.ExpandCapability.Response).expandCapabilities ?: byteArrayOf()
            }
        }
        if(expandFirst) expand()
        firmware=optional { (ask(DeviceConfig.ProductInfo.Request(params, GB.HuaweiDeviceType.BLE)) as DeviceConfig.ProductInfo.Response).softwareVersion }
        optional { ask(DeviceConfig.TimeRequest(params)) }
        readBattery(9000)
        val known=DeviceConfig.SupportedServices.knownSupportedServices
        val answers=(ask(DeviceConfig.SupportedServices.Request(params,known)) as DeviceConfig.SupportedServices.Response).supportedServices
        val active=listOf(1)+known.indices.filter { answers.getOrNull(it)?.toInt()==1 }.map { known[it].toInt() }
        val wanted=active.filter { it in setOf(1,2,7,8,10,11,0x0f,0x16,0x17,0x18,0x1a,0x1b,0x20,0x24,0x27,0x28,0x2c) }
        var cursor=0
        while(cursor<wanted.size){
            val request=DeviceConfig.SupportedCommands.Request(params)
            val first=cursor
            while (cursor<wanted.size) {
                val service=wanted[cursor]
                val ids=DeviceConfig.SupportedCommands.commandsPerService[service]
                if (ids!=null && !request.addCommandsForService(service.toByte(),ids)) break
                cursor++
            }
            if(cursor==first) {cursor++;continue}
            val response=ask(request) as DeviceConfig.SupportedCommands.Response
            for (row in response.commandsLists) commands[row.service]=row.commands.map { it.toInt() and 255 }.toSet()
        }
        if(!expandFirst && supports(1,0x37)) expand()
        // A control failure must not prevent access to the user's existing health records.
        if(owner!=null) {
            try { setupOwner(owner,deviceName) }
            catch(e:BandError) { ownerError=e.message }
            catch(_:HuaweiPacket.ParseException) { ownerError="手环未确认账号核对结果" }
        }
        if(supports(1,0x31)) optional {
            val settings=ask(DeviceConfig.SettingRelated.Request(params)) as DeviceConfig.SettingRelated.Response
            sleepFileV2=settings.truSleepNewSync
            stressFileV2=settings.rriNewSync
        }
        if(supports(1,0x35)) optional { ask(DeviceConfig.ConnectStatusRequest(params)) }
    }
}
