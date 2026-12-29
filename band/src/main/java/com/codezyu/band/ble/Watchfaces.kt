// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from Gadgetbridge's HuaweiFwHelper and Huawei upload transaction (service 0x28).
package com.codezyu.band.ble

import com.codezyu.band.wire.FileUpload
import com.codezyu.band.wire.HuaweiConstants
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.random.Random
import kotlin.time.TimeSource

private fun zipEntry(input:InputStream,name:String):ByteArray? {
    ZipInputStream(input.buffered()).use { zip ->
        while(true){
            val entry=zip.nextEntry ?: break
            if (entry.name==name) return zip.readBytes()
        }
    }
    return null
}

internal data class FacePackage(val data:ByteArray,val description:ByteArray?,val cover:ByteArray?)

internal fun readFacePackage(input:InputStream):FacePackage {
    var face:ByteArray?=null
    var description:ByteArray?=null
    var cover:ByteArray?=null
    ZipInputStream(input.buffered()).use { zip->
        while(true){
            val entry=zip.nextEntry ?: break
            when(entry.name.lowercase(Locale.ROOT)){
                "com.huawei.watchface" -> face=zip.readBytes()
                "description.xml" -> description=zip.readBytes()
                "preview/cover.jpg","preview/cover.png" -> cover=zip.readBytes()
                "preview/icon_small.jpg","preview/icon_small.png" -> if(cover==null)cover=zip.readBytes()
            }
        }
    }
    val raw=face ?: throw BandError("请选择含 com.huawei.watchface 的华为 .hwt 表盘包")
    val payload=if(raw.size>=2 && raw[0].toInt()==0x50 && raw[1].toInt()==0x4b)
        zipEntry(raw.inputStream(),"watchface.bin") ?: throw BandError("表盘包缺少 watchface.bin")
        else raw
    if (payload.isEmpty()) throw BandError("表盘文件为空")
    return FacePackage(payload,description,cover)
}

fun watchfaceBytes(input:InputStream):ByteArray = readFacePackage(input).data

internal data class InstalledFace(val face:Face,val list:List<Face>)

internal suspend fun Session.installFace(data:ByteArray,idleMillis:Long=30_000):InstalledFace {
    val name=String.format(Locale.ROOT,"%09d_1.0.0",Random.nextInt(1_000_000_000))
    val info=FileUpload.FileInfoSend.Request(params,data.size,name,FileUpload.Filetype.watchface,null,null,null,null)
    report("正在请求手环接收表盘…")
    unfinishedUpload=true
    send(info.serialize())
    var fileId:Byte?=null
    var transfer:FileUpload.FileUploadParams?=null
    var sent=0
    var advanced=TimeSource.Monotonic.markNow()
    fun percent()=(sent*100L/data.size).toInt()
    fun stalled():Nothing {
        val stage=when {
            sent==0 -> "手环未开始接收表盘"
            sent<data.size -> "已发送 ${percent()}%，手环未继续请求数据（28/05）"
            else -> "已发送全部数据，手环未确认接收（28/07）"
        }
        throw BandError("$stage。传输已停止，请重新连接后读取表盘列表。")
    }
    while(true){
        // Unrelated events and repeated requests for the same bytes do not extend the deadline.
        val remaining=idleMillis-advanced.elapsedNow().inWholeMilliseconds
        val packet=withTimeoutOrNull(remaining) { next() } ?: stalled()
        if(packet.serviceId!=FileUpload.id){
            handleEvent(packet)
            continue
        }
        packet.parseTlv()
        val id=fileId
        if(id!=null && packet.commandId.toInt() in 5..8 &&
            packet.tlv?.getAsInteger(1,id.toInt() and 255)!=(id.toInt() and 255)) continue
        when (packet) {
            is FileUpload.FileInfoSend.Response -> {
                if(packet.result==100004) throw BandError("手环拒绝开始安装（28/02 · 100004）。如上次传输中断，请等手环退出传输后再试。")
                if(packet.result!=HuaweiConstants.RESULT_SUCCESS_INT) {
                    unfinishedUpload=false
                    throw BandError("手环拒绝安装（28/02 · ${packet.result}）")
                }
            }
            is FileUpload.FileHashSend.Response -> {
                if(fileId==null) advanced=TimeSource.Monotonic.markNow()
                fileId=packet.fileId
                val sha=MessageDigest.getInstance("SHA-256").digest(data)
                send(FileUpload.FileHashSend.Request(params,sha,packet.fileId).serialize())
            }
            is FileUpload.FileUploadConsultAck.Response -> {
                if(transfer==null) advanced=TimeSource.Monotonic.markNow()
                transfer=packet.fileUploadParams
                fileId=transfer.file_id
                send(FileUpload.FileUploadConsultAck.Request(params,transfer.no_encrypt,transfer.file_id).serialize())
            }
            is FileUpload.FileNextChunkParams -> {
                val config=transfer ?: throw BandError("未完成传输协商")
                var pos=packet.bytesUploaded
                if(pos !in data.indices || packet.nextchunkSize<=0 || config.unit_size<=0) throw BandError("表盘传输进度异常")
                val end=pos+minOf(packet.nextchunkSize,data.size-pos)
                val sender=FileUpload.FileNextChunkSend(params)
                var sequence=0
                if(pos<sent) report("手环请求补发表盘数据 · 已发送 ${percent()}%")
                while(pos<end) {
                    if(advanced.elapsedNow().inWholeMilliseconds>=idleMillis) stalled()
                    val length=minOf(config.unit_size,end-pos)
                    val parts=sender.serializeFileUnit(data,pos,length,config.file_id,sequence++,config.no_encrypt.toInt()==0)
                    for(part in parts) link.sendFile(part,params.mtu)
                    pos+=length
                    if(pos>sent) {
                        val before=percent()
                        sent=pos
                        advanced=TimeSource.Monotonic.markNow()
                        if(percent()!=before) report("正在发送表盘 · ${percent()}%")
                    }
                    if(pos<end && config.interval>0) delay(config.interval.toLong())
                }
                report(if(sent==data.size) "表盘已发送，等待手环确认…"
                    else "已发送 ${percent()}%，等待手环请求下一段…")
            }
            is FileUpload.FileUploadResult.Response -> {
                send(FileUpload.FileUploadResult.Request(params,fileId ?: throw BandError("缺少表盘编号")).serialize())
                unfinishedUpload=false
                break
            }
            is FileUpload.FileUploadDeviceResponse.Response -> throw BandError("传输失败（${packet.code}）")
        }
    }
    report("正在核对手环上的表盘…")
    delay(750)
    val installed=faces()
    val added=installed.firstOrNull { it.name==name.substringBefore('_') }
        ?: throw BandError("传输已结束，手环尚未确认安装，请刷新表盘列表")
    return InstalledFace(added,installed)
}
