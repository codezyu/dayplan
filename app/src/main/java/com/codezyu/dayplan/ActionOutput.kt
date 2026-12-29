package com.codezyu.dayplan

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** Times and text are chosen by the model. The device only applies delivery constraints. */
internal data class ActionCheck(
    val kind: ActionKind,
    val at: Int,
    val text: String,
    val workoutMinutes: Int? = null,
    val until: Int? = null,
)

internal data class TimedAction(val at: Int, val kinds: Set<ActionKind>, val text: String)

internal data class ModelNotice(
    val kind: ActionKind,
    val made: Int,
    val due: Int,
    val text: String,
    // null denotes an older record without an anchor. -1 means no drink was recorded.
    val drinkAtDecision: Int? = null,
    val workoutMinutes: Int? = null,
    val workoutTarget: Int? = null,
    val until: Int? = null,
    val stepKey: String? = null,
    val durationSeconds: Int? = null,
) {
    fun satisfiedByWater(last: Int?): Boolean {
        if (kind != ActionKind.WATER || last == null) return false
        return if (drinkAtDecision != null) last > drinkAtDecision
        else last > made || (due == made && last == made)
    }
}

/** All times belong to a single day. Acknowledging water never manufactures a millilitre amount. */
internal class NoticeState(val date: LocalDate) {
    var next: Int? = null
    var confirmedDrink: Int? = null
    var platformDrink: Int? = null
    var queue: List<ModelNotice> = emptyList()
    var lastBatch: List<ModelNotice> = emptyList()
    var reviewAt: Int? = null
    var lastId: String? = null
    var lastScheduled: String? = null

    var paused: Set<ActionKind> = emptySet()
    val sent = mutableMapOf<ActionKind, Int>()
    val later = mutableMapOf<ActionKind, Int>()

    fun delivered(action: TimedAction, minute: Int): String {
        for (kind in action.kinds) {
            sent[kind] = minute
            later.remove(kind)
        }
        lastBatch = queue.filter { it.kind in action.kinds && it.due <= minute }
        queue = queue - lastBatch.toSet()
        val id = "care-$minute-" + action.kinds.joinToString("+") { it.name }
        lastId = id
        return id
    }

    fun answer(id: String, response: Response, minute: Int): Boolean {
        if (id != lastId) return false
        val kinds = id.substringAfterLast('-').split('+').map { ActionKind.valueOf(it) }
        for (kind in kinds) {
            if (response == Response.LATER) later[kind] = minute + 10 else sent[kind] = minute
        }
        if (response == Response.DONE && ActionKind.WATER in kinds) confirmedDrink = minute
        if (response == Response.LATER) queue = lastBatch.map { it.copy(due = minute + 10) } + queue
        lastBatch = emptyList()
        lastId = null
        return true
    }

