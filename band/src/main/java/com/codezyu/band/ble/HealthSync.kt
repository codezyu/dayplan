// SPDX-License-Identifier: AGPL-3.0-or-later
// Health page and file transfers, adapted from Gadgetbridge's Huawei requests.
package com.codezyu.band.ble

import com.codezyu.band.data.HealthStore
import com.codezyu.band.wire.*
import com.codezyu.band.wire.FileDownloadService0A as Old
import com.codezyu.band.wire.FileDownloadService2C as New
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Instant

private suspend fun Session.oldFile(name:String, start:Int, end:Int, sleep:Boolean):ByteArray {
    val init=if(sleep) Old.FileDownloadInit.SleepFilesRequest(params,start,end)
        else Old.FileDownloadInit.RriFileRequest(params,start,end)
    val files=ask(init) as Old.FileDownloadInit.Response
    if(name !in files.fileNames) return byteArrayOf()
    val limits=ask(Old.FileParameters.Request(params,if(sleep) 1 else 4)) as Old.FileParameters.Response
    val meta=ask(Old.FileInfo.Request(params,name)) as Old.FileInfo.Response
    if(meta.fileLength>0) report(if(sleep)"正在接收睡眠记录…" else "正在接收压力记录…")
    val max=limits.maxBlockSize.toInt() and 0xffff
    if(max==0) throw BandError("手环未提供有效的文件分块大小")
    val buf=ByteArrayOutputStream()
    while(buf.size()<meta.fileLength){
        val count=minOf(meta.fileLength-buf.size(),max)
        val until=buf.size()+count
        val ack=ask(Old.RequestBlock.Request(params,name,buf.size(),count)) as Old.RequestBlock.Response
        if(!ack.isOk) throw BandError("手环文件尚不可用")
        var packet=0
        while(buf.size()<until){
            val block=receive(10,5) as Old.BlockResponse
            if(block.number!=packet++.toByte() || block.data.isNullOrEmptyBytes())
                throw BandError("手环文件传输不完整")
            buf.write(block.data)
        }
    }
    if(buf.size()!=meta.fileLength) throw BandError("手环记录长度不匹配")
    send(Old.FileDownloadCompleteRequest(params).serialize())
    return buf.toByteArray()
}
private fun ByteArray?.isNullOrEmptyBytes()=this==null || isEmpty()

private suspend fun Session.newFile(name:String,type:New.FileType,start:Int,end:Int,dict:Int=0):ByteArray{
    val init=ask(New.FileDownloadInit.Request(params,name,type,start,end,dict)) as New.FileDownloadInit.Response
    if(init.fileType!=type || init.fileName!=name) throw BandError("手环返回了其他文件")
    val id=init.fileId
    val buf=ByteArrayOutputStream()
    if(init.fileSize>0){
        report(if(type==New.FileType.RRI)"正在接收压力记录…" else "正在接收睡眠记录…")
        val info=ask(New.FileInfo.Request(params,id)) as New.FileInfo.Response
        if(info.fileId!=id || info.maxBlockSize<=0) throw BandError("手环文件参数异常")
        while(buf.size()<init.fileSize){
            val count=minOf(init.fileSize-buf.size(),info.maxBlockSize)
            val until=buf.size()+count
            send(New.RequestBlock(params,id,buf.size(),count,info.noEncrypt,dict).serialize())
            while(buf.size()<until){
                val b=receive(0x2c,5) as New.BlockResponse
                if(b.fileId!=id || b.data.isNullOrEmptyBytes()) throw BandError("手环文件传输中断")
                buf.write(b.data)
            }
        }
    }
    if(buf.size()!=init.fileSize) throw BandError("手环文件长度不符")
    send(New.FileDownloadCompleteRequest(params,id,1).serialize())
    return buf.toByteArray()
}

