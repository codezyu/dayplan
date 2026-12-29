package com.codezyu.dayplan

import org.json.JSONArray
import org.json.JSONObject

/**
 * Wire format for one permission-scoped turn. No physiology thresholds or diagnosis here. Facts and
 * instructions are distinct. The caller chooses which facts to include first, then requirements can
 * only refer to those already included.
 */
internal object ModelContract {
    const val VERSION = "dayplan/4"
    val timedKinds =
        setOf(ActionKind.SCREEN, ActionKind.QUIET, ActionKind.MOVEMENT, ActionKind.REST)
    private val reportId = Regex("[RM][0-9]+")

    fun fields(vararg entries: Pair<String, Any?>): JSONObject =
        JSONObject().apply { for ((key, value) in entries) put(key, value ?: JSONObject.NULL) }

    fun sourceType(id: String): String =
        when (id) {
            "DAY",
            "CLOCK",
            "MEALS",
            "OFF_WORK" -> "PLAN"
            "PREF",
            "DRINK",
            "ACTIVE_GOAL" -> "PREFERENCE"
            "COVERAGE" -> "COVERAGE"
            "MEDIA",
            "PULSE",
            "SYNC",
            "STEPS",
            "WALK",
            "TRAIN" -> "OBSERVED"
            "BURN",
            "PHASES",
            "SLEEP",
            "AWAKE",
            "STRESS",
            "ACTIVE",
            "HRV",
            "NIGHTHR",
            "RESTHR" -> "DEVICE_ESTIMATE"
            "OUTSIDE" -> "FORECAST"
            "HISTORY",
            "NIGHTS",
            "RHYTHM" -> "REFERENCE"
            "ENERGY",
            "PRIOR" -> "SELF_REPORT"
            "SENT",
            "CARE",
            "DONE",
            "REST" -> "FEEDBACK"
            else ->
                when {
                    id.startsWith("WISH") || reportId.matches(id) -> "SELF_REPORT"
                    id.startsWith("EFFECT") -> "REFERENCE"
                    else -> "DERIVED"
                }
        }

    fun evidenceFor(
        domains: Set<String>,
        facts: Set<String>,
        mealIds: List<String>,
        workout: Boolean,
    ): JSONObject {
        val groups = JSONObject()
        fun group(id: String, vararg ids: String) {
            val present = ids.filter(facts::contains)
            if (id in domains && present.isNotEmpty()) groups.put(id, JSONArray(present))
        }
        group("MIND", "SLEEP")
        group("SLEEP", "SLEEP")
        group("EARS", "MEDIA")
        group("EYES", "EYES", "BOUT")
        group("POSTURE", "WALK", "BOUT", "EYES")
        group("WATER", "WATER", "DRINK", "DRINKS")
        group("FUEL", "FOOD", *mealIds.toTypedArray())
        if ("PULSE" in facts) group("HEART", "PULSE")
        else group("HEART", "RESTHR", "NIGHTHR", "HRV")
        if (workout) group("EXERCISE", "ACTIVE_GOAL")
        else group("EXERCISE", "STEPS", "BURN", "ACTIVE", "TRAIN", "MOVE")
        group("OUTSIDE", "OUTSIDE")
        return groups
    }

    fun permittedNotifications(
        profile: Profile,
        board: DailyBoard,
        settings: AiSettings,
    ): JSONArray {
        val kinds =
            ActionKind.entries.filter {
                profile.reminders &&
                    when (it) {
                        ActionKind.WORKOUT -> false // separately authorized through afterWork
                        ActionKind.WATER -> profile.waterAllowed && settings.journal
                        ActionKind.MOVEMENT -> profile.movement && board.allowActivity
                        else -> true
                    }
            }
        return JSONArray(kinds.map { it.name })
    }

    /**
     * The model chooses an amount or a duration. The same formatted value is used for the screen,
     * Android notice and band. It never becomes a journal entry or a sensor value.
     */
    fun actionText(item: JSONObject, kind: ActionKind, data: JSONObject, notify: Boolean): String? {
        val text = item.textOrNull("text")?.let(InputMeaning::redact) ?: return null
        val units = data.optJSONObject("actionUnits") ?: return text
        val water = item.whole("amountMl")
        val seconds = item.whole("durationSeconds")
        if (kind == ActionKind.WATER) {
            val portion = units.optJSONObject("water") ?: return null
            if (
                water == null ||
                    water !in portion.getInt("minMl")..portion.getInt("maxMl") ||
                    !item.isNull("durationSeconds") ||
                    text.any(Char::isDigit)
            )
                return null
            return "${text.trimEnd('，','。')}约 $water 毫升"
        }
        if (!item.isNull("amountMl")) return null
        val timed = kind in timedKinds
        if (!timed) return text.takeIf { item.isNull("durationSeconds") }
        if (seconds == null && !notify && item.isNull("durationSeconds")) return text
        if (seconds == null || seconds !in 1..DAY * 60 || text.any(Char::isDigit)) return null
        val duration =
            when {
                seconds < 60 -> "$seconds 秒"
                seconds % 60 == 0 -> "${seconds/60} 分钟"
                else -> "${seconds/60} 分 ${seconds%60} 秒"
            }
        return "${text.trimEnd('，','。')} $duration"
    }

    /**
     * A duration comes from seconds on the wire. A number mentioned in prose cannot start a timer.
     */
    fun concreteText(item: JSONObject, kind: ActionKind, data: JSONObject): String? {
        val text = actionText(item, kind, data, notify = true) ?: return null
        val detail =
            when (kind) {
                ActionKind.MEAL -> item.textOrNull("portion")
                ActionKind.ROUTINE -> item.textOrNull("doneWhen")
                ActionKind.REVIEW,
                ActionKind.WORKOUT -> return null
                else -> return text
            } ?: return null
        val completion = InputMeaning.redact(detail)
        return if (text.contains(completion)) text else text.trimEnd('。', '，') + "，" + completion
    }
}
