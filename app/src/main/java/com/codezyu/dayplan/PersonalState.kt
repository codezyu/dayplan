package com.codezyu.dayplan

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal data class DrinkingPattern(
    val interval: Int,
    val typical: Int?,
    val q1: Int?,
    val q3: Int?,
    val samples: Int,
    val next: Int?,
    val reason: String,
    val within30: Int,
    val remaining: Int,
    val unknownCount: Int,
) {
    val reference
        get() =
            if (typical != null) "$samples 个相似日 · 中位间隔 $typical 分钟，常见范围 $q1–$q3 分钟"
            else "可比间隔 $samples 天，满 7 天后按个人节奏复查"

    val conditional
        get() =
            if (typical != null && remaining >= 3)
                "以往有 $remaining 次间隔超过当前时长，其中 $within30 次随后半小时有记录。仅反映记录习惯。"
            else null

    companion object {
        fun parse(o: JSONObject, count: Int) =
            DrinkingPattern(
                o.getInt("interval"),
                o.whole("typical"),
                o.whole("q1"),
                o.whole("q3"),
                o.getInt("samples"),
                o.whole("next"),
                o.getString("reason"),
                o.getInt("within30"),
                o.getInt("remaining"),
                count,
            )
    }
}

internal data class DayContext(val wake: Int, val working: Boolean)

internal fun Plan.hasShift() =
    blocks.any { it.kind == Kind.WORK || it.kind == Kind.EXTRA || it.kind == Kind.GO }

/**
 * Learn drinking opportunities from independent observations. Unknown amounts can anchor the next
 * check. An acknowledgement triggered by a notification must not teach the next reminder to repeat
 * its own cadence.
 */
internal fun waterIntervals(
    logs: List<IntakeLog>,
    date: LocalDate,
    zone: ZoneId,
    anchor: Int?,
    current: DayContext,
    past: Map<LocalDate, DayContext>,
    profile: Profile,
): List<Int> {
    if (anchor == null || anchor < current.wake) return emptyList()
    val dates =
        logs
            .filter { it.kind == IntakeKind.WATER && (it.amount > 0 || it.unquantified) }
            .groupBy { Instant.ofEpochMilli(it.ms).atZone(zone).toLocalDate() }
    return (1L..28L).mapNotNull { days ->
        val day = date.minusDays(days)
        val rows = dates[day] ?: return@mapNotNull null
        val context = past[day] ?: DayContext(profile.wake, day.dayOfWeek.value in profile.workDays)
        if (context.working != current.working) return@mapNotNull null
        val sorted =
            rows
                .sortedBy { it.ms }
                .map { row ->
                    Instant.ofEpochMilli(row.ms).atZone(zone).toLocalTime().minuteOfDay() to
                        row.fromReminder
                }
                .filter { it.first >= context.wake }
        // Events in a five-minute cluster represent one drinking opportunity.
        val times = mutableListOf<Pair<Int, Boolean>>()
        for ((at, prompted) in sorted) {
            val last = times.lastOrNull()
            if (last != null && at - last.first <= 5)
                times[times.lastIndex] = last.first to (prompted || last.second)
            else times.add(at to prompted)
        }
        if (times.count { !it.second } < 3) return@mapNotNull null
        val offset = anchor - current.wake
        times
            .zipWithNext()
            .filter { (left, right) ->
                !left.second &&
                    !right.second &&
                    right.first - left.first in 15..240 &&
                    kotlin.math.abs(left.first - context.wake - offset) <= 60
            }
            .minByOrNull { (left, _) -> kotlin.math.abs(left.first - context.wake - offset) }
            ?.let { (a, b) -> b.first - a.first }
    }
}

internal data class Habit(
    val kind: ActionKind,
    val offered: Int,
    val done: Int,
    val later: Int,
    val skipped: Int,
    val helped: Int,
    val unchanged: Int,
    val unsuitable: Int,
) {
    val summary
        get() = buildString {
            append(
                "${kind.title} · 建议 $offered 次，确认 $done，延后 $later，跳过 $skipped，未回应 ${offered-done-later-skipped}。"
            )
            append(
                "有帮助 $helped，没变化 $unchanged，不合适 $unsuitable，未评价 ${offered-helped-unchanged-unsuitable}。"
            )
        }
}