    fun adopt(
        decision: AnalysisResult,
        minute: Int,
        lastDrink: Int? = null,
        requestedAt: Int = minute,
        evening: AfterWork? = null,
        review: Review? = null,
    ) {
        paused =
            decision.hold.mapNotNull { it.kind }.toSet() +
                if (decision.intent.holdActivity) setOf(ActionKind.MOVEMENT, ActionKind.WORKOUT)
                else emptySet()
        val queued =
            decision.reminders
                .map {
                    ModelNotice(
                        it.kind,
                        requestedAt,
                        requestedAt + it.delay,
                        it.text,
                        until = it.until,
                    )
                }
                .toMutableList()
        if (decision.delivery == Delivery.NOTIFY)
            queued.add(
                0,
                ModelNotice(
                    decision.kind,
                    requestedAt,
                    requestedAt + decision.remindInMinutes,
                    decision.action.noticeText ?: decision.action.label,
                ),
            )
        val workout = decision.afterWork
        if (
            workout != null &&
                workout.notify &&
                workout.start != null &&
                workout.minutes != null &&
                evening?.available(maxOf(minute, workout.start), workout.minutes) == true &&
                ActionKind.WORKOUT !in sent &&
                ActionKind.MOVEMENT !in paused
        ) {
            queued +=
                ModelNotice(
                    ActionKind.WORKOUT,
                    requestedAt,
                    workout.start,
                    workout.description!!,
                    workoutMinutes = workout.minutes,
                    workoutTarget = evening.target,
                )
        }
        val retained =
            queue.filter {
                if (it.kind == ActionKind.WORKOUT)
                    workout == null ||
                        (later[it.kind] == it.due && workout.decision == WorkoutDecision.MOVE)
                else
                    later[it.kind] == it.due ||
                        (!decision.replacesReminders &&
                            queued.none { fresh -> fresh.kind == it.kind && fresh.due == it.due })
            }
        val steps = review?.steps().orEmpty()
        // A new delay relative to "now" must not keep moving the same reminder away.
        val prior = queue.filter { it.due > minute && it.kind !in paused }.groupBy { it.kind }
        queue =
            (retained +
                    queued
                        .filter { it.kind !in later && (sent[it.kind] ?: -1) < it.due }
                        .map { notice ->
                            val step =
                                steps.firstOrNull {
                                    it.kind == notice.kind &&
                                        (it.noticeText ?: it.text) == notice.text
                                }
                            val earlier =
                                prior[notice.kind]?.firstOrNull { old ->
                                    old.text == notice.text &&
                                        old.until == notice.until &&
                                        old.workoutMinutes == null &&
                                        old.due < notice.due &&
                                        !old.satisfiedByWater(lastDrink)
                                }
                            notice.copy(
                                due = earlier?.due ?: notice.due,
                                drinkAtDecision =
                                    if (notice.kind == ActionKind.WATER) lastDrink ?: -1 else null,
                                stepKey = step?.key,
                                durationSeconds = step?.durationSeconds,
                            )
                        })
                .distinctBy { it.kind to it.due }
                .sortedBy { it.due }
        val nextCheck = decision.nextReview?.let { maxOf(minute + 1, requestedAt + it) }
        reviewAt =
            if (decision.replacesReminders && nextCheck == null) null
            else listOfNotNull(reviewAt?.takeIf { it > minute }, nextCheck).minOrNull()
    }

    private fun encodeItems(values: List<ModelNotice>) =
        JSONArray(
            values.map {
                JSONObject()
                    .put("kind", it.kind.name)
                    .put("made", it.made)
                    .put("due", it.due)
                    .put("text", it.text)
                    .put("drinkAtDecision", it.drinkAtDecision)
                    .put("workoutMinutes", it.workoutMinutes)
                    .put("workoutTarget", it.workoutTarget)
                    .put("until", it.until)
                    .put("step", it.stepKey)
                    .put("seconds", it.durationSeconds)
            }
        )

    private fun decodeItems(a: JSONArray?) =
        a.objects().map {
            ModelNotice(
                ActionKind.valueOf(it.getString("kind")),
                it.getInt("made"),
                it.getInt("due"),
                it.getString("text"),
                it.whole("drinkAtDecision"),
                it.whole("workoutMinutes"),
                it.whole("workoutTarget"),
                it.whole("until"),
                it.textOrNull("step"),
                it.whole("seconds"),
            )
        }

    fun encode(): String =
        JSONObject()
            .apply {
                put("date", date.toString())
                put("next", next)
                put("confirmed", confirmedDrink)
                put("platform", platformDrink)
                put("id", lastId)
                if (paused.isNotEmpty()) put("paused", JSONArray(paused.map { it.name }))
                put("scheduled", lastScheduled)
                put("queue", encodeItems(queue))
                put("lastBatch", encodeItems(lastBatch))
                put("reviewAt", reviewAt)
                put("sent", JSONObject(sent.mapKeys { it.key.name }))
                put("later", JSONObject(later.mapKeys { it.key.name }))
            }
            .toString()

