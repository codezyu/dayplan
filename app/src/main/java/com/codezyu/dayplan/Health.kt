package com.codezyu.dayplan

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** One authorized summary row. Unavailable measurements stay null. */
data class BandDay(
    val date: LocalDate,
    val sleepStart: Long? = null,
    val sleepEnd: Long? = null,
    val sleepMinutes: Int? = null,
    val steps: Int? = null,
    val activeMinutes: Int? = null,
    val lastSync: Long? = null,
    val restingHr: Int? = null,
    val nightHr: Int? = null,
    val stress: Int? = null,
    val hrv: Int? = null,
    val spo2: Int? = null,
    val deepMinutes: Int? = null,
    val lightMinutes: Int? = null,
    val remMinutes: Int? = null,
    val awakeMinutes: Int? = null,
    val napMinutes: Int? = null,
    val energyKcal: Int? = null,
    val latestHr: Int? = null,
    val latestHrMs: Long? = null,
    val lastStepMs: Long? = null,
    val activitySampleMs: Long? = null,
    val timedAccess: Boolean = false,
)

enum class Status(val title: String) {
    UNKNOWN("暂时无法估计"),
    USUAL("与平常接近"),
    WATCH("一类数据有变化"),
    EASE("建议放缓节奏"),
}

enum class Signal(val text: String) {
    SHORT_SLEEP("主睡眠比平时短"),
    AWAKE("睡眠中清醒时间偏长"),
    RESTING_HR("静息心率偏高"),
    NIGHT_HR("睡眠心率偏高"),
    HRV("HRV 偏低"),
    STRESS("压力记录偏高"),
    STEPS("今天步数较多"),
    ACTIVE_MINUTES("活动时间较长"),
    ENERGY_KCAL("活动消耗较多"),
}

data class Insight(
    val today: BandDay? = null,
    val baselineMinutes: Int? = null,
    val baselineCount: Int = 0,
    val laterBreaks: Int = 0,
    val completedBreaks: Int = 0,
    val status: Status = Status.UNKNOWN,
    val signals: List<Signal> = emptyList(),
    val delta: Int? = null,
    val regulation: BodyPolicy? = null,
) {
    val description: String
        get() =
            when {
                signals.isNotEmpty() ->
                    signals.joinToString("，") { signal ->
                        if (signal == Signal.SHORT_SLEEP && delta != null)
                            "主睡眠比近期中位数少 ${(-delta).duration()}"
                        else signal.text
                    }
                status == Status.USUAL -> "与过去 7 天相比，暂未发现需要放缓的变化"
                today == null -> "按固定作息安排，无需填报"
                today.sleepMinutes == null && today.sleepStart != null -> "只有睡眠区间，暂时缺少可比较的记录"
                else -> "正在积累记录，每项至少需 3 天历史数据"
            }
}

private fun BandDay.localMetrics() =
    JSONObject().apply {
        put("sleepMinutes", sleepMinutes)
        put("awakeMinutes", awakeMinutes)
        put("restingHr", restingHr)
        put("nightHr", nightHr)
        put("stress", stress)
        put("hrv", hrv)
        put("steps", steps)
        put("activeMinutes", activeMinutes)
        put("energyKcal", energyKcal)
    }

/** Date selection is local to the phone. No raw health records enter GoDecision. */
class DailyEstimator(private val run: (String) -> String = NativePlan::generate) {
    fun estimate(readings: BandResult, date: LocalDate, later: Int = 0, done: Int = 0): Insight {
        val days = readings.days.associateBy { it.date }
        val today = days[date] ?: return Insight(laterBreaks = later, completedBreaks = done)
        val prior = JSONArray()
        for (n in 1L..7L) days[date.minusDays(n)]?.let { prior.put(it.localMetrics()) }
        val request =
            JSONObject()
                .put("op", "estimate")
                .put("today", today.localMetrics())
                .put("history", prior)
        val answer = JSONObject(run(request.toString()))
        val flags = answer.getJSONArray("signals")
        return Insight(
            today = today,
            baselineMinutes =
                if (answer.isNull("sleepMedian")) null else answer.getInt("sleepMedian"),
            baselineCount = answer.getInt("sleepCount"),
            laterBreaks = later,
            completedBreaks = done,
            status = Status.valueOf(answer.getString("status")),
            signals = List(flags.length()) { Signal.valueOf(flags.getString(it)) },
            delta = if (answer.isNull("sleepDelta")) null else answer.getInt("sleepDelta"),
        )
    }
}