internal data class SimilarMoments(
    val days: Int,
    val tired: Int,
    val clear: Int,
    val unknown: Int,
    val actions: List<Habit>,
) {
    val summary
        get() =
            if (days == 0) "先积累相似时段，没反馈的情况保持未知。"
            else "过去 28 天找到 $days 个相似时段。随后半小时明确说困或累 $tired 次，清醒 $clear 次，未确认 $unknown 次。"

    companion object {
        fun parse(o: JSONObject) =
            SimilarMoments(
                o.getJSONArray("days").length(),
                o.getInt("tired"),
                o.getInt("clear"),
                o.getInt("unknown"),
                o.getJSONArray("actions").objects().map { v ->
                    Habit(
                        ActionKind.valueOf(v.getString("kind")),
                        v.getInt("offered"),
                        v.getInt("done"),
                        v.getInt("later"),
                        v.getInt("skipped"),
                        v.getInt("helped"),
                        v.getInt("unchanged"),
                        v.getInt("unsuitable"),
                    )
                },
            )
    }
}

internal data class PastAction(
    val minute: Int,
    val kind: ActionKind,
    val response: Response? = null,
    val effect: ActionEffect? = null,
)

internal data class PriorMoment(val day: LocalDate, val sample: JSONObject)

/**
 * Past-day features never contain future outcomes. Outcomes are joined when comparing, so deleting
 * a report or changing feedback cannot leave a cached training label.
 */
internal data class PersonalHistory(
    val calendar: Map<LocalDate, DayContext> = emptyMap(),
    val moments: List<PriorMoment> = emptyList(),
    val actions: Map<LocalDate, List<PastAction>> = emptyMap(),
) {
    fun stepReference(now: JSONObject): String? {
        if (now.isNull("steps")) return null
        val elapsed = now.getInt("minute") - now.getInt("wake")
        fun diff(o: JSONObject) = kotlin.math.abs(o.getInt("minute") - o.getInt("wake") - elapsed)
        val daily =
            moments
                .filter { m ->
                    val s = m.sample
                    !s.isNull("steps") &&
                        s.optString("stepSource") == now.optString("stepSource") &&
                        s.getBoolean("working") == now.getBoolean("working") &&
                        diff(s) <= 15
                }
                .groupBy { it.day }
                .values
                .map { same -> same.minBy { diff(it.sample) }.sample.getInt("steps") }
                .sorted()
        if (daily.size < 7) return null
        val middle = (daily[(daily.size - 1) / 2] + daily[daily.size / 2]) / 2
        return "同一来源 ${daily.size} 个同类日，在相近时段的步数中位数为 $middle 步。"
    }

    fun similar(
        sample: JSONObject,
        date: LocalDate,
        zone: ZoneId,
        events: List<CheckInEvent>,
        run: (String) -> String = NativePlan::generate,
    ): SimilarMoments? {
        if (moments.isEmpty()) return null
        val byDay = events.groupBy { Instant.ofEpochMilli(it.ms).atZone(zone).toLocalDate() }
        val past = JSONArray()
        val elapsed = sample.getInt("minute") - sample.getInt("wake")
        for ((day, stored) in moments) {
            val minute = stored.getInt("minute")
            if (
                kotlin.math.abs(minute - stored.getInt("wake") - elapsed) > 60 ||
                    stored.getString("task") != sample.getString("task") ||
                    stored.getBoolean("working") != sample.getBoolean("working")
            )
                continue
            val row =
                JSONObject(stored.toString()).put("daysAgo", date.toEpochDay() - day.toEpochDay())
            val dayEvents = byDay[day].orEmpty()
            val reports =
                dayEvents.map {
                    it to Instant.ofEpochMilli(it.ms).atZone(zone).toLocalTime().minuteOfDay()
                }
            if (
                reports.any { (e, t) ->
                    t > minute &&
                        e.data.offlineMinutes?.let {
                            val end = e.data.offlineEnd ?: t
                            end - it < minute && end > minute - 120
                        } == true
                }
            ) {
                row.remove("continuous")
                row.remove("screen120")
            }
            val label =
                reports
                    .filter { it.second in minute..minute + 30 }
                    .sortedBy { it.first.ms }
                    .flatMap { it.first.data.feelings }
                    .firstOrNull {
                        !it.resolved &&
                            it.degree != Degree.EASING &&
                            it.kind in setOf(Feeling.TIRED, Feeling.SLEEPY, Feeling.ALERT)
                    }
            if (label != null) row.put("tired", label.kind != Feeling.ALERT)
            val action =
                actions[day]?.filter { it.minute in minute..minute + 30 }?.minByOrNull { it.minute }
            if (action != null)
                row.put("action", action.kind.name)
                    .put("execution", action.response?.name)
                    .put("effect", action.effect?.name)
            past.put(row)
        }
        if (past.length() == 0) return null
        val request = JSONObject().put("op", "similar").put("current", sample).put("history", past)
        return SimilarMoments.parse(JSONObject(run(request.toString())))
    }
}
