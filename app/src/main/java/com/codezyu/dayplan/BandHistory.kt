package com.codezyu.dayplan

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.PriorityQueue

/**
 * Rebuild the analysis window from local samples in ascending timestamp order. The extra day before
 * this window supplies sleep and pulse readings from the first night's evening.
 */
internal fun bandHistory(
    date: LocalDate,
    zone: ZoneId,
    rows: List<BandSample>,
    stamp: BandStamp,
): List<BandDay> {
    val sleep =
        sleepBlocks(rows).groupBy { Instant.ofEpochSecond(it.end).atZone(zone).toLocalDate() }
    val synced = stamp.lastSyncMs?.takeIf { it > 0 }
    var limit = rows.firstAtOrAfter(date.plusDays(1).atStartOfDay(zone).toEpochSecond())
    return (0L..BAND_HISTORY_DAYS).map { age ->
        val day = date.minusDays(age)
        val from = rows.firstAtOrAfter(day.atStartOfDay(zone).toEpochSecond())
        val sessions = sleep[day].orEmpty()
        val main = sessions.filterNot { it.nap }.maxByOrNull { it.recorded }
        val naps = sessions.filter { it.nap }

        var steps: Long? = null
        var totalSteps: Long? = null
        var calories: Long? = null
        var lastStep: Long? = null
        var activityAt: Long? = null
        var pulse: BandSample? = null
        val active = SampleMean()
        val rest = SampleMean()
        val stress = SampleMean()
        val hrv = SampleMean()
        val oxygen = SampleMean()
        for (index in from until limit) {
            val sample = rows[index]
            when (sample.metric) {
                "steps" -> {
                    steps = (steps ?: 0L) + sample.value
                    if (sample.value > 0) lastStep = sample.t
                    activityAt = sample.t
                }
                "total_steps" -> totalSteps = sample.value
                // Only the minute series has a verified scale (cal). The units of
                // total_energy are unknown. Convert once after summing the full day.
                "energy" -> {
                    calories = (calories ?: 0L) + sample.value
                    activityAt = sample.t
                }
                "distance" -> activityAt = sample.t
                "active" -> active.add(sample.value)
                "hr" -> if (sample.value in 1L..254L) pulse = sample
                "rest" -> rest.add(sample.value)
                "stress" -> stress.add(sample.value)
                "hrv" -> hrv.add(sample.value)
                "spo2" -> oxygen.add(sample.value)
            }
        }
        limit = from
        BandDay(
            date = day,
            sleepStart = main?.start?.times(1000),
            sleepEnd = main?.end?.times(1000),
            sleepMinutes = main?.minutesAsleep(),
            steps = listOfNotNull(steps, totalSteps).maxOrNull()?.toInt(),
            activeMinutes = active.value,
            lastSync = synced,
            restingHr = rest.value,
            nightHr = main?.meanPulse(rows),
            stress = stress.value,
            hrv = hrv.value,
            spo2 = oxygen.value,
            deepMinutes = main?.phaseMinutes(3),
            lightMinutes = main?.phaseMinutes(1),
            remMinutes = main?.phaseMinutes(2),
            awakeMinutes = main?.phaseMinutes(AWAKE),
            napMinutes = if (naps.isEmpty()) null else (naps.sumOf { it.recorded } / 60).toInt(),
            energyKcal = calories?.div(1000)?.toInt(),
            latestHr = pulse?.value?.toInt(),
            latestHrMs = pulse?.t?.times(1000),
            lastStepMs = lastStep?.times(1000),
            activitySampleMs = activityAt?.times(1000),
            timedAccess = true,
        )
    }
}

// Several metrics can have exactly the same timestamp, including at midnight.
private fun List<BandSample>.firstAtOrAfter(time: Long): Int {
    var low = 0
    var high = size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (this[mid].t < time) low = mid + 1 else high = mid
    }
    return low
}

private class SampleMean {
    private var sum = 0L
    private var count = 0

    fun add(value: Long) {
        sum += value
        count++
    }

    val value: Int?
        get() = if (count == 0) null else ((sum + count / 2) / count).toInt()
}

private const val UNSPECIFIED = 0
private const val AWAKE = 4
private const val NAP = 5
private const val MAX_SLEEP_GAP = 90 * 60L

private class SleepBlock(val start: Long, val nap: Boolean) {
    var end = start
        private set

    private val seconds = LongArray(6)
    val recorded: Long
        get() = seconds.sum() - seconds[AWAKE]

    fun append(from: Long, to: Long, phase: Int) {
        seconds[phase] += to - from
        end = to
    }

    fun minutesAsleep() = if (seconds[UNSPECIFIED] > 0) null else (recorded / 60).toInt()

    fun phaseMinutes(phase: Int) = seconds[phase].takeIf { it > 0 }?.div(60)?.toInt()

    fun meanPulse(rows: List<BandSample>): Int? {
        val mean = SampleMean()
        for (index in rows.firstAtOrAfter(start) until rows.firstAtOrAfter(end)) {
            val sample = rows[index]
            if (sample.metric == "hr") mean.add(sample.value)
        }
        return mean.value
    }
}

/** Resolve simultaneous stage sources at interval boundaries. No per-second expansion. */
private fun sleepBlocks(rows: List<BandSample>): List<SleepBlock> {
    val blocks = mutableListOf<SleepBlock>()
    val active =
        PriorityQueue(compareByDescending<BandSample> { it.source }.thenByDescending { it.t })
    var at = 0L
    fun advance(to: Long) {
        while (at < to && active.isNotEmpty()) {
            val stage = active.element()
            if (stage.value <= at) {
                active.remove()
                continue
            }
            val phase = requireNotNull(stage.phase)
            val nap = phase == NAP
            val block =
                blocks.lastOrNull()?.takeIf { it.nap == nap && at - it.end <= MAX_SLEEP_GAP }
                    ?: SleepBlock(at, nap).also { blocks.add(it) }
            val stop = minOf(to, stage.value)
            block.append(at, stop, phase)
            at = stop
        }
        // A gap may join two pieces of one night but adds no observed minutes.
        at = to
    }
    for (row in rows) {
        if (
            row.metric != "stage" || row.value <= row.t || row.phase == null || row.phase !in 0..NAP
        )
            continue
        advance(row.t)
        active.add(row)
    }
    advance(Long.MAX_VALUE)
    return blocks
}
