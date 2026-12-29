package com.codezyu.dayplan

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal data class DatedFinding(val day: LocalDate, val minute: Int, val finding: Finding) {
    fun timeText(today: LocalDate): String =
        when (day) {
            today -> minute.clock()
            today.minusDays(1) -> "昨天 ${minute.clock()}"
            else -> "${day.monthValue}/${day.dayOfMonth} ${minute.clock()}"
        }
}

internal data class AnalysisView(
    val settings: AiSettings = AiSettings(),
    val review: Review? = null,
    val pending: Boolean = false,
    val message: String? = null,
    // Only display individual findings from earlier input. Never reuse the previous action,
    // exercise, meal indices or notification timings with different records.
    val latest: Map<String, DatedFinding> = emptyMap(),
    val date: LocalDate? = null,
) {
    fun rememberFindings(items: List<Finding>, day: LocalDate, minute: Int): AnalysisView {
        val fresh =
            items.mapNotNull { finding ->
                val id = finding.domain ?: return@mapNotNull null
                if (!settings.inScope(id) || !finding.label.isFindingLabel()) return@mapNotNull null
                id to DatedFinding(day, minute, finding)
            }
        return if (fresh.isEmpty()) this else copy(latest = latest + fresh)
    }
}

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
    private var running: AnalysisFrame? = null
    private var queued: AnalysisFrame? = null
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
            if (settings.journal) app.store.reviews(input.board.plan.date, 1).firstOrNull()
            else null,
            app.timers.state.value.filterNot { it.ended }.map { it.key }.toSet(),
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
        running = null
        queued = null
        val options = app.store.aiSettings()
        val old = state.value
        state.value =
            if (options.enabled && old.settings == options && app.store.hasKey())
                AnalysisView(options, latest = old.latest, date = old.date)
            else AnalysisView(options)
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
            running = null
            queued = null
            state.value = AnalysisView(options)
            return
        }
        val prior = state.value
        val base =
            if (prior.date == day && options == prior.settings)
                AnalysisView(options, latest = prior.latest, date = day)
            else AnalysisView(options, latest = db.latestFindings(day, options), date = day)
        if (sleeping && !force) {
            if (prior.date != day || prior.settings != options) {
                invalidate()
                state.value = base
            }
            return
        }
        val turn = context(input, options)
        val active = running
        if (
            !force &&
                active != null &&
                prior.settings == options &&
                active.frame.record == record &&
                active.frame.profile == input.frame.profile &&
                active.frame.responses == input.frame.responses &&
                active.board.journal.revision == input.board.journal.revision &&
                record.plan.current(offset)?.id ==
                    record.plan.current(active.sources.now.offsetFrom(day))?.id
        ) {
            // A burst of automatic sensor refreshes gets one follow-up with the most recent data.
            queued = if (turn.token != attempted) input else null
            return
        }
        val retry = attempted == turn.token && retryAfter?.let { at >= it } == true
        val due =
            prior.review?.let {
                it.day == day && offset >= it.minute + (it.result.nextReview ?: 60)
            } == true
        if (!force && attempted == turn.token && !retry && (!due || prior.message != null)) return
        val number = ++serial
        attempted = turn.token
        queued = null
        running = null
        retryAfter = null
        val recent =
            db.reviews(day, 1).firstOrNull()?.takeIf { it.day == day && it.token == turn.token }
        if (
            !force &&
                !retry &&
                recent != null &&
                offset < recent.minute + (recent.result.nextReview ?: 60)
        ) {
            state.value =
                base
                    .copy(review = recent)
                    .rememberFindings(recent.result.findings, day, recent.minute)
            return
        }
        running = input
        state.value = base.copy(review = recent, pending = true)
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
                                val partial = coverage.findings()
                                val key =
                                    synchronized(owner) {
                                        if (
                                            serial == number &&
                                                options == db.aiSettings() &&
                                                clock().toLocalDate() == day
                                        ) {
                                            state.value =
                                                state.value.rememberFindings(partial, day, offset)
                                            if (queued == null) db.key() else null
                                        } else null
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
                running = null
                val next = queued
                queued = null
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
                // A new sensor sample supersedes the action, but the confirmed meal rows
                // are unchanged. Keep usable estimates even if planning needs another turn.
                if (report != null && options.journal)
                    db.saveMealPrices(input.board.journal, report)
                if (next != null) {
                    // A changed input must never execute a stale action. Its predecessor can still
                    // supply a dated, read-only description during the replacement request.
                    if (report != null)
                        state.value = state.value.rememberFindings(report.findings, day, offset)
                    update(next, false)
                    return@synchronized
                }
                if (
                    options.adviceAt(record.plan, offset) !=
                        options.adviceAt(record.plan, now.offsetFrom(day))
                ) {
                    // The model was still answering when the selected slot changed.
                    // A delayed response must not schedule instructions for an expired slot.
                    invalidate()
                    owner.refresh(now, readBand = false)
                    return@synchronized
                }
                if (report == null) {
                    val error = response.exceptionOrNull()
                    val temporary =
                        when (error) {
                            is GoFailure -> error.status == 429 || error.status in 500..599
                            else -> error is java.io.IOException
                        }
                    if ((temporary || error == null) && !retry) {
                        retryAfter = now.plusMinutes(1)
                        owner.retryAnalysis(now)
                    }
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
                            else -> ""
                        }
                    state.value =
                        state.value.copy(review = recent, pending = false, message = reason + note)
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
                    state.value =
                        state.value
                            .rememberFindings(report.findings, day, offset)
                            .copy(pending = false, message = "无法核对这次日程调整，已保留原安排")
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
                // The background worker stops keeping the process alive when pending becomes
                // false. Apply the accepted reminders and their next alarm before publishing.
                owner.analysisApplied(now, revised, requireNotNull(saved))
                if (
                    !retry &&
                        (accepted.missing.isNotEmpty() ||
                            accepted.unpriced.isNotEmpty() ||
                            accepted.incompleteDecisions)
                ) {
                    retryAfter = now.plusMinutes(1)
                    owner.retryAnalysis(now)
                }
                state.value =
                    base
                        .copy(review = saved)
                        .rememberFindings(accepted.findings, day, now.offsetFrom(day))
            }
        }
    }
}
