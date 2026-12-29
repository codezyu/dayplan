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
    // A network failure gets one retry on a later, already scheduled refresh. No extra alarm.
    private var retryAfter: LocalDateTime? = null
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
        retryAfter = null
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
        if (!options.enabled || !db.hasKey() || input.board.journal.urgent) {
            ++serial
            attempted = null
            retryAfter = null
            state.value = AnalysisView(options)
            return
        }
        if (sleeping && !force) {
            if (state.value.review?.day != day && !state.value.pending)
                state.value =
                    AnalysisView(options, db.reviews(day, 1).firstOrNull { it.day == day })
            return
        }
        val turn = context(input, options)
        val retry = !force && attempted == turn.token && retryAfter?.let { at >= it } == true
        if (!force && attempted == turn.token && !retry) return
        val number = ++serial
        attempted = turn.token
        retryAfter = null
        val recent =
            db.reviews(day, 1).firstOrNull()?.takeIf { it.day == day && it.token == turn.token }
        if (!force && !retry && recent != null) {
            state.value = AnalysisView(options, recent)
            return
        }
        state.value = AnalysisView(options, recent, pending = true)
        val request = client.request(options, PromptTask.ANALYSE, turn.payload)
        app.scope.launch {
            val response = runCatching {
                val key =
                    synchronized(owner) {
                        if (serial == number && options == db.aiSettings()) db.key() else null
                    }
                key?.let { client.complete(it, request) }
            }
            val answer = response.getOrNull()
            val report =
                answer?.let { json ->
                    runCatching {
                            val coverage = Coverage(turn)
                            coverage.add(json)
                            coverage.repair()?.let { missing ->
                                val key =
                                    synchronized(owner) {
                                        if (serial == number && options == db.aiSettings()) db.key()
                                        else null
                                    }
                                if (key != null)
                                    runCatching {
                                            client.complete(
                                                key,
                                                client.request(options, PromptTask.ANALYSE, missing),
                                            )
                                        }
                                        .getOrNull()
                                        ?.let(coverage::add)
                            }
                            val merged = coverage.merge(json)
                            AnalysisResult.parse(merged, turn)
                                ?: AnalysisResult.observationsOnly(merged, turn)
                        }
                        .getOrNull()
                }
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
                    val error = response.exceptionOrNull()
                    val temporary =
                        when (error) {
                            is GoFailure -> error.status in 500..599
                            else -> error is java.io.IOException
                        }
                    if (temporary && !retry) retryAfter = now.plusMinutes(1)
                    val reason =
                        when {
                            error is GoFailure -> error.hint
                            temporary -> "暂时无法连接 AI"
                            answer == null -> "AI 暂未返回可用的分析"
                            else -> "AI 返回的依据或格式不完整"
                        }
                    val note =
                        when {
                            retryAfter != null -> "，稍后自动重试一次"
                            recent != null -> "，沿用 ${recent.minute.clock()} 的分析"
                            else -> "，已保留本机记录"
                        }
                    state.value = AnalysisView(options, recent, message = reason + note)
                    return@synchronized
                }
                val applied =
                    runCatching {
                            app.planner.applyAnalysis(
                                input.frame.profile,
                                record,
                                report,
                                false,
                                now.offsetFrom(day),
                                offset,
                            )
                        }
                        .getOrNull()
                if (applied == null) {
                    state.value = AnalysisView(options, message = "无法核对这次日程调整，已保留原安排")
                    return@synchronized
                }
                val accepted =
                    report.copy(
                        applied = if (report.canSchedule) applied.summary else "只保存有依据的结果，日程和提醒保持原样"
                    )
                val updated =
                    if (report.canSchedule)
                        record.copy(plan = applied.plan, decision = "OpenCode Go · 综合分析")
                    else record
                val revised =
                    input.copy(
                        frame = input.frame.copy(record = updated),
                        board =
                            input.board.copy(
                                plan = updated.plan,
                                afterWork =
                                    updated.plan.afterWork(input.frame.profile, updated.changes),
                            ),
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
                owner.analysisApplied(now, revised, accepted)
            }
        }
    }
}
