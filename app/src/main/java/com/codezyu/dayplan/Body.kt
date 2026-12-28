package com.codezyu.dayplan

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** The scheduler receives time constraints and activity preferences, never user text. */
data class BodyPolicy(val encoded: String) {
    private val values = JSONObject(encoded)
    val holdActivity = values.optBoolean("holdActivity")
    val light = values.getBoolean("light")
    val pauseBy = if (values.isNull("pauseBy")) null else values.getInt("pauseBy")
    val recoverUntil = if (values.isNull("recoverUntil")) null else values.getInt("recoverUntil")
    // Avoid invalidating an entire workday for an updated display value.
    val scheduleKey =
        listOf(
                light,
                pauseBy,
                recoverUntil,
                values.getBoolean("offscreen"),
                values.optBoolean("holdActivity"),
            )
            .joinToString("/")
}

internal enum class Priority(val label: String) {
    NOW("优先休息"),
    NEXT("下一步"),
    WATCH("留意"),
    RECORDED("观察中"),
    UNKNOWN("待补充"),
}

internal data class BodyDomain(
    val id: String,
    val name: String,
    val priority: Priority,
    val state: String,
    val basis: String,
    val action: String,
    val evidence: String,
)

internal data class BodyAssessment(
    val domains: List<BodyDomain>,
    val policy: BodyPolicy,
    val workoutMinutes: Int?,
    val pulseContext: String,
    val checks: List<ActionCheck> = emptyList(),
    val recentMotion: Boolean = false,
    val outside: OutdoorAdvice? = null,
) {
    companion object {
        fun from(data: JSONObject): BodyAssessment {
            val domains =
                AI_DOMAINS.filterKeys { it != "OUTSIDE" }
                    .map { (id, name) ->
                        BodyDomain(
                            id,
                            name,
                            Priority.UNKNOWN,
                            "待 AI 分析",
                            "暂无本轮 AI 结果。",
                            "可在档案的 OpenCode Go 中查看分析设置。",
                            "",
                        )
                    }
            return BodyAssessment(
                domains,
                BodyPolicy(data.getJSONObject("regulation").toString()),
                if (data.isNull("workoutMinutes")) null else data.getInt("workoutMinutes"),
                data.getString("pulseContext"),
                data.optJSONArray("checks").objects().map { c ->
                    ActionCheck(
                        ActionKind.valueOf(c.getString("kind")),
                        c.getInt("at"),
                        c.getInt("repeat"),
                        c.getString("reason"),
                    )
                },
                data.optBoolean("recentMotion"),
            )
        }
    }
}

/** Retain local state changes and periodic summaries without application or track names. */
internal data class BodyPoint(val date: LocalDate, val minute: Int, val state: String) {
    private val snapshot by lazy { JSONObject(state) }
    val labels: Map<String, String> by lazy {
        val values = snapshot.getJSONObject("states")
        values.keys().asSequence().associateWith { values.getString(it) }
    }

    fun measurement(id: String): String? =
        snapshot.optJSONObject("details")?.optString(id)?.takeIf { it.isNotBlank() }

    companion object {
        fun from(now: LocalDateTime, b: DailyBoard): BodyPoint {
            val states = JSONObject()
            b.body.domains.forEach { states.put(it.id, it.state) }
            val data =
                JSONObject()
                    .put("states", states)
                    .put("context", b.snapshot)
                    .put("details", JSONObject(b.body.domains.associate { it.id to it.basis }))
                    .put("screen", b.screenMinutes)
                    .put("listening", b.musicMinutes)
                    .put("activity", b.body.workoutMinutes)
                    .put("steps", b.steps)
                    .put("drink", b.water.recorded)
                    .put("food", b.energy.recorded)
            return BodyPoint(now.toLocalDate(), now.toLocalTime().minuteOfDay(), data.toString())
        }
    }
}

