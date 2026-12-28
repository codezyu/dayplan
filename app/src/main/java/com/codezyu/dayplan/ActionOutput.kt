package com.codezyu.dayplan

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** Rust proposes times for reassessment, not unconditional notifications. */
internal data class ActionCheck(
    val kind: ActionKind,
    val at: Int,
    val repeat: Int,
    val reason: String,
)

internal data class TimedAction(
    val at: Int,
    val kinds: Set<ActionKind>,
    val reason: String,
    val authored: Boolean = false,
) {
    private val group
        get() =
            when {
                ActionKind.SCREEN in kinds && ActionKind.QUIET in kinds ->
                    setOf(ActionKind.SCREEN, ActionKind.QUIET)
                ActionKind.SCREEN in kinds && ActionKind.MOVEMENT in kinds ->
                    setOf(ActionKind.SCREEN, ActionKind.MOVEMENT)
                else -> setOf(kinds.first())
            }

    val title: String
        get() =
            when {
                group.size == 1 -> group.first().title
                ActionKind.QUIET in group -> "离开屏幕，安静休息一会儿"
                else -> "离开屏幕，起身活动一下"
            }

    val description: String
        get() = (kinds - group).joinToString("，") { it.title }

    val text: String
        get() =
            if (authored) reason
            else listOf(title, description).filter { it.isNotBlank() }.joinToString("，")

    val instruction: String
        get() =
            when {
                ActionKind.MOVEMENT in kinds -> "走两分钟，放松双肩，再回到刚才的事。"
                ActionKind.SCREEN in kinds -> "看向远处，放下手机，给自己一小段安静时间。"
                ActionKind.QUIET in kinds -> "摘下耳机，给耳朵留点安静时间。"
                ActionKind.WATER in kinds -> "喝过后可在手机上点「已喝水」，从现在重新计时。"
                ActionKind.REST in kinds -> "先缓一缓，稍后再继续。"
                else -> "打开日序查看安排。"
            }
}

internal data class ModelNotice(
    val kind: ActionKind,
    val made: Int,
    val due: Int,
    val text: String,
)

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

    fun adopt(decision: AnalysisResult, minute: Int) {
        paused =
            decision.hold.mapNotNull { it.kind }.toSet() +
                if (decision.intent.holdActivity) setOf(ActionKind.MOVEMENT) else emptySet()
        val queued =
            decision.reminders
                .map { ModelNotice(it.kind, minute, minute + it.delay, it.text) }
                .toMutableList()
        if (decision.delivery == Delivery.NOTIFY)
            queued.add(
                0,
                ModelNotice(
                    decision.kind,
                    minute,
                    minute + decision.remindInMinutes,
                    decision.action.label,
                ),
            )
        val deferred = queue.filter { later[it.kind] != null }
        queue =
            (deferred + queued.filter { it.kind !in later })
                .distinctBy { it.kind to it.due }
                .sortedBy { it.due }
        reviewAt = decision.nextReview?.let { minute + it }
    }

    private fun encodeItems(values: List<ModelNotice>) =
        JSONArray(
            values.map {
                JSONObject()
                    .put("kind", it.kind.name)
                    .put("made", it.made)
                    .put("due", it.due)
                    .put("text", it.text)
            }
        )

    private fun decodeItems(a: JSONArray?) =
        a.objects().map {
            ModelNotice(
                ActionKind.valueOf(it.getString("kind")),
                it.getInt("made"),
                it.getInt("due"),
                it.getString("text"),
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

    /** Choose an available slot and combine with the nearest compatible scheduled cue. */
    fun next(
        plan: Plan,
        checks: List<ActionCheck>,
        state: NoticeState,
        minute: Int,
        regular: List<Cue>,
    ): TimedAction? {
        val upcoming =
            checks.mapNotNull { check ->
                val minimum =
                    state.later[check.kind] ?: state.sent[check.kind]?.plus(check.repeat) ?: 0
                val due = maxOf(check.at, minimum, minute)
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
                check.copy(at = anchor ?: at)
            }
        val first = upcoming.minOfOrNull { it.at } ?: return null
        val batch = upcoming.filter { it.at == first }
        return TimedAction(
            first,
            batch.map { it.kind }.toSet(),
            batch.map { it.reason }.distinct().joinToString(" "),
            batch.all { it.repeat == 0 },
        )
    }

    /**
     * Only the assistant may propose actions. Enforce explicit switches and already satisfied
     * actions.
     */
    fun checks(board: DailyBoard, state: NoticeState, profile: Profile): List<ActionCheck> {
        if (!profile.reminders || board.journal.urgent) return emptyList()
        return state.queue
            .filter { notice ->
                notice.kind !in state.paused &&
                    when (notice.kind) {
                        ActionKind.WATER ->
                            profile.waterAllowed &&
                                ((board.lastDrinkMinute ?: -1) < notice.made ||
                                    notice.due > notice.made &&
                                        (board.lastDrinkMinute ?: -1) == notice.made)
                        ActionKind.MOVEMENT -> profile.movement
                        else -> true
                    }
            }
            .map { ActionCheck(it.kind, it.due, 0, it.text) }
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
    ): TimedAction? {
        val day = board.plan.date
        val state = db.notificationState(day)
        val urgent = decision?.delivery == Delivery.URGENT
        if (decision != null) state.adopt(decision, minute)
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
            return ActionTiming.next(board.plan, checks, state, minute, cues)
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
            state.next = current?.at
            db.saveNotificationState(state)
            return current
        }
        if (joint != null) state.lastScheduled = "${joint.id}@${joint.at}"
        val message =
            when {
                urgent -> Cue(minute, "urgent", ActionKind.HELP.title, "打开日序查看详情。")
                joint != null && due != null -> {
                    state.delivered(due, minute)
                    joint.copy(
                        body =
                            when {
                                joint.item?.kind == Kind.PAUSE ->
                                    "${due.text}。${joint.item.end.clock()} 继续工作。"
                                due.kinds == setOf(ActionKind.MEAL) -> joint.body
                                else -> "${joint.body} ${due.text}。"
                            }
                    )
                }
                joint != null -> db.applyAdvice(day, joint)
                due != null -> {
                    val id = state.delivered(due, minute)
                    Cue(minute, id, due.text, "日序 · AI 行动提醒")
                }
                else -> null
            }
        val next = if (due != null) pending() else current
        state.next = listOfNotNull(next?.at, state.reviewAt?.takeIf { it < p.night }).minOrNull()
        db.saveNotificationState(state)
        if (message != null) {
            app.alarms.post(day, message)
            if (due != null && !urgent) state.lastId?.let { db.offered(day, it, due.kinds.first()) }
        }
        return next
    }
}