    companion object {
        fun read(date: LocalDate, value: String?): NoticeState {
            val state = NoticeState(date)
            val o = value?.let { JSONObject(it) } ?: return state
            if (o.optString("date") != date.toString()) return state
            state.next = o.whole("next")
            state.confirmedDrink = o.whole("confirmed")
            state.platformDrink = o.whole("platform")
            state.lastId = o.textOrNull("id")
            state.paused = o.optJSONArray("paused").strings().map { ActionKind.valueOf(it) }.toSet()
            state.lastScheduled = o.textOrNull("scheduled")
            state.queue = state.decodeItems(o.optJSONArray("queue"))
            state.lastBatch = state.decodeItems(o.optJSONArray("lastBatch"))
            state.reviewAt = o.whole("reviewAt")
            for (kind in ActionKind.entries) {
                o.optJSONObject("sent")?.whole(kind.name)?.let { state.sent[kind] = it }
                o.optJSONObject("later")?.whole(kind.name)?.let { state.later[kind] = it }
            }

            return state
        }
    }
}

internal object ActionTiming {
    private val protected =
        setOf(Kind.GO, Kind.HOME, Kind.QUIET, Kind.EVENT, Kind.SLEEP, Kind.NAP, Kind.WIND)
    private val meals = setOf(Kind.BREAKFAST, Kind.LUNCH, Kind.DINNER)
    private const val MERGE_MINUTES = 5

    private fun allowed(block: Block, kind: ActionKind): Boolean {
        if (block.kind in protected) return false
        if (block.kind in meals) return kind == ActionKind.WATER || kind == ActionKind.MEAL
        return true
    }

    fun schedule(
        plan: Plan,
        checks: List<ActionCheck>,
        state: NoticeState,
        minute: Int,
        regular: List<Cue>,
    ): List<TimedAction> {
        val upcoming =
            checks.mapNotNull { check ->
                val due = maxOf(check.at, state.later[check.kind] ?: 0, minute)
                if (check.kind == ActionKind.WORKOUT) {
                    val current = plan.current(due) ?: return@mapNotNull null
                    val length = check.workoutMinutes ?: return@mapNotNull null
                    return@mapNotNull check.copy(at = due).takeIf {
                        (current.kind == Kind.MOVE || current.kind == Kind.FREE) &&
                            !current.work &&
                            !current.fixed &&
                            due + length <= current.end
                    }
                }
                val block =
                    plan.blocks.firstOrNull { it.end > due && allowed(it, check.kind) }
                        ?: return@mapNotNull null
                val at = maxOf(due, block.start)
                val anchor =
                    regular
                        .firstOrNull {
                            it.at in at..(at + MERGE_MINUTES) &&
                                plan.current(it.at)?.let { b -> allowed(b, check.kind) } == true
                        }
                        ?.at
                val scheduled = anchor?.takeIf { check.until == null || it < check.until } ?: at
                check.copy(at = scheduled).takeIf { check.until == null || scheduled < check.until }
            }
        return upcoming
            .groupBy { it.at }
            .toSortedMap()
            .map { (at, batch) ->
                TimedAction(
                    at,
                    batch.map { it.kind }.toSet(),
                    batch.map { it.text }.distinct().joinToString(" "),
                )
            }
    }

    /** No local inference about thirst, fatigue or posture is used to create reminders. */
    fun checks(board: DailyBoard, state: NoticeState, profile: Profile): List<ActionCheck> {
        if (!profile.reminders || board.journal.urgent) return emptyList()
        return state.queue
            .filter { notice ->
                notice.kind !in state.paused &&
                    !notice.satisfiedByWater(board.lastDrinkMinute) &&
                    when (notice.kind) {
                        ActionKind.WATER -> profile.waterAllowed
                        ActionKind.MOVEMENT -> profile.movement && board.allowActivity
                        ActionKind.WORKOUT ->
                            board.afterWork?.let {
                                notice.workoutTarget == profile.activeKcalGoal &&
                                    notice.workoutMinutes != null &&
                                    it.available(notice.due, notice.workoutMinutes) &&
                                    ActionKind.MOVEMENT !in state.paused
                            } == true
                        ActionKind.MEAL ->
                            board.plan.current(notice.due)?.mealName !in board.journal.mealNames
                        else -> true
                    }
            }
            .map { ActionCheck(it.kind, it.due, it.text, it.workoutMinutes, it.until) }
    }
}

/** One alarm for the next scheduled activity or body check. Rebuild the message at delivery. */
internal class ActionOutput(private val app: DayApp) {
    private val db
        get() = app.store