internal data class BodyFrame(
    val profile: Profile,
    val record: DayRecord,
    val previous: Plan?,
    val insight: Insight,
    val band: BandResult,
    val responses: Map<String, Response>,
) {
    fun observations(
        now: LocalDateTime,
        zone: ZoneId,
        platform: PlatformTotals,
        music: MusicTime,
    ): JSONObject {
        val today = insight.today
        val date = now.toLocalDate()
        val currentMs = now.atZone(zone).toInstant().toEpochMilli()
        val first = date.atStartOfDay(zone).toInstant().toEpochMilli()
        fun seconds(ms: Long?) =
            ms?.takeIf { it in first..currentMs }
                ?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalTime().toSecondOfDay() }
        val bandPulse =
            if (today?.latestHrMs != null && today.latestHr != null)
                PulseSample(today.latestHrMs, today.latestHr, "Band")
            else null
        val pulse =
            listOfNotNull(bandPulse, platform.pulse)
                .filter { seconds(it.ms) != null }
                .maxByOrNull { it.ms }
        val window = insight.metrics.firstOrNull { it.key == "RESTHR" }?.windowDays?.toLong() ?: 7L
        val rest =
            band.days
                .filter { it.date < date && it.date >= date.minusDays(window) }
                .mapNotNull { it.restingHr }
        return JSONObject().apply {
            put("sleepMinutes", today?.sleepMinutes)
            put("sleepDelta", insight.delta)
            val wakeMs = today?.sleepEnd?.takeIf { it in first..currentMs }
            put("sinceWaking", wakeMs?.let { (currentMs - it) / 60000 })
            put("sleepAwake", today?.awakeMinutes)
            put("napMinutes", today?.napMinutes)
            put("restHr", today?.restingHr)
            put("restHistory", JSONArray(rest))
            put("sleepHr", today?.nightHr)
            put("stress", today?.stress)
            put("hrv", today?.hrv)
            put("pulse", pulse?.bpm)
            put("pulseAt", seconds(pulse?.ms))
            put("pulseSource", pulse?.source)
            put("lastStepAt", seconds(today?.lastStepMs))
            put("activityAt", seconds(today?.activitySampleMs))
            put("bandActivity", today?.activeMinutes)
            put("signals", JSONArray(insight.signals.map { it.name }))
            put("energy", record.changes.energy.name)
            put("musicActive", music.playingSeconds != null && music.connected)
            put("musicCovered", music.connected)
            platform.workouts?.let { sessions ->
                val windows = JSONArray()
                for (work in sessions) {
                    val start = seconds(maxOf(first, work.start)) ?: continue
                    val end =
                        if (work.end > currentMs) now.toLocalTime().toSecondOfDay() + 1
                        else seconds(work.end) ?: continue
                    if (end > start) windows.put(JSONArray().put(start).put(end))
                }
                put("workouts", windows)
            }
        }
    }
}

internal data class BodySources(
    val now: LocalDateTime,
    val zone: ZoneId,
    val local: List<IntakeLog>,
    val platform: PlatformTotals,
    val screen: ScreenUse,
    val music: MusicTime,
    val checkIns: List<CheckInEvent> = emptyList(),
    val knownDrinkMinute: Int? = null,
    val history: PersonalHistory = PersonalHistory(),
    val outside: Outside? = null,
)

/** Event-driven reads. Existing reminders can assess local signals without waking a sensor. */
internal class BodyMonitor(private val app: DayApp) {
    private val calculator = Wellbeing()

    fun collect(now: LocalDateTime, health: PlatformTotals = PlatformTotals()): BodySources {
        val day = now.toLocalDate()
        val zone = ZoneId.systemDefault()
        val instant = now.atZone(zone).toInstant()
        val screen = ScreenReader.read(app, day, instant, zone)
        val music = app.music.read(day, instant, zone, MusicListener.authorized(app))
        val since = day.minusDays(28).atStartOfDay(zone).toInstant().toEpochMilli()
        val records =
            app.store.localFacts(
                since,
                day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1,
            )
        val until = instant.toEpochMilli()
        return BodySources(
            now,
            zone,
            records.entries,
            health,
            screen,
            music,
            records.events.dropFuture(until),
            history = app.store.priorHistory(day),
            outside = app.outside.at(instant),
        )
    }

    fun assess(frame: BodyFrame, sources: BodySources) =
        with(sources) {
            calculator.compute(
                frame,
                now,
                zone,
                local,
                platform,
                screen,
                music,
                checkIns,
                knownDrinkMinute,
                history,
                outside,
            )
        }

    fun keep(board: DailyBoard, stamp: LocalDateTime, reminders: Boolean): DailyBoard {
        val date = stamp.toLocalDate()
        val minute = stamp.toLocalTime().minuteOfDay()
        val recent = app.store.recentBody(date)
        val last = recent.firstOrNull()
        val changed =
            last == null ||
                last.date != date ||
                minute - last.minute >= 15 ||
                minute < last.minute ||
                board.body.domains.any { last.labels[it.id] != it.state }
        if (changed) app.store.recordBody(BodyPoint.from(stamp, board))
        if (reminders)
            app.store.saveAdvice(
                if (app.store.aiSettings().enabled) board.copy(advice = emptyList()) else board
            )
        return board.copy(history = if (changed) app.store.recentBody(date) else recent)
    }
}

// Store.checkIns returns newest first. Keep a stable list for reusing an unchanged journal.
private fun List<CheckInEvent>.dropFuture(until: Long) =
    if (isNotEmpty() && first().ms > until) dropWhile { it.ms > until } else this
