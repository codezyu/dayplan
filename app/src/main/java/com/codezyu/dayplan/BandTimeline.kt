package com.codezyu.dayplan

import android.database.Cursor
import java.time.LocalDate
import java.time.ZoneId

/** One authorized stream of measurement points and sleep intervals, never a per-day copy. */
internal const val TIMELINE = "com.codezyu.band.health.TIMELINE"

data class BandLocal(
    val readAtMs: Long?,
    val count: Long,
    val activityCheckMs: Long?,
    val failed: Boolean,
)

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
