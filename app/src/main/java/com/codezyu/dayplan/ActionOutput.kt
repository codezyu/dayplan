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

internal data class TimedAction(val at: Int, val kinds: Set<ActionKind>, val reason: String) {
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
        get() = listOf(title, description).filter { it.isNotBlank() }.joinToString("，")
}

internal data class ModelNotice(val kind: ActionKind, val made: Int, val due: Int)

/** All times belong to a single day. Acknowledging water never manufactures a millilitre amount. */
internal class NoticeState(val date: LocalDate) {
    var next: Int? = null
    var confirmedDrink: Int? = null
    var platformDrink: Int? = null
    var model: ModelNotice? = null
    var lastId: String? = null
    var lastScheduled: String? = null
    var lastModel: ActionKind? = null
    var paused: Set<ActionKind> = emptySet()
    val sent = mutableMapOf<ActionKind, Int>()
    val later = mutableMapOf<ActionKind, Int>()

    fun delivered(action: TimedAction, minute: Int): String {
        for (kind in action.kinds) {
            sent[kind] = minute
            later.remove(kind)
        }
        lastModel = model?.kind?.takeIf { it in action.kinds }
        if (lastModel != null) model = null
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
        if (response == Response.LATER)
            lastModel?.let { model = ModelNotice(it, minute, minute + 10) }
        lastId = null
        lastModel = null
        return true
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
                put("lastModel", lastModel?.name)
                put("sent", JSONObject(sent.mapKeys { it.key.name }))
                put("later", JSONObject(later.mapKeys { it.key.name }))
                model?.let {
                    put("model", it.kind.name)
                    put("made", it.made)
                    put("due", it.due)
                }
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
            state.lastModel = o.textOrNull("lastModel")?.let { ActionKind.valueOf(it) }
            for (kind in ActionKind.entries) {
                o.optJSONObject("sent")?.whole(kind.name)?.let { state.sent[kind] = it }
                o.optJSONObject("later")?.whole(kind.name)?.let { state.later[kind] = it }
            }
            o.textOrNull("model")?.let {
                state.model = ModelNotice(ActionKind.valueOf(it), o.getInt("made"), o.getInt("due"))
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
        )
    }

    /** A new observation wins over a prediction, including a scheduled model suggestion. */
    fun checks(board: DailyBoard, state: NoticeState, profile: Profile): List<ActionCheck> {
        if (!profile.reminders || board.journal.urgent) return emptyList()
        val candidates =
            board.body.checks
                .filterNot { it.kind in state.paused }
                .associateBy { it.kind }
                .toMutableMap()
        val request = state.model ?: return candidates.values.toList()
        if (request.kind in state.paused) return candidates.values.toList()
        val current = candidates[request.kind]
        val relevant =
            when (request.kind) {
                ActionKind.WATER -> current != null && (board.lastDrinkMinute ?: -1) < request.made
                ActionKind.QUIET -> board.music.playingSeconds != null && board.music.connected
                ActionKind.SCREEN -> current != null
                ActionKind.MOVEMENT ->
                    profile.movement &&
                        !board.body.recentMotion &&
                        !board.journal.holdActivity &&
                        "M01" in board.knowledgeIds
                ActionKind.MEAL ->
                    board.plan.blocks.any { it.kind in meals && it.start >= request.made }
                else -> true
            }
        if (!relevant) {
            state.model = null
            return candidates.values.toList()
        }
        val whenDue =
            when (request.kind) {
                ActionKind.WATER -> maxOf(request.due, (board.lastDrinkMinute ?: profile.wake) + 60)
                ActionKind.MEAL ->
                    board.plan.blocks.first { it.kind in meals && it.start >= request.made }.start
                else -> request.due
            }
        candidates[request.kind] =
            ActionCheck(request.kind, whenDue, current?.repeat ?: 30, "AI 根据最新状态建议，到时再核对。")
        return candidates.values.toList()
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
        if (decision != null) {
            state.paused =
                decision.hold.mapNotNull { it.kind }.toSet() +
                    if (decision.intent.holdActivity) setOf(ActionKind.MOVEMENT) else emptySet()
            state.model =
                if (decision.delivery == Delivery.NOTIFY)
                    ModelNotice(decision.kind, minute, minute + decision.remindInMinutes)
                else null
        }
        if (!p.reminders || minute !in p.wake until p.night) {
            state.model = null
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
            (regular ?: cues.firstOrNull { due != null && it.at == minute })?.takeIf {
                "${it.id}@${it.at}" != state.lastScheduled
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
                    Cue(minute, id, due.title, due.description.ifEmpty { "打开日序查看状态与建议。" })
                }
                else -> null
            }
        val next = if (due != null) pending() else current
        state.next = next?.at
        db.saveNotificationState(state)
        if (message != null) {
            app.alarms.post(day, message)
            if (due != null && !urgent) state.lastId?.let { db.offered(day, it, due.kinds.first()) }
        }
        return next
    }
}
