package com.codezyu.dayplan

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class Dashboard(
    val profile: Profile,
    val today: DayRecord,
    val tomorrow: DayRecord,
    val band: BandResult,
    val insight: Insight,
    val hasKey: Boolean,
    val responses: Map<String, Response>,
    val prompt: String?,
    val following: DayRecord? = null,
) {
    // During the tail of last night's sleep, "today" in a command still means the calendar date.
    val calendarToday
        get() = if (following == null) today else tomorrow

    val calendarTomorrow
        get() = following ?: tomorrow
}

data class Outcome(val error: String? = null, val summary: String? = null)

private data class Draft(
    val record: DayRecord,
    val choices: List<Plan>,
    val invalid: String? = null,
)

class Engine(private val app: DayApp) {
    val versions = MutableStateFlow(0)
    private val db = app.store
    private var readings = BandResult(BandAccess.MISSING)
    private var generation = 0L
    private var activePolicy: Pair<LocalDate, BodyPolicy>? = null

    private fun insight(day: LocalDate): Insight {
        val (later, done) = db.history(day)
        return app.estimator
            .estimate(readings, day, later, done)
            .copy(regulation = activePolicy?.takeIf { it.first == day }?.second)
    }

    // Only facts that affect a decision invalidate a cached plan.
    private fun signature(p: Profile, c: Changes, info: Insight) =
        listOf(
                p.json(),
                c.json(),
                info.status.name,
                info.signals,
                info.delta,
                info.laterBreaks,
                info.completedBreaks,
                info.regulation?.scheduleKey,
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
    ): Draft {
        val signature = signature(p, c, info)
        val (pick, feasible) =
            app.planner.candidates(
                day,
                p,
                c,
                info,
                if (reset) null else old?.plan,
                now.offsetFrom(day),
            )
        val note =
            when {
                !db.hasKey() -> "本地排程"
                feasible.size <= 1 -> "本地排程"
                else -> "等待 AI 选择"
            }
        return Draft(DayRecord(c, pick, signature, note), feasible, pick.conflicts.firstOrNull())
    }

    private fun decide(draft: Draft, info: Insight, token: Long) {
        if (draft.record.decision != "等待 AI 选择") return
        val source = draft.record
        val day = source.plan.date
        val body = GoDecision.request(draft.choices, source.changes, info, app.knowledge)
        app.scope.launch {
            val chosen =
                runCatching { db.key()?.let { GoDecision.send(it, body, draft.choices) } }
                    .getOrNull()
            synchronized(this@Engine) {
                val latest = db.read(day)
                if (token != generation || latest != source || db.profile() == null)
                    return@synchronized
                val now = LocalDateTime.now()
                if (planDate(now, db.profile()!!) != day) return@synchronized
                val next = chosen?.let { app.planner.merge(it, latest.plan, now.offsetFrom(day)) }
                db.write(
                    latest.copy(
                        plan = next ?: latest.plan,
                        decision = if (next != null) "OpenCode Go" else "AI 未响应，已用本地计划",
                    )
                )
                reschedule(now)
                versions.update { it + 1 }
            }
        }
    }

    private fun reschedule(now: LocalDateTime) {
        val profile = db.profile() ?: return app.alarms.cancel()
        val day = planDate(now, profile)
        val record = db.read(day) ?: return
        app.alarms.schedule(profile, record.plan, db.responses(day), now)
    }

    @Synchronized
    internal fun refresh(
        now: LocalDateTime = LocalDateTime.now(),
        readBand: Boolean = true,
        forceAI: Boolean = false,
        observations: BodySources? = null,
    ): DailyBoard? {
        val p = db.profile() ?: return null
        val day = planDate(now, p)
        if (readBand) readings = app.band.read(now.toLocalDate())
        val old = db.read(day)
        val today = now.toLocalDate()
        val data = observations ?: app.body.collect(now)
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
        val current = proposed(day, p, old?.changes ?: Changes(), now, old, info)
        var changed = false
        if (
            old == null ||
                old.signature != current.record.signature ||
                forceAI ||
                old.decision == "预排" ||
                (old.decision == "等待 AI 选择" && generation == 0L)
        ) {
            if (old == null || current.invalid == null) {
                db.write(current.record)
                changed = true
                decide(current, info, ++generation)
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
            )
        if (future == null || future.signature != next.record.signature) {
            db.write(next.record.copy(decision = "预排"))
            changed = true
        }
        if (observations == null || changed || readBand) {
            reschedule(now)
            versions.update { it + 1 }
        }
        val selected = db.read(today) ?: return null
        val board =
            if (before.plan == selected.plan) before
            else app.body.assess(frame.copy(record = selected), data)
        return app.body.keep(board, now, p.reminders)
    }

    @Synchronized
    fun snapshot(now: LocalDateTime = LocalDateTime.now()): Dashboard? {
        val p = db.profile() ?: return null
        val day = planDate(now, p)
        val record = db.read(day) ?: return null
        val next = db.read(day.plusDays(1)) ?: return null
        val info = insight(now.toLocalDate())
        val chosenDay = if (day == now.toLocalDate()) record else next
        val options =
            proposed(chosenDay.plan.date, p, chosenDay.changes, now, chosenDay, info).choices
        val request =
            if (options.size < 2) null
            else GoDecision.request(options, chosenDay.changes, info, app.knowledge).toString(2)
        val following =
            if (day < now.toLocalDate()) {
                val date = now.toLocalDate().plusDays(1)
                val saved = db.read(date)
                proposed(date, p, saved?.changes ?: Changes(), now, saved, Insight())
                    .record
                    .copy(decision = "预排")
            } else null
        return Dashboard(
            p,
            record,
            next,
            readings,
            info,
            db.hasKey(),
            db.responses(day),
            request,
            following,
        )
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
    fun change(edit: Edit, now: LocalDateTime = LocalDateTime.now()): Outcome {
        val p = db.profile() ?: return Outcome("请先设置作息")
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
        if (active) decide(draft, info, ++generation)
        reschedule(now)
        versions.update { it + 1 }
        return Outcome(summary = edit.summary)
    }

    @Synchronized
    fun respond(
        date: LocalDate,
        id: String,
        response: Response,
        now: LocalDateTime = LocalDateTime.now(),
    ): Outcome {
        val p = db.profile() ?: return Outcome("尚未设置作息")
        if (planDate(now, p) != date) return Outcome("这条提醒已过期")
        val saved = db.read(date) ?: return Outcome("日程已更新")
        val offset = now.offsetFrom(date)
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
        ++generation
        app.alarms.dismiss()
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
        ++generation
        app.alarms.cancel()
        app.band.disconnect()
        app.music.reset()
        db.clear()
        readings = BandResult(BandAccess.MISSING)
        activePolicy = null
        versions.update { it + 1 }
    }
}