private suspend fun Session.syncTruSleep(batch:JSONObject, start:Int,end:Int) {
    if(hasExtension(143)) {
        val sequence=optional {
            newFile("sequence_data",New.FileType.SEQUENCE_DATA,start,end,700013)
        }
        if(sequence!=null && sequence.isNotEmpty()){
            val file=HuaweiSequenceDataFileParser.parseSequenceFileData(sequence)
            val data=JSONArray()
            val points=JSONArray()
            for (record in file?.sequenceDataList.orEmpty()){
                val summary=HuaweiTrueSleepSequenceDataParser().parseData(file,record) ?: continue
                HuaweiTrueSleepSequenceDataParser.correctSummary(summary)
                val time=HuaweiTrueSleepSequenceDataParser.getTime(summary.fallAsleepTime,summary.bedTime,
                    summary.validData,hasExtension(199))
                val wake=summary.wakeupTime.takeIf { it>0 } ?: record.endTime.toLong()
                if(wake>0 && summary.avgHrv>0) points.put(JSONArray().put(wake).put("hrv").put(summary.avgHrv))
                if(wake>0 && summary.sleepScore in 1..100) points.put(JSONArray().put(wake).put("score").put(summary.sleepScore))
                val details=record.details ?: continue
                if(time>0 && details.isNotEmpty()) data.put(JSONArray().put(time).put(GB.hexdump(details)))
            }
            if(data.length()>0){
                batch.put("sequences",data)
                for(i in 0 until points.length()) batch.getJSONArray("points").put(points.get(i))
                return
            }
        }
    }
    val name="sleep_state.bin"
    val bytes=if(sleepFileV2) newFile(name,New.FileType.SLEEP_STATE,start,end) else oldFile(name,start,end,true)
    if(bytes.isNotEmpty()) batch.put("status",GB.hexdump(bytes))
}

private suspend fun Session.syncStress(points:JSONArray,start:Int,end:Int):String? {
    val name="rrisqi_data.bin"
    val bytes=if(stressFileV2) newFile(name,New.FileType.RRI,start,end) else oldFile(name,start,end,false)
    if (bytes.isEmpty()) return null
    val records=HuaweiStressParser.parseRri(bytes)?.stressData.orEmpty()
    for(row in records){
        if (row.score.toInt() in 1..100) points.put(JSONArray().put(row.startTime/1000).put("stress").put(row.score.toInt()))
    }
    return records.filter { it.score.toInt() in 1..100 && it.features?.size==12 }
        .maxByOrNull { it.endTime }?.let(HuaweiStressParser::stressDataToJsonStr)
}

private suspend fun Session.pages(sleep:Boolean,start:Int,end:Int):JSONArray {
    val countCmd=if(sleep) FitnessData.MessageCount.sleepId else FitnessData.MessageCount.stepId
    val pageCmd=if(sleep) FitnessData.MessageData.sleepId else FitnessData.MessageData.stepId
    val count=(ask(FitnessData.MessageCount.Request(params,countCmd,start,end),18000) as FitnessData.MessageCount.Response).count.toInt()
    val name=if(sleep) "睡眠" else "活动与心率"
    val rows=JSONArray()
    for(i in 0 until count){
        report("$name · ${i+1} / $count")
        val page=ask(FitnessData.MessageData.Request(params,pageCmd,i.toShort()))
        if(sleep){
            val reply=page as FitnessData.MessageData.SleepResponse
            if(reply.number.toInt()!=i) throw BandError("睡眠页序号不符")
            for(r in reply.containers) rows.put(JSONArray().put(r.type.toInt() and 255).put(GB.hexdump(r.timestamp)))
        } else {
            val reply=page as FitnessData.MessageData.StepResponse
            if(reply.number.toInt()!=i) throw BandError("活动页序号不符")
            for(r in reply.containers){
                if(r.data.isEmpty()) continue
                rows.put(JSONArray().put(reply.timestamp.toLong()+60L*(r.timestampOffset.toInt() and 255)).put(GB.hexdump(r.data)))
            }
        }
    }
    return rows
}

private suspend fun Session.todayTotals(points:JSONArray):Boolean {
    val sums=ask(FitnessData.FitnessTotals.Request(params)) as FitnessData.FitnessTotals.Response
    // A sync can straddle midnight. The counter belongs to the day of this reply.
    val at=Instant.now().epochSecond
    val groups=sums.tlv.getObject(0x81).getObjects(0x83)
    fun add(tag:Int,key:String,value:Int):Boolean {
        if(value<0 || groups.none { it.contains(tag) }) return false
        points.put(JSONArray().put(at).put(key).put(value))
        return true
    }
    val steps=add(5,"total_steps",sums.totalSteps)
    add(6,"total_energy",sums.totalCalories)
    add(7,"total_distance",sums.totalDistance)
    return steps
}

internal data class HealthRead(
    val batch:JSONObject, val activityAt:Long?, val complete:Boolean, val checks:HealthChecks,
    val missing:List<String>, val calibration:String?, val checkedSleep:Boolean
)

internal data class SyncReport(val missing:List<String>, val checkedSleep:Boolean, val changedStages:Int) {
    val sleepIncomplete get()="睡眠" in missing || "科学睡眠" in missing
    val description get()=when {
        missing.isNotEmpty() -> "部分完成，未读取${missing.joinToString("、")}"
        changedStages>0 -> "同步完成 · 睡眠记录已更新"
        checkedSleep -> "同步完成 · 睡眠无变化"
        else -> "活动与心率已同步 · 睡眠沿用近期记录"
    }
}

