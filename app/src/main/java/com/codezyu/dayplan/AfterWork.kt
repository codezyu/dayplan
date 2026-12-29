package com.codezyu.dayplan

import org.json.JSONArray
import org.json.JSONObject

internal fun nextAlarmMinute(now: Int, regular: Int, review: Int?, exercise: Int?): Int =
    listOfNotNull(regular, review, exercise).filter { it > now }.minOrNull() ?: regular

/** These are measurements and available minutes. The model decides whether to exercise. */
internal data class ActivityProgress(val goal: Int, val recorded: Int?) {
    val remaining: Int?
        get() = recorded?.let { (goal - it).coerceAtLeast(0) }

    val summary: String
        get() =
            when (val n = remaining) {
                null -> "目标 $goal 千卡，今日活动消耗未取得，差额未知"
                0 -> "目标 $goal 千卡，已记录 $recorded 千卡，已达到目标"
                else -> "目标 $goal 千卡，已记录 $recorded 千卡，距目标 $n 千卡"
            }
}

internal data class ExerciseTime(val start: Int, val end: Int)

/** Only existing free or exercise blocks after the last actual work/commute block qualify. */
internal data class AfterWork(
    val target: Int,
    val release: Int,
    val slots: List<ExerciseTime>,
    val maxMinutes: Int,
) {
    val reviewAt = slots.firstOrNull()?.start

    fun available(at: Int, minutes: Int) =
        minutes in 1..maxMinutes && slots.any { at >= it.start && at + minutes <= it.end }

    fun request(minute: Int): JSONObject? {
        if (minute < (reviewAt ?: return null)) return null
        val windows = slots.filter { it.end > minute }
        if (windows.isEmpty()) return null
        return JSONObject()
            .put("maxMinutes", maxMinutes)
            .put(
                "windows",
                JSONArray(
                    windows.map { slot ->
                        JSONObject()
                            .put("fromMinutes", maxOf(0, slot.start - minute))
                            .put("untilMinutes", slot.end - minute)
                    }
                ),
            )
    }
}

internal fun Plan.afterWork(profile: Profile, changes: Changes): AfterWork? {
    val target = profile.activeKcalGoal ?: return null
    if (!profile.movement || profile.activityMinutes <= 0 || changes.noExercise) return null
    val finish =
        blocks
            .filter { it.work || it.kind == Kind.WORK || it.kind == Kind.EXTRA }
            .maxOfOrNull { it.end } ?: return null
    val home = blocks.filter { it.kind == Kind.HOME }.maxOfOrNull { it.end } ?: finish
    val release = maxOf(home, finish)
    val close = minOf(DAY, profile.night, blocks.firstOrNull { it.kind == Kind.WIND }?.start ?: DAY)
    val windows =
        blocks
            .mapNotNull { b ->
                if (b.kind != Kind.FREE && b.kind != Kind.MOVE || b.fixed || b.work)
                    return@mapNotNull null
                val from = maxOf(b.start, release)
                val to = minOf(b.end, close)
                if (to <= from) null else ExerciseTime(from, to)
            }
            .sortedBy { it.start }
    return AfterWork(target, release, windows, profile.activityMinutes)
}

internal enum class WorkoutDecision {
    MOVE,
    REST,
    WAIT,
    DONE,
}

internal data class WorkoutAdvice(
    val decision: WorkoutDecision,
    val start: Int? = null,
    val minutes: Int? = null,
    val activity: String? = null,
    val intensity: String? = null,
    val notify: Boolean = false,
) {
    val description
        get() =
            if (decision == WorkoutDecision.MOVE) "$activity · $intensity · $minutes 分钟" else null

    fun encode() =
        JSONObject()
            .put("decision", decision.name)
            .put("start", start)
            .put("minutes", minutes)
            .put("activity", activity)
            .put("intensity", intensity)
            .put("notify", notify)

    companion object {
        fun parse(row: JSONObject, window: AfterWork, now: Int): WorkoutAdvice? {
            val o = row.optJSONObject("afterWork") ?: return null
            if ("ACTIVE_GOAL" !in row.optJSONArray("basis").strings()) return null
            val choice =
                WorkoutDecision.entries.firstOrNull {
                    it.name == o.optString("decision").uppercase()
                } ?: return null
            if (choice != WorkoutDecision.MOVE) return WorkoutAdvice(choice)
            val delay = o.whole("startInMinutes")?.takeIf { it in 0 until DAY } ?: return null
            val minutes = o.whole("minutes") ?: return null
            val at = now + delay
            if (!window.available(at, minutes)) return null
            return WorkoutAdvice(
                choice,
                at,
                minutes,
                o.textOrNull("activity") ?: return null,
                o.textOrNull("intensity") ?: return null,
                o.optBoolean("notify"),
            )
        }

        fun decode(o: JSONObject) =
            WorkoutAdvice(
                WorkoutDecision.valueOf(o.getString("decision")),
                o.whole("start"),
                o.whole("minutes"),
                o.textOrNull("activity"),
                o.textOrNull("intensity"),
                o.optBoolean("notify"),
            )
    }
}
