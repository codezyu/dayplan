package com.codezyu.dayplan

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

data class Dashboard(
    val profile: Profile,
    val today: DayRecord,
    val tomorrow: DayRecord,
    val band: BandResult,
    val insight: Insight,
    val hasKey: Boolean,
    val responses: Map<String, Response>,
    val following: DayRecord? = null,
) {
    // During the tail of last night's sleep, "today" in a command still means the calendar date.
    val calendarToday
        get() = if (following == null) today else tomorrow

    val calendarTomorrow
        get() = following ?: tomorrow
}

data class Outcome(val error: String? = null, val summary: String? = null)

private data class Draft(val record: DayRecord, val invalid: String? = null)

class Engine
internal constructor(
    private val app: DayApp,
    client: GoClient = GoClient(),
    private val clock: () -> LocalDateTime = { LocalDateTime.now() },
) {
    internal val analysis = DailyAnalysis(app, this, client, clock)
    private val output = ActionOutput(app)
    val versions = MutableStateFlow(0)
    private val db = app.store
    private var readings = BandResult(BandAccess.MISSING)
    private var activePolicy: Pair<LocalDate, BodyPolicy>? = null

    private var userRequestedAnalysis = false
    private var estimateDay: LocalDate? = null
    private var lastReadings: BandResult? = null
    private var baseEstimate: Insight? = null

    private fun insight(day: LocalDate): Insight {
        val (later, done) = db.history(day)
        if (estimateDay != day || lastReadings !== readings) {
            baseEstimate = app.estimator.estimate(readings, day)
            lastReadings = readings
            estimateDay = day
        }
        return checkNotNull(baseEstimate)
            .copy(
                laterBreaks = later,
                completedBreaks = done,
                regulation = activePolicy?.takeIf { it.first == day }?.second,
            )
    }

    // Only facts that affect a decision invalidate a cached plan.
    private fun signature(p: Profile, c: Changes, info: Insight) =
        listOf(
                p.json().apply { remove("measurements") },
                c.json(),
                info.status.name,
                info.signals,
                info.delta,
                info.laterBreaks,
                info.completedBreaks,
                if (db.aiSettings().enabled) listOf("AI", info.regulation?.holdActivity)
                else info.regulation?.scheduleKey,
                app.knowledge.version,
            )
            .joinToString("|")

    private fun proposed(
        day: LocalDate,
        p: Profile,
        c: Changes,
        now: LocalDateTime,
        old: DayRecord?,
        info: Insight,
        reset: Boolean = false,
        reuse: Boolean = false,
    ): Draft {
        val signature = signature(p, c, info)
        if (reuse && !reset && old != null && old.signature == signature) return Draft(old, null)
        val pick =
            app.planner
                .candidates(day, p, c, info, if (reset) null else old?.plan, now.offsetFrom(day))
                .local
        return Draft(DayRecord(c, pick, signature, "本地排程"), pick.conflicts.firstOrNull())
    }

    internal fun analysisApplied(now: LocalDateTime, input: AnalysisFrame, review: Review) {
        val report = review.result
        output.update(
            input.frame.profile,
            input.board,
            now.offsetFrom(input.board.plan.date),
            null,
            report,
            requestedAt = input.sources.now.offsetFrom(input.board.plan.date),
            review = review,
        )
        app.body.keep(
            input.board.reviewed(report),
            now,
            input.frame.profile.reminders,
            accepted = true,
        )
        reschedule(now)
        versions.update { it + 1 }
    }

    // Use the existing alarm. Retrying an incomplete turn must never generate a local notification.
    internal fun retryAnalysis(now: LocalDateTime) {
        val p = db.profile() ?: return
        val day = now.toLocalDate()
        val at = now.offsetFrom(day) + 10
        if (!p.reminders || at !in p.wake until p.night) return
        val state = db.notificationState(day)
        state.reviewAt = minOf(state.reviewAt ?: at, at)
        state.next = minOf(state.next ?: at, at)
        db.saveNotificationState(state)
        reschedule(now)
    }

    @Synchronized
    internal fun configure(settings: AiSettings, key: String? = null): Outcome {
        if (key != null) db.saveKey(key)
        db.saveAiSettings(settings)
        userRequestedAnalysis = settings.enabled
        db.clearModelNotice()
        analysis.invalidate()
        reschedule(clock())
        versions.update { it + 1 }
        return Outcome(summary = "AI 设置已保存")
    }

    @Synchronized
    internal fun setAdviceRules(rules: List<AdviceRule>): Outcome {
        configure(db.aiSettings().copy(adviceRules = rules))
        return Outcome(summary = "建议配置已保存")
    }

    @Synchronized
    internal fun changeFacts(write: Store.() -> Unit) {
        userRequestedAnalysis = true
        db.updateRange {
            write(db)
            // Keep unrelated accepted reminders while the revised analysis is in flight.
            Outcome()
        }
        analysis.invalidate()
    }

    private fun reschedule(now: LocalDateTime) {
        val profile = db.profile() ?: return app.alarms.cancel()
        val day = planDate(now, profile)
        val record = db.read(day) ?: return
        val ai = db.aiSettings()
        val afterWork =
            if (ai.enabled && ai.health && db.hasKey())
                record.plan.afterWork(profile, record.changes)?.reviewAt
            else null
        val ruleAt =
            if (ai.enabled && db.hasKey())
                ai.nextAdviceWindow(record.plan, profile, now.offsetFrom(day))
            else null
        app.alarms.schedule(
            profile,
            record.plan,
            db.responses(day),
            now,
            listOfNotNull(db.notificationState(day).next, ruleAt)
                .filter { it > now.offsetFrom(day) }
                .minOrNull(),
            afterWork,
        )
    }

    @Synchronized
    internal fun refresh(
        now: LocalDateTime = LocalDateTime.now(),
        readBand: Boolean = true,
        forceAI: Boolean = false,
        observations: BodySources? = null,
        alarmId: String? = null,
        waitForWrist: Boolean = false,
    ): DailyBoard? {
        val p = db.profile() ?: return null
        val day = planDate(now, p)
        if (readBand) readings = app.band.read(now.toLocalDate())
        val old = db.read(day)
        val today = now.toLocalDate()
        val noticeState = db.notificationState(today)
        val observed = observations ?: app.body.collect(now)
        if (observations != null && observed.platform.available) {
            val last =
                observed.platform.entries
                    .filter { it.kind == IntakeKind.WATER && it.amount > 0 }
                    .map { java.time.Instant.ofEpochMilli(it.ms).atZone(observed.zone) }
                    .filter { it.toLocalDate() == today && it.toLocalDateTime() <= now }
                    .maxOrNull()
            noticeState.platformDrink = last?.toLocalTime()?.minuteOfDay()
            db.saveNotificationState(noticeState)
        }
        if (
            !db.aiSettings().enabled &&
                (noticeState.queue.isNotEmpty() ||
                    noticeState.reviewAt != null ||
                    noticeState.paused.isNotEmpty())
        ) {
            noticeState.paused = emptySet()
            noticeState.queue = emptyList()
            noticeState.reviewAt = null
            db.saveNotificationState(noticeState)
        }
        val data =
            observed.copy(
                knownDrinkMinute =
                    listOfNotNull(
                            observed.knownDrinkMinute,
                            noticeState.confirmedDrink,
                            noticeState.platformDrink,
                        )
                        .maxOrNull()
            )
        val prior = if (day == today) old else db.read(today)
        val baseline = insight(today).copy(regulation = null)
        val seed = prior ?: DayRecord(Changes(), Plan(today, emptyList(), Pace.USUAL), "", "")
        val frame =
            BodyFrame(
                p,
                seed,
                if (day != today) old?.plan else null,
                baseline,
                readings,
                db.responses(today),
            )
        // Assess observed activity first. The calculator only counts the elapsed part of
        // yesterday's and today's work. Future blocks cannot create present fatigue.
        val before = app.body.assess(frame, data)
        activePolicy = today to before.body.policy
        val info =
            if (day == today) baseline.copy(regulation = before.body.policy) else insight(day)
        val current =
            proposed(
                day,
                p,
                old?.changes ?: Changes(),
                now,
                old,
                info,
                reuse = old?.decision != "预排",
            )
        var changed = false
        if (old == null || old.signature != current.record.signature || old.decision == "预排") {
            if (old == null || current.invalid == null) {
                db.write(current.record)
                changed = true
            }
        }
        val tomorrow = day.plusDays(1)
        val future = db.read(tomorrow)
        val next =
            proposed(
                tomorrow,
                p,
                future?.changes ?: Changes(),
                now,
                future,
                if (tomorrow == now.toLocalDate()) insight(tomorrow) else Insight(),
                reuse = true,
            )
        if (future == null || future.signature != next.record.signature) {
            db.write(next.record.copy(decision = "预排"))
            changed = true
        }
        val selected = db.read(today) ?: return null
        val board =
            if (before.plan == selected.plan) before
            else app.body.assess(frame.copy(record = selected), data)
        val measured = board
        val minute = now.offsetFrom(today)
        val regular =
            if (day == today && alarmId != null) old?.plan?.due(p, frame.responses, minute, alarmId)
            else null
        if (day == today) output.update(p, measured, minute, regular)
        val memory = db.notificationState(today)
        val pending =
            if (day == today && p.reminders)
                ActionTiming.schedule(
                    measured.plan,
                    ActionTiming.checks(measured, memory, p),
                    memory,
                    minute,
                    measured.plan.cues(p, frame.responses),
                )
            else emptyList()
        val live =
            measured.copy(
                nextAction = pending.firstOrNull(),
                pendingActions = pending,
                sentActions = memory.sent.toMap(),
                reviewAt = memory.reviewAt?.takeIf { p.reminders && it < p.night },
                hydration =
                    measured.hydration?.copy(
                        next = pending.firstOrNull { ActionKind.WATER in it.kinds }?.at
                    ),
            )
        if (observations == null || changed || readBand || memory.next != noticeState.next)
            reschedule(now)
        if (observations == null || changed || readBand) versions.update { it + 1 }
        if (!waitForWrist) {
            analysis.update(
                AnalysisFrame(frame.copy(record = selected), data, live),
                forceAI ||
                    userRequestedAnalysis ||
                    noticeState.reviewAt?.let { it <= minute } == true,
            )
            userRequestedAnalysis = false
        }
        return app.body.keep(
            live.reviewed(analysis.state.value.review?.takeIf { it.day == today }?.result),
            now,
            p.reminders,
        )
    }

    @Synchronized
    fun snapshot(now: LocalDateTime = LocalDateTime.now()): Dashboard? {
        val p = db.profile() ?: return null
        val day = planDate(now, p)
        val record = db.read(day) ?: return null
        val next = db.read(day.plusDays(1)) ?: return null
        val info = insight(now.toLocalDate())
        val following =
            if (day < now.toLocalDate()) {
                val date = now.toLocalDate().plusDays(1)
                val saved = db.read(date)
                proposed(date, p, saved?.changes ?: Changes(), now, saved, Insight())
                    .record
                    .copy(decision = "预排")
            } else null
        return Dashboard(p, record, next, readings, info, db.hasKey(), db.responses(day), following)
    }

    @Synchronized
    fun setProfile(p: Profile, now: LocalDateTime = LocalDateTime.now()): Outcome {
        p.issue()?.let {
            return Outcome(it)
        }
        val day = planDate(now, p)
        val previous = db.profile()
        val old = db.read(day)
        val next = db.read(day.plusDays(1))
        val candidate =
            proposed(
                day,
                p,
                old?.changes ?: Changes(),
                now,
                old,
                insight(day),
                reset = previous?.wake != p.wake,
            )
        if (candidate.invalid != null) return Outcome(candidate.invalid)
        val tomorrow =
            proposed(
                day.plusDays(1),
                p,
                next?.changes ?: Changes(),
                now,
                next,
                Insight(),
                reset = true,
            )
        if (tomorrow.invalid != null) return Outcome("明天的安排有冲突。${tomorrow.invalid}")
        db.save(p)
        if (previous?.wake != p.wake && old != null)
            db.write(candidate.record.copy(decision = "预排"))
        refresh(now)
        return Outcome()
    }

    @Synchronized
    fun setCalendar(
        first: LocalDate,
        last: LocalDate,
        mode: DayMode,
        shift: Shift? = null,
        now: LocalDateTime = LocalDateTime.now(),
    ): Outcome {
        val p = db.profile() ?: return Outcome("请先设置作息")
        if (first < now.toLocalDate() || last < first) return Outcome("请选择今天或以后的日期，结束日期不能早于开始日期。")
        if (mode == DayMode.SHIFT && shift == null) return Outcome("请选择加班时段")
        val result =
            db.updateRange {
                var date = first
                while (date <= last) {
                    val old = db.read(date)
                    val changes = (old?.changes ?: Changes()).withMode(mode, shift)
                    if (changes != old?.changes && (old != null || mode != DayMode.AUTO)) {
                        val info = if (date == now.toLocalDate()) insight(date) else Insight()
                        val next = proposed(date, p, changes, now, old, info)
                        if (next.invalid != null)
                            return@updateRange Outcome("$date  ${next.invalid}")
                        db.write(next.record.copy(decision = "预排"))
                    }
                    date = date.plusDays(1)
                }
                Outcome(summary = if (mode == DayMode.AUTO) "已恢复自动排程" else "已保存${mode.label}安排")
            }
        if (result.error == null) refresh(now, readBand = false)
        return result
    }

    @Synchronized
    fun change(edit: Edit, now: LocalDateTime = LocalDateTime.now()): Outcome =
        saveInput(listOf(edit), null, now)

    /**
     * The preview is committed as one unit. A conflicting meeting leaves no half-saved meal and no
     * scheduled side effects when the user edits the sentence and confirms again.
     */
    @Synchronized
    internal fun saveInput(
        edits: List<Edit>,
        reported: CheckIn?,
        now: LocalDateTime = LocalDateTime.now(),
    ): Outcome {
        val p = db.profile() ?: return Outcome("请先设置作息")
        val data = reported?.takeUnless { it.empty }
        val result =
            db.updateRange {
                for (edit in edits) {
                    val changed = writeChange(edit, now, p)
                    if (changed.error != null) return@updateRange changed
                }
                data?.let {
                    db.recordCheckIn(
                        it,
                        now.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
                    )
                }
                Outcome()
            }
        if (result.error != null) return result
        if (data != null) userRequestedAnalysis = true
        if (data != null || edits.any { it.date == planDate(now, p) }) analysis.invalidate()
        reschedule(now)
        versions.update { it + 1 }
        return Outcome(
            summary = if (data != null) "已记录并更新日程" else edits.joinToString("，") { it.summary }
        )
    }

    private fun writeChange(edit: Edit, now: LocalDateTime, p: Profile): Outcome {
        val old = db.read(edit.date)
        val active = edit.date == planDate(now, p)
        val info = if (edit.date == now.toLocalDate()) insight(edit.date) else Insight()
        val requested = edit.changes
        val offset = now.offsetFrom(edit.date)
        val prior = old?.changes ?: Changes()
        if (active && (requested.events - prior.events.toSet()).any { it.end <= offset }) {
            return Outcome("这个时段已经过去，请换一个时间。")
        }
        if (
            active &&
                requested.overtimeEnd != null &&
                prior.overtimeEnd != requested.overtimeEnd &&
                requested.overtimeEnd <= offset
        )
            return Outcome("加班结束时间已经过去。")
        // A new duration cannot be satisfied with an hour that has already elapsed.
        val accepted =
            if (active && requested.extraWork > 0 && requested.extraWork != prior.extraWork) {
                requested.copy(deferred = requested.deferred + ("extra" to offset))
            } else requested
        val draft = proposed(edit.date, p, accepted, now, old, info)
        draft.invalid?.let {
            return Outcome(it)
        }
        db.write(if (active) draft.record else draft.record.copy(decision = "预排"))
        return Outcome()
    }

    @Synchronized
    internal fun quickWater(
        ml: Int,
        prompt: DrinkPrompt? = null,
        now: LocalDateTime = LocalDateTime.now(),
    ): Outcome {
        if (ml <= 0) return Outcome("请输入这次喝水的毫升数")
        if (prompt?.day != null && prompt.reminder != null) {
            return respond(prompt.day, prompt.reminder, Response.DONE, now, ml, true)
        }
        val p = db.profile() ?: return Outcome("请先设置作息")
        val day = planDate(now, p)
        val minute = now.offsetFrom(day)
        val review = db.read(day)?.let { analysis.state.value.activeReview(it.plan, minute) }
        if (review != null) {
            val drink =
                review.steps().firstOrNull { it.kind == ActionKind.WATER && it.at <= minute }
            if (drink != null && db.responses(day)[drink.key] != Response.DONE)
                return respond(day, drink.key, Response.DONE, now, ml, prompt != null)
        }
        changeFacts {
            if (prompt != null) save(p.copy(quickWaterMl = ml))
            recordCheckIn(
                CheckIn(waterMl = ml),
                now.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
            )
        }
        return Outcome(summary = "已记饮水 $ml 毫升")
    }

    @Synchronized
    internal fun startStepTimer(date: LocalDate, key: String): Outcome {
        val state = db.notificationState(date)
        val review = db.reviews(date, 1).firstOrNull { it.day == date }
        val step =
            review?.steps()?.firstOrNull { it.key == key }
                ?: state.lastBatch
                    .singleOrNull { it.stepKey == key }
                    ?.let {
                        SuggestedStep(key, "NOTICE", it.kind, it.text, it.due, it.durationSeconds)
                    }
                ?: return Outcome("这条建议已更新")
        if (db.responses(date)[key] == Response.DONE) return Outcome("已完成")
        if (!app.timers.start(date, step)) return Outcome("未启动新的计时")
        state.queue = state.queue.filterNot { it.stepKey == key }
        if (state.lastBatch.singleOrNull()?.stepKey == key) {
            state.lastId = null
            state.lastBatch = emptyList()
            app.alarms.dismiss()
        }
        db.saveNotificationState(state)
        return Outcome()
    }

    @Synchronized
    internal fun closeStepTimer(key: String, completed: Boolean): Outcome {
        val timer = app.timers.remove(key) ?: return Outcome()
        db.react(timer.day, key, if (completed) Response.DONE else Response.SKIP)
        versions.update { it + 1 }
        return Outcome(summary = if (completed) "已完成" else "计时已停止")
    }

    @Synchronized
    fun respond(
        date: LocalDate,
        id: String,
        response: Response,
        now: LocalDateTime = LocalDateTime.now(),
        waterMl: Int? = null,
        rememberWater: Boolean = false,
    ): Outcome {
        val p = db.profile() ?: return Outcome("尚未设置作息")
        if (planDate(now, p) != date) return Outcome("这条提醒已过期")
        val saved = db.read(date) ?: return Outcome("日程已更新")
        val offset = now.offsetFrom(date)
        if (id.startsWith("step-")) {
            if (app.timers.state.value.any { it.key == id })
                return closeStepTimer(id, response == Response.DONE)
            val review = db.reviews(date, 1).firstOrNull { it.day == date }
            val step = review?.steps()?.firstOrNull { it.key == id }
            if (step == null || response != Response.DONE) return Outcome("建议已更新")
            if (db.responses(date)[id] == Response.DONE) return Outcome()
            val state = db.notificationState(date)
            val drink = step.kind == ActionKind.WATER
            val amount = waterMl ?: p.quickWaterMl
            if (drink && amount == null) return Outcome("请输入这次的饮水量")
            db.updateRange {
                db.react(date, id, response)
                state.queue = state.queue.filterNot { it.stepKey == id }
                if (state.lastBatch.any { it.stepKey == id }) {
                    state.lastBatch = state.lastBatch.filterNot { it.stepKey == id }
                    if (state.lastBatch.isEmpty()) state.lastId = null
                }
                db.saveNotificationState(state)
                if (drink) {
                    if (rememberWater) db.save(p.copy(quickWaterMl = amount))
                    db.recordCheckIn(
                        CheckIn(waterMl = amount, fromReminder = true),
                        now.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
                    )
                }
                Outcome()
            }
            if (drink) analysis.invalidate()
            refresh(now, readBand = false)
            return Outcome(summary = "已完成")
        }
        if (id.startsWith("care-")) {
            val state = db.notificationState(date)
            val batch = state.lastBatch
            if (!state.answer(id, response, offset)) return Outcome("这条提醒已过期")
            db.updateRange {
                if (response == Response.DONE && "WATER" in id) {
                    val amount = waterMl?.takeIf { it > 0 } ?: p.quickWaterMl
                    if (rememberWater && amount != null) db.save(p.copy(quickWaterMl = amount))
                    db.recordCheckIn(
                        CheckIn(
                            waterMl = amount,
                            drinkUnknown = amount == null,
                            fromReminder = true,
                        ),
                        now.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
                    )
                    // The journal owns the event, so undoing it also moves the next check.
                    state.confirmedDrink = null
                }
                db.saveNotificationState(state)
                db.react(date, id, response)
                if (response == Response.DONE) {
                    for (notice in batch) {
                        if ("WATER" in id && notice.kind != ActionKind.WATER) continue
                        notice.stepKey?.let { db.react(date, it, Response.DONE) }
                    }
                }
                Outcome()
            }
            app.alarms.dismiss()
            refresh(now, readBand = false)
            return Outcome(
                summary =
                    when (response) {
                        Response.DONE -> "已确认"
                        Response.LATER -> "10 分钟后重新检查"
                        Response.SKIP -> "本次已跳过"
                    }
            )
        }
        val info = insight(date)
        val (modified, changes) =
            app.planner.respond(p, saved, info, id, response, offset).getOrElse {
                return Outcome(it.message ?: "日程已更新")
            }
        db.write(
            saved.copy(
                plan = modified,
                changes = changes,
                signature = signature(p, changes, info),
                decision = if (saved.plan.ai) "OpenCode Go · 已调整" else "本地排程",
            )
        )
        db.react(date, id, response)
        analysis.invalidate()
        app.alarms.dismiss()
        if (response == Response.DONE && p.reminders && p.privateApps.isNotEmpty()) {
            saved.plan
                .current(offset)
                ?.takeIf { it.id == id && it.kind == Kind.INBOX }
                ?.let { app.alarms.post(date, it.closeMessages(offset), p) }
        }
        reschedule(now)
        versions.update { it + 1 }
        return Outcome(
            summary =
                when (response) {
                    Response.LATER -> "已延后提醒"
                    Response.SKIP -> "本次已跳过"
                    Response.DONE -> "已记录完成"
                }
        )
    }

    @Synchronized
    fun clear() {
        app.alarms.cancel()
        app.timers.clear()
        app.outside.enable(false)
        app.band.invalidate()
        app.music.reset()
        db.clear()
        analysis.invalidate()
        readings = BandResult(BandAccess.MISSING)
        estimateDay = null
        lastReadings = null
        baseEstimate = null
        activePolicy = null
        versions.update { it + 1 }
    }
}