internal class HealthReadFailure(message:String):BandError(message)

/**
 * Keep successful streams in memory until the entire read has finished. Only the read side
 * of an existing pairing may reconnect here. An incomplete page never enters the batch.
 */
internal suspend fun Session.fetchHealth(
    store:HealthStore,
    recheckSleep:Boolean=false,
    reconnect:(suspend ()->Session)?=null,
):SyncReport {
    val end=Instant.now().epochSecond.toInt()
    val checks=store.checks
    val from=syncWindows(end,store.syncHeads(end),store.lastActivityCheck,store.lastSync,checks,recheckSleep)
    val read=readHealth(from,end,checks,reconnect)
    val changes=store.publish(read)
    return SyncReport(read.missing,read.checkedSleep,changes)
}

internal suspend fun Session.readHealth(
    from:SyncWindows, end:Int, previous:HealthChecks=HealthChecks(), reconnect:(suspend ()->Session)?=null,
):HealthRead{
    val points=JSONArray()
    val batch=JSONObject().put("points",points)
    val finished=mutableSetOf<String>()
    val missing=linkedMapOf<String,String>()
    val activity="活动与心率"
    val sleep="睡眠"
    val file="科学睡眠"
    val totals="今日汇总"
    var hasTotals=false
    var calibration:String?=null
    val fileEnabled=supports(7,0x16) || hasExtension(143)
    val checkedSleep=from.sleep!=null || (fileEnabled && from.sleepFile!=null)
    var session=this
    var recoveryFailure:String?=null
    fun hasSleep()=sleep in finished || file in finished || from.sleep==null || (fileEnabled && from.sleepFile==null)
    fun hasStreams()=activity in finished || sleep in finished || file in finished || hasTotals

    suspend fun read(first:Boolean) {
        suspend fun part(name:String,block:suspend Session.()->Unit) {
            if(name in finished) return
            if(name==activity || name==totals) session.report("正在同步$name")
            try {
                session.block()
                finished.add(name)
                missing.remove(name)
            } catch(e:BandError) {
                missing[name]=e.message ?: "读取失败"
                // A dead retained link otherwise incurs a separate full timeout for every stream.
                if(first && reconnect!=null && e is ResponseTimeout && name==activity) throw e
            } catch(e:HuaweiPacket.ParseException) {
                missing[name]="回复格式异常"
            } catch(e:java.io.IOException) {
                missing[name]="蓝牙传输中断"
                throw e
            }
        }
        part(activity){ batch.put("minutes",pages(false,from.activity,end)) }
        part(totals){
            hasTotals=todayTotals(points)
            if(!hasTotals) missing["今日累计步数"]="未返回累计步数"
        }
        if(from.sleep!=null) part(sleep){ batch.put("legacy",pages(true,from.sleep,end)) }
        if(fileEnabled && from.sleepFile!=null)
            part(file){ syncTruSleep(batch,from.sleepFile,end) }
        if(session.supports(0x20,9) && from.stress!=null)
            part("压力"){ calibration=syncStress(points,from.stress,end) }
    }
    for(attempt in 0..1){
        var interrupted=false
        try { read(attempt==0) } catch(_:java.io.IOException){ interrupted=true }
        if(attempt!=0 || reconnect==null || (!interrupted && activity in finished && hasSleep())) break
        session.report("健康记录读取中断，正在重新连接手环…")
        try { session=reconnect() }
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){ recoveryFailure="重新连接未成功"; break }
    }
    if(!hasStreams()){
        val reason=recoveryFailure ?: missing.entries.firstOrNull()?.let { "${it.key} · ${it.value}" } ?: "未收到记录"
        throw HealthReadFailure("同步未完成，$reason。已保留本机记录，请靠近手环后重试。")
    }
    if(activity !in finished) missing.putIfAbsent(activity,"未完成")
    if(!hasSleep()) missing.putIfAbsent(sleep,"未完成")
    fun checked(name:String,prior:Long)=when(name) {
        in finished -> end*1000L
        in missing -> 0L
        else -> prior
    }
    return HealthRead(batch,if(activity in finished) end*1000L else null,activity in finished && hasSleep(),
        HealthChecks(checked(sleep,previous.sleep),checked(file,previous.sleepFile),checked("压力",previous.stress)),
        missing.keys.toList(),calibration,checkedSleep)
}
