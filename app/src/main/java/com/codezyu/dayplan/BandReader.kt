package com.codezyu.dayplan

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import java.time.LocalDate

enum class BandAccess(val label: String) {
    MISSING("未安装 Band"),
    READY("等待授权"),
    CONNECTED("已授权"),
    UNAVAILABLE("暂时无法读取"),
}

data class BandResult(val access: BandAccess, val days: List<BandDay> = emptyList()) {
    fun insight(date: LocalDate, later: Int = 0, completed: Int = 0): Insight {
        val history =
            days
                .filter { it.date < date && it.date >= date.minusDays(7) }
                .mapNotNull { it.sleepMinutes }
        return Insight(
            days.firstOrNull { it.date == date },
            history.takeIf { it.size >= 3 }?.average()?.toInt(),
            history.size,
            later,
            completed,
        )
    }
}

/** Band's read-only, user-granted provider. Never starts Bluetooth or asks Band to synchronize. */
class BandReader(private val context: Context) {
    companion object {
        val uri: Uri = Uri.parse("content://com.codezyu.band.health/days")

        fun request() =
            Intent().setClassName("com.codezyu.band", "com.codezyu.band.data.GrantActivity")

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
            return BandDay(
                expected,
                value("sleep_start_ms"),
                value("sleep_end_ms"),
                value("sleep_minutes")?.toInt(),
                value("steps")?.toInt(),
                value("active_minutes")?.toInt(),
                value("last_sync_ms"),
            )
        }
    }

    private val resolver = context.contentResolver

    fun accept(result: Uri?): Boolean =
        result == uri &&
            runCatching {
                    resolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                .isSuccess

    fun disconnect() =
        runCatching {
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            .isSuccess

    fun read(date: LocalDate): BandResult {
        if (context.packageManager.resolveActivity(request(), 0) == null) {
            return BandResult(BandAccess.MISSING)
        }
        if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) {
            return BandResult(BandAccess.READY)
        }
        return try {
            val days =
                (0L..7L).mapNotNull { offset ->
                    val day = date.minusDays(offset)
                    resolver.query(uri, null, null, arrayOf(day.toString()), null)?.use {
                        decode(it, day)
                    }
                }
            if (days.none { it.date == date }) BandResult(BandAccess.UNAVAILABLE)
            else BandResult(BandAccess.CONNECTED, days)
        } catch (_: SecurityException) {
            BandResult(BandAccess.READY)
        } catch (_: RuntimeException) {
            BandResult(BandAccess.UNAVAILABLE)
        }
    }
}
