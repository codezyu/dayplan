package com.codezyu.dayplan

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal const val BAND_HISTORY_DAYS = 28L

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

/** A same-source Band observation and its own prior-day reference. */
data class PersonalMetric(
    val key: String,
    val label: String,
    val unit: String,
    val value: Int,
    val median: Int?,
    val mad: Int?,
    val samples: Int,
    val windowDays: Int,
    val delta: Int?,
    val trend: String,
)

private fun JSONObject.optionalInt(name: String): Int? = if (isNull(name)) null else getInt(name)

private fun JSONObject.personalMetric(): PersonalMetric {
    val key = getString("key")
    val (label, unit) =
        when (key) {
            "SLEEP" -> "主睡眠" to "分钟"
            "AWAKE" -> "主睡眠中清醒" to "分钟"
            "RESTHR" -> "静息心率" to "次/分"
            "NIGHTHR" -> "睡眠平均心率" to "次/分"
            "HRV" -> "手环 HRV" to "毫秒"
            "STRESS" -> "设备压力均值" to "分"
            else -> error("未知的个人参照项 $key")
        }
    val trend =
        optionalInt("trendDelta")
            ?.let {
                val change =
                    when {
                        it > 0 -> "高 $it $unit"
                        it < 0 -> "低 ${-it} $unit"
                        else -> "相同"
                    }
                "前 7 天与再前 21 天相比，中位数$change"
            }
            .orEmpty()
    return PersonalMetric(
        key,
        label,
        unit,
        getInt("value"),
        optionalInt("median"),
        optionalInt("mad"),
        getInt("samples"),
        getInt("windowDays"),
        optionalInt("delta"),
        trend,
    )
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
    val sleepWindowDays: Int = 7,
    val metrics: List<PersonalMetric> = emptyList(),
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
                status == Status.USUAL -> "与个人近期记录相比，暂未发现需要放缓的变化"
                today == null -> "按固定作息安排，无需填报"
                today.sleepMinutes == null && today.sleepStart != null -> "只有睡眠区间，暂时缺少可比较的记录"
                else -> "正在积累记录。近 7 天至少 3 天可初步比较，近 28 天满 7 天建立个人参照"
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

/** Date selection and personal baseline computation are local to the phone. */
class DailyEstimator(private val run: (String) -> String = NativePlan::generate) {
    fun estimate(readings: BandResult, date: LocalDate, later: Int = 0, done: Int = 0): Insight {
        val days = readings.days.associateBy { it.date }
        val today = days[date] ?: return Insight(laterBreaks = later, completedBreaks = done)
        val prior = JSONArray()
        for (n in 1L..BAND_HISTORY_DAYS) {
            days[date.minusDays(n)]?.let { prior.put(it.localMetrics().put("daysAgo", n)) }
        }
        val request =
            JSONObject()
                .put("op", "estimate")
                .put("today", today.localMetrics())
                .put("history", prior)
        val answer = JSONObject(run(request.toString()))
        val flags = answer.getJSONArray("signals")
        val measurements = answer.optJSONArray("metrics")
        return Insight(
            today = today,
            baselineMinutes = answer.optionalInt("sleepMedian"),
            baselineCount = answer.getInt("sleepCount"),
            laterBreaks = later,
            completedBreaks = done,
            status = Status.valueOf(answer.getString("status")),
            signals = List(flags.length()) { Signal.valueOf(flags.getString(it)) },
            delta = answer.optionalInt("sleepDelta"),
            sleepWindowDays = answer.optInt("sleepWindowDays", 7),
            metrics =
                if (measurements == null) emptyList()
                else List(measurements.length()) { measurements.getJSONObject(it).personalMetric() },
        )
    }
}
