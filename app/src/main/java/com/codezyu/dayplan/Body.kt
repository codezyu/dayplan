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
                            "",
                            "",
                            "",
                            ObservationModel.research[id].orEmpty(),
                        )
                    }
            return BodyAssessment(
                domains,
                BodyPolicy(data.getJSONObject("regulation").toString()),
                if (data.isNull("workoutMinutes")) null else data.getInt("workoutMinutes"),
                data.getString("pulseContext"),
                emptyList(),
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
        values
            .keys()
            .asSequence()
            .associateWith { values.getString(it) }
            .filterValues { it.isFindingLabel() }
    }

    fun measurement(id: String): String? =
        snapshot.optJSONObject("details")?.optString(id)?.takeIf { it.isNotBlank() }

    fun retaining(previous: BodyPoint?): BodyPoint {
        if (previous == null || previous.date != date || previous.minute != minute) return this
        val missing = previous.labels.keys - labels.keys
        if (missing.isEmpty()) return this
        val value = JSONObject(state)
        val states = value.getJSONObject("states")
        val details = value.optJSONObject("details") ?: JSONObject()
        for (id in missing) {
            states.put(id, previous.labels[id])
            previous.measurement(id)?.let { details.put(id, it) }
        }
        return copy(state = value.put("details", details).toString())
    }

    companion object {
        fun from(now: LocalDateTime, b: DailyBoard, includeFindings: Boolean = true): BodyPoint {
            val states = JSONObject()
            val details = JSONObject()
            if (includeFindings)
                b.body.domains
                    .filter { it.priority != Priority.UNKNOWN && it.state.isFindingLabel() }
                    .forEach {
                        states.put(it.id, it.state)
                        details.put(it.id, it.basis)
                    }
            val data =
                JSONObject()
                    .put("states", states)
                    .put("context", b.snapshot)
                    .put("details", details)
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
    fun observations(now: LocalDateTime, zone: ZoneId, platform: PlatformTotals): JSONObject {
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
        return JSONObject().apply {
            put("pulse", pulse?.bpm)
            put("pulseAt", seconds(pulse?.ms))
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

    fun keep(
        board: DailyBoard,
        stamp: LocalDateTime,
        reminders: Boolean,
        accepted: Boolean = false,
    ): DailyBoard {
        val date = stamp.toLocalDate()
        val minute = stamp.toLocalTime().minuteOfDay()
        val recent = app.store.recentBody(date)
        val last = recent.firstOrNull()
        val changed =
            last == null ||
                last.date != date ||
                minute - last.minute >= 15 ||
                minute < last.minute ||
                accepted && board.body.domains.any { it.priority != Priority.UNKNOWN }
        // Keep observations for the personal baseline, even without AI. Only an accepted
        // report may add a state change. A refresh never re-dates an older conclusion.
        if (changed)
            app.store.recordBody(
                BodyPoint.from(stamp, board, includeFindings = accepted).retaining(last)
            )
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
