package com.codezyu.dayplan

import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal data class AnalysisView(
    val settings: AiSettings = AiSettings(),
    val review: Review? = null,
    val pending: Boolean = false,
    val message: String? = null,
)

internal data class AnalysisFrame(
    val frame: BodyFrame,
    val sources: BodySources,
    val board: DailyBoard,
)

/**
 * State transitions run under the Engine lock, while the request runs on the I/O dispatcher. A late
 * response can neither overwrite a correction nor revive withdrawn permission.
 */
internal class DailyAnalysis(
    private val app: DayApp,
    private val owner: Engine,
    private val client: GoClient,
    private val clock: () -> LocalDateTime,
) {
    val state = MutableStateFlow(AnalysisView())
    private var last: AnalysisFrame? = null
    private var attempted: String? = null
    private var serial = 0L

    private fun context(input: AnalysisFrame, settings: AiSettings): AnalysisContext {
        val past =
            if (settings.journal) app.store.experience(input.board.plan.date) else emptyList()
        return AnalysisInput.build(
            settings,
            input.frame,
            input.sources,
            input.board,
            app.knowledge,
            past,
        )
    }

    fun preview(settings: AiSettings): String? =
        last?.let {
            client.request(settings, PromptTask.ANALYSE, context(it, settings).payload).toString(2)
        }

    fun invalidate() {
        ++serial
        attempted = null
        last = null
        state.value = AnalysisView(app.store.aiSettings())
    }

    fun update(input: AnalysisFrame, force: Boolean) {
        last = input
        val db = app.store
        val options = db.aiSettings()
        val at = input.sources.now
        val record = input.frame.record
        val day = record.plan.date
        val offset = at.offsetFrom(day)
        val sleeping = offset < input.frame.profile.wake || offset >= input.frame.profile.night
        if (
            !options.enabled || !db.hasKey() || (sleeping && !force) || input.board.journal.urgent
        ) {
            ++serial
            attempted = null
            state.value = AnalysisView(options)
            return
        }
        val turn = context(input, options)
        if (!force && attempted == turn.token) return
        val number = ++serial
        attempted = turn.token
        if (!force) {
            val recent = db.reviews(day, 1).firstOrNull()
            if (recent != null && recent.day == day && recent.token == turn.token) {
                state.value = AnalysisView(options, recent)
                return
            }
        }
        state.value = AnalysisView(options, pending = true)
        val request = client.request(options, PromptTask.ANALYSE, turn.payload)
        app.scope.launch {
            val answer =
                runCatching {
                        val key =
                            synchronized(owner) {
                                if (serial == number && options == db.aiSettings()) db.key()
                                else null
                            }
                        key?.let { client.complete(it, request) }
                    }
                    .getOrNull()
            val report = answer?.let { AnalysisResult.parse(it, turn) }
            synchronized(owner) {
                if (number != serial) return@synchronized
                val now = clock()
                if (
                    now.toLocalDate() != day ||
                        options != db.aiSettings() ||
                        db.read(day) != record ||
                        db.profile() != input.frame.profile ||
                        record.plan.current(now.offsetFrom(day))?.id !=
                            record.plan.current(offset)?.id
                ) {
                    invalidate()
                    return@synchronized
                }
                if (report == null) {
                    val reason = if (answer == null) "AI 未响应，已保留本机安排" else "AI 返回的依据或格式不完整，已保留本机安排"
                    state.value = AnalysisView(options, message = reason)
                    return@synchronized
                }
                val applied =
                    runCatching {
                            app.planner.applyAnalysis(
                                input.frame.profile,
                                record,
                                report,
                                input.board.journal.holdActivity,
                                now.offsetFrom(day),
                                offset,
                            )
                        }
                        .getOrNull()
                if (applied == null) {
                    state.value = AnalysisView(options, message = "无法核对这次日程调整，已保留原安排")
                    return@synchronized
                }
                val accepted = report.copy(applied = applied.summary)
                val updated = record.copy(plan = applied.plan, decision = "OpenCode Go · 综合分析")
                val revised =
                    input.copy(
                        frame = input.frame.copy(record = updated),
                        board = input.board.copy(plan = applied.plan),
                    )
                val key = context(revised, options).token
                var saved: Review? = null
                db.updateRange {
                    db.write(updated)
                    saved = db.saveReview(day, now.offsetFrom(day), key, accepted)
                    Outcome()
                }
                last = revised
                attempted = key
                state.value = AnalysisView(options, saved)
                owner.analysisApplied(now)
                val urgent = report.delivery == Delivery.URGENT
                val quiet =
                    applied.plan.current(now.offsetFrom(day))?.kind in
                        setOf(Kind.SLEEP, Kind.NAP, Kind.EVENT, Kind.QUIET)
                if (
                    input.frame.profile.reminders &&
                        (urgent || report.delivery == Delivery.NOTIFY && !quiet)
                ) {
                    // Only fixed action labels reach the phone lock screen or Band.
                    app.alarms.post(
                        day,
                        Cue(
                            now.offsetFrom(day),
                            "analysis",
                            if (urgent) ActionKind.HELP.title else report.kind.title,
                            "打开日序查看安排。",
                        ),
                    )
                }
            }
        }
    }
}
