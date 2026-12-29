package com.codezyu.dayplan

import com.codezyu.dayplan.ModelContract.fields
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** Quantities and provenance only. No task recommendations or health classifications. */
internal object ObservationModel {
    /** Day offsets keep gaps visible. A difference from personal history isn't a sleep need. */
    fun recentSleep(
        date: LocalDate,
        days: List<BandDay>,
        today: BandDay?,
        baseline: Int?,
        stamp: Long,
    ): JSONObject {
        val samples = days.associateBy { it.date }
        val nights =
            (0L..6L).map { offset ->
                val minutes =
                    if (offset == 0L) today?.sleepMinutes
                    else samples[date.minusDays(offset)]?.sleepMinutes
                fields("daysAgo" to offset, "minutes" to minutes)
            }
        val previous = samples[date.minusDays(1)]?.sleepMinutes
        val elapsed = today?.sleepEnd?.takeIf { it <= stamp }?.let { (stamp - it) / 60_000 }
        return fields(
            "nights" to JSONArray(nights),
            "changeFromYesterdayMinutes" to
                previous?.let { before -> today?.sleepMinutes?.minus(before) },
            "changeFromPersonalMedianMinutes" to
                baseline?.let { center -> today?.sleepMinutes?.minus(center) },
            "sinceMainSleepEndMinutes" to elapsed,
            "awakeDuringSleepMinutes" to today?.awakeMinutes,
            "napMinutes" to today?.napMinutes,
        )
    }

    /** Use elapsed portions of the plan, never future work, and never equate a plan with focus. */
    fun recentPlan(plan: Plan, now: Int): JSONObject {
        fun worked(from: Int, to: Int) =
            plan.blocks
                .filter { it.work || it.kind == Kind.WORK || it.kind == Kind.EXTRA }
                .sumOf { (minOf(it.end, to) - maxOf(it.start, from, 0)).coerceAtLeast(0) }
        return fields(
            "observedWindowMinutes" to now.coerceIn(0, 120),
            "plannedWorkLastHourMinutes" to worked(now - 60, now),
            "plannedWorkPreviousHourMinutes" to worked(now - 120, now - 60),
            "currentBlockElapsedMinutes" to plan.current(now)?.let { now - it.start },
            "currentBlockRemainingMinutes" to plan.current(now)?.let { it.end - now },
        )
    }

    fun screen(b: DailyBoard, minute: Int) =
        fields(
            "last30Minutes" to b.screen30,
            "last60Minutes" to b.screen60,
            "last120Minutes" to b.screen120,
            "previousHourMinutes" to (b.screen120 - b.screen60).takeIf { minute >= 120 },
            "currentMinutes" to b.visualMinutes,
            "awaySeconds" to b.awaySeconds,
            "overlapMinutes" to b.overlapMinutes,
        )

    fun meals(plan: Plan, minute: Int) =
        fields(
            "slots" to
                JSONArray(
                    plan.blocks.mapNotNull { slot ->
                        slot.mealName?.let {
                            fields(
                                "name" to it,
                                "fromMinutes" to slot.start - minute,
                                "toMinutes" to slot.end - minute,
                            )
                        }
                    }
                )
        )

    /** This index references facts once, rather than sending ten copies of the same samples. */
    private val related =
        mapOf(
            "MIND" to
                listOf(
                    "SLEEP",
                    "NIGHTS",
                    "AWAKE_SINCE",
                    "AWAKE",
                    "PHASES",
                    "LOAD",
                    "BOUT",
                    "WALK",
                    "TRAIN",
                    "ENERGY",
                    "STRESS",
                    "REST",
                ),
            "SLEEP" to
                listOf("SLEEP", "NIGHTS", "AWAKE", "PHASES", "AWAKE_SINCE", "NIGHTHR", "LOAD"),
            "EYES" to listOf("EYES", "BOUT", "LOAD"),
            "POSTURE" to listOf("WALK", "STEPS", "BOUT", "EYES", "LOAD", "SYNC", "TRAIN"),
            "EARS" to listOf("MEDIA"),
            "HEART" to listOf("PULSE", "RESTHR", "NIGHTHR", "HRV", "TRAIN", "WALK", "SERIES"),
            "EXERCISE" to
                listOf(
                    "STEPS",
                    "BURN",
                    "ACTIVE",
                    "TRAIN",
                    "MOVE",
                    "ACTIVE_GOAL",
                    "OFF_WORK",
                    "PULSE",
                    "SLEEP",
                    "OUTSIDE",
                    "MEALS",
                ),
            "WATER" to listOf("DRINK", "DRINKS", "WATER", "RHYTHM", "TRAIN", "ACTIVE", "OUTSIDE"),
            "FUEL" to listOf("FOOD", "MEALS", "BURN", "TRAIN", "OFF_WORK"),
            "OUTSIDE" to listOf("OUTSIDE", "OFF_WORK", "TRAIN"),
        )

    fun domainInputs(domains: Set<String>, facts: Set<String>, meals: List<String>) =
        JSONObject().apply {
            for (id in domains) {
                val ids = related[id].orEmpty() + if (id == "FUEL") meals else emptyList()
                put(id, JSONArray(ids.filter(facts::contains)))
            }
        }

    val research =
        mapOf(
            "MIND" to "B02",
            "SLEEP" to "S07",
            "EYES" to "W03",
            "POSTURE" to "W04",
            "EARS" to "A02",
            "HEART" to "H02",
            "EXERCISE" to "M05",
            "WATER" to "N06",
            "FUEL" to "N07",
            "OUTSIDE" to "E01",
        )
}
