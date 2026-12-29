package com.codezyu.band.data

import android.content.Context
import android.net.Uri
import com.codezyu.band.ble.HealthChecks
import com.codezyu.band.ble.HealthRead
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.Instant

object BandCore {
    init { System.loadLibrary("bandcore") }
    @Synchronized external fun run(db: String, op: String, args: String): String
}

data class Point(val at: Long, val metric: String, val value: Int)
data class Phase(val start: Long, val end: Long, val kind: Int, val source: Int)
data class Night(val start: Long, val end: Long, val recorded: Int, val awake: Int,
                 val unspecified: Int, val nap: Boolean, val phases: List<Phase>) {
    val exactMinutes: Long? get() = if (unspecified == 0) recorded / 60L else null
    val gapSeconds get() = (end - start - recorded - awake).coerceAtLeast(0)
}
data class Day(val date: LocalDate, val start: Long, val metrics: Map<String,Int>,
               val nights: Int, val nap: Int)
data class Snapshot(val days: List<Day>, val sessions: List<Night>, val points: List<Point>) {
    val mainSleep get() = sessions.filterNot { it.nap }.maxByOrNull { it.recorded }
    val day get() = days.last()
    fun series(key: String, from: Long = day.start, until: Long = Long.MAX_VALUE) =
        points.filter { it.metric == key && it.at >= from && it.at < until }
    companion object {
        fun read(text: String): Snapshot {
            val root = JSONObject(text)
            val days = root.getJSONArray("days").objects { obj ->
                val start = obj.getLong("start")
                val values = obj.getJSONObject("metrics")
                Day(localDay(start), start, values.keys().asSequence().associateWith(values::getInt),
                    obj.getInt("nights"), obj.getInt("nap"))
            }
            val nights = root.getJSONArray("sessions").objects { s ->
                Night(s.getLong("start"),s.getLong("end"),s.getInt("recorded"),s.getInt("awake"),
                    s.getInt("unspecified"),s.getBoolean("nap"),
                    s.getJSONArray("phases").arrays { Phase(it.getLong(0),it.getLong(1),it.getInt(2),it.getInt(3)) })
            }
            val points = root.getJSONArray("points").arrays { Point(it.getLong(0),it.getString(1),it.getInt(2)) }
            return Snapshot(days,nights,points)
        }
    }
}

private fun <T> JSONArray.objects(block:(JSONObject)->T) = List(length()) { block(getJSONObject(it)) }
private fun <T> JSONArray.arrays(block:(JSONArray)->T) = List(length()) { block(getJSONArray(it)) }
fun localDay(epoch: Long): LocalDate = Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault()).toLocalDate()
fun LocalDate.start(): Long = atStartOfDay(ZoneId.systemDefault()).toEpochSecond()

/** Completed streams from one BLE sync share one SQLite transaction. */
class HealthStore(private val app: Context) {
    val file = File(app.noBackupFilesDir, "band.db").absolutePath
    private val history = app.getSharedPreferences("history",Context.MODE_PRIVATE)
    var calibration:String?
        get() = history.getString("stress-calibration",null)
        set(v) { history.edit().putString("stress-calibration",v).apply() }
    val lastSync: Long
        get() = history.getLong("lastSync",0)

    // The old activityCheck could describe a database with partially published pages.
    val lastActivityCheck: Long
        get() = history.getLong("activityBatchCheck",0)
    internal val checks get()=HealthChecks(history.getLong("sleepChecked",0),
        history.getLong("fileChecked",0),history.getLong("stressChecked",0))

    internal fun resetChecks() {
        history.edit().remove("sleepChecked").remove("fileChecked").remove("stressChecked").apply()
    }
    val lastChange:Long
        get()=history.getLong("lastChange",lastSync)

    fun rememberHistory(sync:Long?,checked:Long?,changed:Long){
        check(history.edit()
            .putLong("lastSync",maxOf(sync?:0,lastSync))
            .putLong("activityBatchCheck",maxOf(checked?:0,lastActivityCheck))
            .putLong("lastChange",maxOf(changed,lastChange)).commit())
    }

    fun syncHeads(end:Int) = JSONObject(BandCore.run(file,"sync_heads",end.toString()))

    fun ingest(batch: JSONObject) {
        BandCore.run(file, "ingest", batch.toString())
    }

    internal fun publish(read:HealthRead):Int {
        val changes=synchronized(BandCore) {
            val saved=JSONObject(BandCore.run(file,"ingest",read.batch.toString()))
            history.edit().apply {
                putLong("lastChange",System.currentTimeMillis())
                read.activityAt?.let { putLong("activityBatchCheck",it) }
                read.calibration?.let { putString("stress-calibration",it) }
                putLong("sleepChecked",read.checks.sleep)
                putLong("fileChecked",read.checks.sleepFile)
                putLong("stressChecked",read.checks.stress)
                if(read.complete) putLong("lastSync",System.currentTimeMillis())
            }.apply()
            saved.getInt("stages")
        }
        (app.applicationContext as? com.codezyu.band.BandHost)?.onBandHealthChanged()
        return changes
    }

    fun load(day: LocalDate, count: Int = 30): Snapshot {
        // Generate actual local-day boundaries including offset changes.
        val bounds = JSONArray()
        for (offset in count-1 downTo -1) bounds.put(day.minusDays(offset.toLong()).start())
        return Snapshot.read(BandCore.run(file, "dashboard",bounds.toString()))
    }

    fun export(destination: Uri, format: String) {
        val tmp=File.createTempFile("records-", ".tmp",app.cacheDir)
        try {
            BandCore.run(file,format,tmp.path)
            requireNotNull(app.contentResolver.openOutputStream(destination,"wt")).use { output ->
                tmp.inputStream().use { it.copyTo(output) }
            }
        } finally { tmp.delete() }
    }

    fun restore(source: Uri) {
        val tmp=File.createTempFile("restore-", ".db",app.cacheDir)
        try {
            requireNotNull(app.contentResolver.openInputStream(source)).use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            synchronized(BandCore) {
                BandCore.run(file,"restore",tmp.path)
                resetChecks()
                history.edit().remove("lastSync").remove("activityBatchCheck").putLong("lastChange",System.currentTimeMillis()).apply()
            }
            (app.applicationContext as? com.codezyu.band.BandHost)?.onBandHealthChanged()
        } finally { tmp.delete() }
    }
}