    fun update(
        p: Profile,
        board: DailyBoard,
        minute: Int,
        regular: Cue?,
        decision: AnalysisResult? = null,
        requestedAt: Int = minute,
        review: Review? = null,
    ): TimedAction? {
        val day = board.plan.date
        val state = db.notificationState(day)
        val urgent = decision?.delivery == Delivery.URGENT
        state.queue =
            state.queue.filterNot { notice ->
                (notice.until != null && minute >= notice.until) ||
                    notice.satisfiedByWater(board.lastDrinkMinute) ||
                    (notice.kind == ActionKind.WORKOUT &&
                        (notice.workoutTarget != p.activeKcalGoal ||
                            board.afterWork?.available(
                                maxOf(minute, notice.due),
                                notice.workoutMinutes ?: 0,
                            ) != true))
            }
        state.later.keys.retainAll(state.queue.map { it.kind }.toSet())
        val anchored = state.reviewAt?.takeIf { it > minute }
        if (decision != null && decision.canSchedule)
            state.adopt(
                decision,
                minute,
                board.lastDrinkMinute,
                requestedAt,
                board.afterWork,
                review,
            )
        val settings = db.aiSettings()
        if (settings.enabled && db.hasKey() && !board.journal.urgent) {
            state.reviewAt =
                listOfNotNull(anchored, state.reviewAt?.takeIf { it > minute }).minOrNull()
            state.planCheck(p, board, minute, review, settings.journal)
        }
        if (state.reviewAt?.let { it <= minute } == true) state.reviewAt = null
        if (!p.reminders || minute !in p.wake until p.night) {
            state.queue = emptyList()
            state.reviewAt = null
            state.paused = emptySet()
            state.next = null
            db.saveNotificationState(state)
            return null
        }
        val cues = board.plan.cues(p, db.responses(day))
        fun pending(): TimedAction? {
            val checks = ActionTiming.checks(board, state, p)
            return ActionTiming.schedule(board.plan, checks, state, minute, cues).firstOrNull()
        }
        val current = pending()
        val due = current?.takeIf { it.at <= minute }
        val joint =
            (regular ?: cues.firstOrNull { due != null && it.at == minute })
                ?.takeIf { "${it.id}@${it.at}" != state.lastScheduled }
                ?.takeUnless { cue ->
                    cue.item?.mealName?.let { it in board.journal.mealNames } == true
                }
        if ((joint != null || due != null || urgent) && !app.alarms.available()) {
            state.next =
                listOfNotNull(
                        current?.at?.takeIf { it > minute },
                        state.reviewAt?.takeIf { it < p.night },
                    )
                    .minOrNull()
            db.saveNotificationState(state)
            return current
        }
        if (joint != null) state.lastScheduled = "${joint.id}@${joint.at}"
        val message =
            when {
                urgent -> Cue(minute, "urgent", ActionKind.HELP.title, "打开日序查看详情。")
                joint != null && due != null -> {
                    val care = state.delivered(due, minute)
                    joint.copy(
                        waterFeedbackId = care.takeIf { ActionKind.WATER in due.kinds },
                        body =
                            when {
                                joint.item?.kind == Kind.PAUSE ->
                                    "${due.text}。${joint.item.end.clock()} 继续工作。"
                                due.kinds == setOf(ActionKind.MEAL) -> joint.body
                                else -> "${joint.body} ${due.text}。"
                            },
                    )
                }
                joint != null -> db.applyAdvice(day, joint)
                due != null -> {
                    val id = state.delivered(due, minute)
                    val timed =
                        state.lastBatch.singleOrNull()?.takeIf { it.durationSeconds != null }
                    Cue(minute, id, due.text, "日序 · AI 行动提醒", timerStep = timed?.stepKey)
                }
                else -> null
            }
        val next = if (due != null) pending() else current
        state.next = listOfNotNull(next?.at, state.reviewAt?.takeIf { it < p.night }).minOrNull()
        db.saveNotificationState(state)
        if (message != null) {
            app.alarms.post(day, message, p)
            if (due != null && !urgent) state.lastId?.let { db.offered(day, it, due.kinds.first()) }
        }
        return next
    }
}
