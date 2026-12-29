package com.codezyu.band

import android.content.Context
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.codezyu.band.ble.AlarmSlot
import com.codezyu.band.ble.Face
import com.codezyu.band.ble.Setting
import com.codezyu.band.ble.SettingValue
import com.codezyu.band.ble.isControlDenial
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime

/** One phone-local queue for this pairing. Only a confirmed write changes the saved device values. */
sealed class DeviceEdit(val label:String) {
    data class Write(val key:Setting,val value:SettingValue):DeviceEdit(key.label)
    data object ReadAlarms:DeviceEdit("读取闹钟")
    data class Alarm(val before:AlarmSlot?,val after:AlarmSlot?):DeviceEdit("更新闹钟")
    data object ReadFaces:DeviceEdit("读取表盘")
    data class ChangeFace(val face:Face,val delete:Boolean):DeviceEdit(if(delete)"删除表盘" else "切换表盘")
    data class Install(val uri:String,val goalKcal:Int?=null):DeviceEdit("安装表盘")

    private fun AlarmSlot.fields()=JSONArray().put(id).put(time.toString()).put(repeat).put(name).put(enabled)
    fun fields():JSONArray = when(this) {
        is Write -> JSONArray().put("set").put(key.name).put(value.encode())
        ReadAlarms -> JSONArray().put("alarms")
        is Alarm -> JSONArray().put("alarm").put(before?.fields() ?: JSONObject.NULL).put(after?.fields() ?: JSONObject.NULL)
        ReadFaces -> JSONArray().put("faces")
        is ChangeFace -> JSONArray().put("face").put(face.name).put(face.version).put(face.current).put(face.factory).put(delete).put(face.title.orEmpty())
        is Install -> JSONArray().put("install").put(uri).put(goalKcal ?: JSONObject.NULL)
    }

    companion object {
        private fun JSONArray.slot()=AlarmSlot(getInt(0),LocalTime.parse(getString(1)),getInt(2),getString(3),getBoolean(4))
        fun read(row:JSONArray):DeviceEdit = when(row.getString(0)) {
            "set" -> Write(Setting.valueOf(row.getString(1)),SettingValue.parse(row.getString(2)))
            "alarms" -> ReadAlarms
            "alarm" -> Alarm(row.optJSONArray(1)?.slot(),row.optJSONArray(2)?.slot())
            "faces" -> ReadFaces
            "face" -> ChangeFace(Face(row.getString(1),row.getString(2),row.getBoolean(3),row.getBoolean(4),
                row.optString(6).ifBlank { null }),row.getBoolean(5))
            "install" -> Install(row.getString(1),row.optInt(2,0).takeIf { it>0 })
            else -> error("无法识别手环操作")
        }
    }
}

data class DeviceEdits(
    val pending:List<DeviceEdit> = emptyList(),
    val running:Boolean=false,
    val failures:Map<String,String> = emptyMap()
) {
    private fun group(name:String)=when {
        name.endsWith("表盘") -> "表盘"
        name.endsWith("闹钟") -> "闹钟"
        else -> name
    }
    private fun clearFor(edit:DeviceEdit)=failures.filterKeys { group(it)!=group(edit.label) }
    internal fun checked(alarms:Boolean,faces:Boolean) = copy(failures=failures.filterNot { (name,reason) ->
        reason.isControlDenial() && when(group(name)){
            "闹钟" -> alarms
            "表盘" -> faces
            else -> false
        }
    })
    val active get()=pending.firstOrNull().takeIf { running }
    val alarmsBusy get()=pending.any { it is DeviceEdit.Alarm || it==DeviceEdit.ReadAlarms }
    val facesBusy get()=pending.any { it is DeviceEdit.ChangeFace || it is DeviceEdit.Install || it==DeviceEdit.ReadFaces }
    fun latest(key:Setting)=pending.filterIsInstance<DeviceEdit.Write>().lastOrNull { it.key==key }
    fun enqueue(edit:DeviceEdit):DeviceEdits {
        // Preserve the head that is already being sent. Only replace unsent changes of the same setting.
        val kept=if(edit is DeviceEdit.Write) pending.filterIndexed { i,item ->
            (running && i==0) || item !is DeviceEdit.Write || item.key!=edit.key
        } else pending
        val next=if(edit is DeviceEdit.Write && running && active==edit) kept else kept+edit
        return copy(pending=next,failures=clearFor(edit))
    }
    fun finished(error:String?):DeviceEdits {
        val head=pending.first()
        val tail=pending.drop(1)
        val errors=if(error!=null && tail.none { group(it.label)==group(head.label) }) clearFor(head)+(head.label to error)
                   else clearFor(head)
        return DeviceEdits(tail,false,errors)
    }
    // A stopped worker can repeat a read or an absolute setting. If an alarm or face
    // change was already sent, its result must be checked on the band before repeating it.
    val needsReceipt get() = active is DeviceEdit.Alarm || active is DeviceEdit.Install ||
        active is DeviceEdit.ChangeFace

    fun recovered():DeviceEdits {
        if(needsReceipt) return finished("操作中断，请重新读取手环确认")
        val inFlight=active
        if(inFlight is DeviceEdit.Write && pending.drop(1).any { it is DeviceEdit.Write && it.key==inFlight.key })
            return finished(null)
        return copy(running=false)
    }

    fun encode():String {
        val list=JSONArray()
        pending.forEach { list.put(it.fields()) }
        return JSONObject().put("pending",list).put("running",running)
            .put("failures",JSONObject(failures)).toString()
    }
    companion object {
        fun decode(encoded:String?):DeviceEdits {
            if(encoded==null) return DeviceEdits()
            val json=JSONObject(encoded)
            val list=json.getJSONArray("pending")
            val errors=json.getJSONObject("failures")
            return DeviceEdits(List(list.length()){DeviceEdit.read(list.getJSONArray(it))},
                running=json.optBoolean("running"),failures=errors.keys().asSequence().associateWith(errors::getString)).recovered()
        }
    }
}

class DeviceEditWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params) {
    override suspend fun doWork():Result {
        (applicationContext as BandHost).wrist.applyPending()
        return Result.success()
    }

    companion object {
        fun schedule(context:Context){
            val request=OneTimeWorkRequestBuilder<DeviceEditWorker>().apply {
                if(Build.VERSION.SDK_INT>=31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }.build()
            // A write can arrive as the preceding worker is exiting. Do not discard this wakeup.
            WorkManager.getInstance(context).enqueueUniqueWork("band-device-edits",
                ExistingWorkPolicy.APPEND_OR_REPLACE,request)
        }
    }
}
