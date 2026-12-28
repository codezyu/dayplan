package com.codezyu.dayplan

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import java.time.LocalDate

enum class BandAccess(val label: String) {
    MISSING("未安装 Band"),
    READY("等待授权"),
    CONNECTED("已授权"),
    UNAVAILABLE("暂时无法读取"),
}

data class BandResult(
    val access: BandAccess,
    val days: List<BandDay> = emptyList(),
    val local: BandLocal? = null,
    val hours: Map<Int, String> = emptyMap(),
) {
    val label
        get() =
            when {
                local?.failed == true -> "同步未完成"
                local?.readAtMs != null -> "本地分时记录"
                local != null -> "等待导入"
                access == BandAccess.CONNECTED -> "仅每日摘要"
                else -> access.label
            }
}

/** Band's read-only, user-granted provider. Never starts Bluetooth or asks Band to synchronize. */
class BandReader(private val context: Context, private val store: Store) {
    companion object {
        val uri: Uri = Uri.parse("content://com.codezyu.band.health/summary")

        fun request() =
            Intent()
                .setClassName("com.codezyu.band", "com.codezyu.band.data.GrantActivity")
                .putExtra(TIMELINE, true)

        fun decode(c: Cursor, expected: LocalDate): BandDay? {
            if (
                !c.moveToFirst() ||
                    c.getString(c.getColumnIndexOrThrow("date")) != expected.toString()
            )
                return null
            fun value(column: String): Long? {
                val i = c.getColumnIndexOrThrow(column)
                return if (c.isNull(i)) null else c.getLong(i)
            }
            // Band returns the original column set until the user confirms the additional scope.
            val timed = c.getColumnIndex("latest_hr_ms") >= 0
            return BandDay(
                expected,
                value("sleep_start_ms"),
                value("sleep_end_ms"),
                value("sleep_minutes")?.toInt(),
                value("steps")?.toInt(),
                value("active_minutes")?.toInt(),
                value("last_sync_ms"),
                restingHr = value("resting_hr_bpm")?.toInt(),
                nightHr = value("sleep_avg_hr_bpm")?.toInt(),
                stress = value("stress_avg")?.toInt(),
                hrv = value("hrv_avg_ms")?.toInt(),
                spo2 = value("spo2_avg_pct")?.toInt(),
                deepMinutes = value("deep_sleep_minutes")?.toInt(),
                lightMinutes = value("light_sleep_minutes")?.toInt(),
                remMinutes = value("rem_sleep_minutes")?.toInt(),
                awakeMinutes = value("awake_minutes")?.toInt(),
                napMinutes = value("nap_minutes")?.toInt(),
                energyKcal = value("active_energy_kcal")?.toInt(),
                latestHr = if (timed) value("latest_hr_bpm")?.toInt() else null,
                latestHrMs = if (timed) value("latest_hr_ms") else null,
                lastStepMs = if (timed) value("last_step_minute_ms") else null,
                activitySampleMs = if (timed) value("activity_sample_ms") else null,
                timedAccess = timed,
            )
        }
    }

    private val resolver = context.contentResolver
    private var previous: BandResult? = null

    private val timeline =
        BandTimeline(store) { from, until ->
            val args =
                Bundle().apply {
                    putBoolean(TIMELINE, true)
                    putLong("from_s", from)
                    putLong("until_s", until)
                }
            resolver.query(uri, null, args, null)
        }

    private fun hasPermission() =
        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    @Synchronized
    fun accept(result: Intent?): Boolean {
        if (result?.data != uri) return false
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            return false
        }
        previous = null
        if (result.getBooleanExtra(TIMELINE, false)) {
            store.bandTimelineGranted = true
            timeline.sync(full = true)
        } else if (store.bandTimelineGranted) timeline.clear()
        return true
    }

    @Synchronized
    fun disconnect(): Boolean {
        previous = null
        timeline.clear()
        return runCatching {
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            .isSuccess
    }

    @Synchronized
    internal fun sync(full: Boolean): Boolean {
        if (!store.bandTimelineGranted) return false
        if (!hasPermission()) {
            timeline.clear()
            return false
        }
        return timeline.sync(full)
    }

    @Synchronized
    internal fun revoke() {
        previous = null
        timeline.clear()
    }

    private fun query(day: LocalDate): BandDay? =
        resolver.query(uri, null, null, arrayOf(day.toString()), null)?.use { decode(it, day) }

    @Synchronized
    fun read(date: LocalDate): BandResult {
        val granted = hasPermission()
        if (store.bandTimelineGranted) {
            if (granted) return timeline.read(date)
            revoke()
        }
        if (!granted) {
            previous = null
            val installed = context.packageManager.resolveActivity(request(), 0) != null
            return BandResult(if (installed) BandAccess.READY else BandAccess.MISSING)
        }
        // Original summary grants stay limited to the scope approved on the phone.
        return try {
            // The provider returns its last successful sync for every requested date.
            // Always query today, but avoid 28 further Binder calls on unchanged checks.
            val today = query(date) ?: return BandResult(BandAccess.UNAVAILABLE)
            previous
                ?.takeIf { today.lastSync != null && it.days.firstOrNull() == today }
                ?.let {
                    return it
                }
            val history = (1L..BAND_HISTORY_DAYS).mapNotNull { query(date.minusDays(it)) }
            BandResult(BandAccess.CONNECTED, listOf(today) + history).also {
                previous = it.takeIf { history.size.toLong() == BAND_HISTORY_DAYS }
            }
        } catch (_: SecurityException) {
            previous = null
            BandResult(BandAccess.READY)
        } catch (_: RuntimeException) {
            BandResult(BandAccess.UNAVAILABLE)
        }
    }
}
