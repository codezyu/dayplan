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

enum class TransferStage { PREPARING, SENDING, REPLAY, WAITING, CHECKING }
data class FaceTransfer(val stage:TransferStage,val sentPercent:Int)

private class FaceWindow(val start:Int,val end:Int) {
    var position=start
    var sequence=0
    var requestedAgain=false
    fun sameRange(other:FaceWindow)=start==other.start && end==other.end
}

internal suspend fun Session.installFace(data:ByteArray,idleMillis:Long=30_000,
                                         progress:(FaceTransfer)->Unit={}):InstalledFace {
    val name=String.format(Locale.ROOT,"%09d_1.0.0",Random.nextInt(1_000_000_000))
    val info=FileUpload.FileInfoSend.Request(params,data.size,name,FileUpload.Filetype.watchface,null,null,null,null)
    progress(FaceTransfer(TransferStage.PREPARING,0))
    unfinishedUpload=true
    link.fileTransfer(true)
    try {
        send(info.serialize())
        transferFace(data,idleMillis,progress)
    } finally {
        link.fileTransfer(false)
    }
    progress(FaceTransfer(TransferStage.CHECKING,100))
    delay(750)
    val installed=faces()
    val added=installed.firstOrNull { it.name==name.substringBefore('_') }
        ?: throw BandError("传输已结束，手环尚未确认安装，请刷新表盘列表")
    return InstalledFace(added,installed)
}

