package com.codezyu.dayplan

import com.codezyu.band.data.HealthStore
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

enum class BandAccess(val label: String) {
    MISSING("尚未配对"),
    READY("已有历史记录"),
    CONNECTED("已配对"),
    UNAVAILABLE("暂时无法读取"),
}

data class BandResult(
    val access: BandAccess,
    val days: List<BandDay> = emptyList(),
    val local: BandLocal? = null,
    val hours: Map<Int, String> = emptyMap(),
) {
    val label
        get() = if (local?.failed == true) "上次读取未完成" else access.label
}

/** Both the watch screens and the planner use the same database. No provider or second writer. */
internal class BandReader(
    private val legacy: Store,
    private val health: HealthStore,
    private val paired: () -> Boolean,
) {
    private var memo: Pair<Pair<LocalDate, ZoneId>, BandResult>? = null
    private var adopted = false

    @Synchronized
    fun invalidate() {
        memo = null
    }

    @Synchronized
    fun adoptCache() {
        if (adopted) return
        val stamp = legacy.bandStamp()
        if (stamp != null) {
            health.adoptCache(legacy, stamp)
            legacy.clearBandTimeline()
        }
        adopted = true
    }

    @Synchronized
    fun read(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): BandResult {
        val key = date to zone
        val linked = paired()
        memo
            ?.takeIf { it.first == key && (it.second.access == BandAccess.CONNECTED) == linked }
            ?.let {
                return it.second
            }
        return try {
            adoptCache()
            val snapshot = if (File(health.file).exists()) health.historyFor(date, zone) else null
            if (snapshot == null)
                    BandResult(if (linked) BandAccess.CONNECTED else BandAccess.MISSING)
                else {
                    val (stamp, rows) = snapshot
                    val today = date.atStartOfDay(zone).toEpochSecond()
                    BandResult(
                        if (linked) BandAccess.CONNECTED else BandAccess.READY,
                        bandHistory(date, zone, rows, stamp),
                        BandLocal(
                            stamp.readAtMs.takeIf { it > 0 },
                            stamp.count,
                            stamp.activityCheckMs,
                            false,
                        ),
                        intervalFacts(rows, today),
                    )
                }
                .also { memo = key to it }
        } catch (_: Exception) {
            // Do not cache an incomplete read. The next refresh can retry from the original.
            BandResult(BandAccess.UNAVAILABLE)
        }
    }
}
