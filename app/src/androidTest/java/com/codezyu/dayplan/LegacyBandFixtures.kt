package com.codezyu.dayplan

import android.database.Cursor
import java.time.LocalDate
import java.time.ZoneId

/** Build a pre-0.8.0 cache from the old contract in upgrade tests, never in the installed app. */
internal object SummaryFixture {
    fun decode(c: Cursor, expected: LocalDate): BandDay? {
        if (!c.moveToFirst() || c.getString(c.getColumnIndexOrThrow("date")) != expected.toString())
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

internal const val TIMELINE = "com.codezyu.band.health.TIMELINE"

private fun Cursor.samples(): Sequence<BandSample> {
    val t = getColumnIndexOrThrow("t")
    val metric = getColumnIndexOrThrow("metric")
    val value = getColumnIndexOrThrow("v")
    val source = getColumnIndexOrThrow("source")
    val phase = getColumnIndexOrThrow("phase")
    val size = count
    return sequence {
        repeat(size) {
            check(moveToNext() && !isNull(t) && !isNull(metric) && !isNull(value))
            yield(
                BandSample(
                    getLong(t),
                    getString(metric),
                    getLong(value),
                    if (isNull(source)) null else getInt(source),
                    if (isNull(phase)) null else getInt(phase),
                )
            )
        }
    }
}

/** Only authorization, an explicit refresh or a callback from Band can call the remote reader. */
internal class BandTimeline(private val store: Store, private val query: (Long, Long) -> Cursor?) {
    private var failed = false
    private var memo: Pair<Pair<LocalDate, ZoneId>, BandResult>? = null

    fun clear() {
        store.clearBandTimeline()
        failed = false
        memo = null
    }

    fun sync(full: Boolean, now: Long = System.currentTimeMillis()): Boolean {
        if (!store.bandTimelineGranted) return false
        val previous = store.bandStamp()
        // Band can repair the last seven days on a later sync. Include the preceding night.
        val start =
            if (full || previous == null || previous.readAtMs > now) 0L
            else (previous.readAtMs / 1000 - 8L * 86400).coerceAtLeast(0L)
        val end = now / 1000 + 1L
        memo = null
        return try {
            checkNotNull(query(start, end)).use { c ->
                val info = c.extras
                check(info.getBoolean(TIMELINE))
                store.replaceBand(
                    start,
                    end,
                    c.samples(),
                    now,
                    info.getLong("last_sync_ms").takeIf { it > 0 },
                    info.getLong("last_activity_check_ms").takeIf { it > 0 },
                )
            }
            failed = false
            true
        } catch (_: SecurityException) {
            clear()
            false
        } catch (_: RuntimeException) {
            // A missing cursor or interrupted window must not replace the last committed batch.
            failed = true
            false
        }
    }

    fun read(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): BandResult {
        val key = date to zone
        memo
            ?.takeIf { it.first == key }
            ?.let {
                return it.second
            }
        val stamp = store.bandStamp()
        val local = BandLocal(stamp?.readAtMs, stamp?.count ?: 0L, stamp?.activityCheckMs, failed)
        var hours = emptyMap<Int, String>()
        val days =
            if (stamp == null) emptyList()
            else {
                val first = date.minusDays(BAND_HISTORY_DAYS + 1).atStartOfDay(zone).toEpochSecond()
                val end = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
                val rows = store.bandSamples(first, end)
                hours = intervalFacts(rows, date.atStartOfDay(zone).toEpochSecond())
                bandHistory(date, zone, rows, stamp)
            }
        return BandResult(BandAccess.CONNECTED, days, local, hours).also { memo = key to it }
    }
}