private suspend fun Session.transferFace(data:ByteArray,idleMillis:Long,progress:(FaceTransfer)->Unit) {
    var fileId:Byte?=null
    var transfer:FileUpload.FileUploadParams?=null
    var window:FaceWindow?=null
    val queued=ArrayDeque<FaceWindow>()
    var deferredRequest:FaceWindow?=null
    val sender=FileUpload.FileNextChunkSend(params)
    var sent=0
    var confirmed=0
    var lastRange:FaceWindow?=null
    var repeats=0
    var replays=0
    var waitingSince=TimeSource.Monotonic.markNow()
    var replaySince:kotlin.time.TimeMark?=null
    fun percent(bytes:Int=sent)=(bytes*100L/data.size).toInt()
    fun stalled(repeated:Boolean=false):Nothing {
        val stage=when {
            sent==0 -> "手环未开始接收表盘"
            repeated -> "补发后手环仍在请求同一段（28/05）"
            sent<data.size -> "手机已发 ${percent()}%，" +
                (if(confirmed==0)"手环未确认首段" else "手环确认到 ${percent(confirmed)}%") + "（28/05）"
            else -> "手机已发完，手环未确认接收（28/07）"
        }
        val detail=lastRange?.let { part ->
            listOf("请求 ${part.start}+${part.end-part.start} B","单元 ${transfer?.unit_size} B",
                "间隔 ${transfer?.interval} ms",link.fileWriteInfo(),"重复 $repeats 次","补发 $replays 次")
                .filter { it.isNotBlank() }.joinToString(" · ")
        }
        throw BandError("$stage。传输已停止，请刷新表盘列表核对。"+detail?.let { "\n$it" }.orEmpty())
    }
    fun begin(range:FaceWindow) {
        deferredRequest=null
        val offset=range.start
        if(offset>confirmed) {
            confirmed=offset
            replaySince=null
        }
        if(offset<sent){
            // Time spent sending a legitimate correction does not consume the reply wait.
            // Stop a loop of fully replayed requests only BETWEEN passes, never mid-unit.
            val since=replaySince
            if(range.end<=sent && since!=null && since.elapsedNow().inWholeMilliseconds>=idleMillis)
                stalled(repeated=true)
            if(since==null) replaySince=TimeSource.Monotonic.markNow()
            replays++
            link.retryFileWrites()
            progress(FaceTransfer(TransferStage.REPLAY,percent()))
        }
        lastRange=range
        window=range
    }
    while(true){
        if(window==null && queued.isNotEmpty()) begin(queued.removeFirst())
        val active=window
        // A 28/05 can correct the offset while a burst is still in flight. Give it and
        // 28/08 priority at unit boundaries, without splitting an on-wire unit or
        // introducing a second consumer of the session's notifications.
        val waiting=waitingSince.elapsedNow().inWholeMilliseconds
        if(active!=null && waiting>=idleMillis) stalled(repeated=true)
        val packet=if(active!=null) pollNext() else {
            // Only charge silence while the phone is waiting for the next device command.
            // Individual Android characteristic writes already have their own timeout.
            val duplicate=deferredRequest
            // A repeated demand can also mean the first pass really was lost. Give the
            // next offset priority for one second. If it doesn't arrive, service exactly
            // one outstanding peer request. Silence by itself never causes another write.
            val limit=if(duplicate!=null) minOf(idleMillis,1_000L) else idleMillis
            val received=withTimeoutOrNull(limit-waiting) { next() }
            if(received==null) {
                if(duplicate==null) stalled()
                begin(duplicate)
                waitingSince=TimeSource.Monotonic.markNow()
                continue
            }
            received
        }
        if(packet==null) {
            checkNotNull(active)
            val config=checkNotNull(transfer)
            val started=TimeSource.Monotonic.markNow()
            val length=minOf(config.unit_size,active.end-active.position)
            val parts=sender.serializeFileUnit(data,active.position,length,config.file_id,
                active.sequence++,config.no_encrypt.toInt()==0)
            for(part in parts) link.sendFile(part,params.mtu)
            active.position+=length
            if(active.position>sent){
                val before=percent()
                sent=active.position
                replaySince=null
                if(percent()!=before) progress(FaceTransfer(TransferStage.SENDING,percent()))
            }
            if(active.position==active.end){
                window=null
                if(active.requestedAgain && active.end<data.size)
                    deferredRequest=FaceWindow(active.start,active.end)
                progress(FaceTransfer(TransferStage.WAITING,percent()))
            } else {
                // Count the time spent waiting for GATT towards the negotiated unit spacing.
                val pause=config.interval-started.elapsedNow().inWholeMilliseconds
                if(pause>0) delay(pause)
            }
            waitingSince=TimeSource.Monotonic.markNow()
            continue
        }
        if(packet.serviceId!=FileUpload.id){
            handleEvent(packet)
            continue
        }
        val id=fileId
        if(id!=null && packet.commandId.toInt() in 5..8 &&
            packet.tlv?.getAsInteger(1,id.toInt() and 255)!=(id.toInt() and 255)) continue
        val status=packet.tlv?.getAsInteger(0x7f,0) ?: 0
        if((status!=0 || packet is FileUpload.FileInfoSend.Response) && status!=HuaweiConstants.RESULT_SUCCESS_INT){
            if(packet is FileUpload.FileInfoSend.Response) unfinishedUpload=false
            throw CommandRejected(0x28,packet.commandId.toInt(),status)
        }
        packet.parseTlv()
        when (packet) {
            is FileUpload.FileHashSend.Response -> {
                if(fileId==null) waitingSince=TimeSource.Monotonic.markNow()
                fileId=packet.fileId
                val sha=MessageDigest.getInstance("SHA-256").digest(data)
                send(FileUpload.FileHashSend.Request(params,sha,packet.fileId).serialize())
            }
            is FileUpload.FileUploadConsultAck.Response -> {
                if(transfer==null) waitingSince=TimeSource.Monotonic.markNow()
                window=null
                deferredRequest=null
                queued.clear()
                transfer=packet.fileUploadParams
                fileId=transfer.file_id
                send(FileUpload.FileUploadConsultAck.Request(params,transfer.no_encrypt,transfer.file_id).serialize())
            }
            is FileUpload.FileNextChunkParams -> {
                val config=transfer ?: throw BandError("未完成传输协商")
                val pos=packet.bytesUploaded
                if(pos !in data.indices || packet.nextchunkSize<=0 || config.unit_size<=0) throw BandError("表盘传输进度异常")
                val range=FaceWindow(pos,pos+minOf(packet.nextchunkSize,data.size-pos))
                when {
                    // Repeated 28/05 while this exact window is streaming is not a new
                    // window. Resetting its sequence here can prevent reaching its end.
                    active!=null && active.sameRange(range) -> {
                        repeats++
                        if(active.sequence>0 && replaySince==null) active.requestedAgain=true
                    }
                    queued.any { it.sameRange(range) } -> repeats++
                    active!=null && pos>=active.end -> queued.addLast(range)
                    else -> {
                        begin(range)
                        waitingSince=TimeSource.Monotonic.markNow()
                    }
                }
            }
            is FileUpload.FileUploadResult.Response -> {
                send(FileUpload.FileUploadResult.Request(params,fileId ?: throw BandError("缺少表盘编号")).serialize())
                unfinishedUpload=false
                break
            }
            is FileUpload.FileUploadDeviceResponse.Response -> throw BandError("传输失败（${packet.code}）")
        }
    }
}
