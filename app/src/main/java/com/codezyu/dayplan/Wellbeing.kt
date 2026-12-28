package com.codezyu.dayplan

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal data class Amount(
    val recorded: Int?,
    val typical: Int?,
    val samples: Int,
    val below: Boolean,
    val source: String,
    val estimates: IntRange? = null,
    val unquantified: Boolean = false,
) {
    val display: String?
        get() =
            estimates?.let {
                if (it.first == it.last) "约 ${it.first}" else "${it.first}–${it.last}"
            } ?: recorded?.toString()
}

internal data class Advice(
    val id: String,
    val at: Int,
    val title: String,
    val reason: String,
    val evidence: String,
)

internal data class DailyBoard(
    val plan: Plan,
    val water: Amount,
    val energy: Amount,
    val mealsDue: Int,
    val mealsDone: Int,
    val activeKcal: Int?,
    val totalKcal: Int?,
    val steps: Int?,
    val phoneMinutes: Int?,
    val computerMinutes: Int,
    val screenMinutes: Int,
    val boutMinutes: Int,
    val musicMinutes: Int?,
    val playingMinutes: Int,
    val advice: List<Advice>,
    val logs: List<IntakeLog>,
    val screen: ScreenUse,
    val music: MusicTime,
    val platform: PlatformTotals,
    val body: BodyAssessment,
    val journal: Journal,
    val history: List<BodyPoint> = emptyList(),
    val knowledgeIds: List<String> = emptyList(),
    val lastDrinkMinute: Int? = null,
    val nextAction: TimedAction? = null,
    val hydration: DrinkingPattern? = null,
    val snapshot: JSONObject? = null,
    val similar: SimilarMoments? = null,
    val overlapMinutes: Int? = null,
    val screen30: Int = 0,
    val screen60: Int = 0,
    val screen120: Int = 0,
    val visualMinutes: Int = 0,
    val awaySeconds: Int? = null,
    val stepReference: String? = null,
    val computerPeriods: List<Pair<Int, Int>> = emptyList(),
    val outside: Outside? = null,
) {
    fun actions(block: Block) =
        advice.filter { it.id == block.id && it.at in block.start until block.end }
}

private fun JSONObject.numberOrNull(key: String) = if (isNull(key)) null else getInt(key)

internal class DailyIntake(
    logs: List<IntakeLog>,
    now: LocalDateTime,
    zone: ZoneId,
    context: DayContext? = null,
    past: Map<LocalDate, DayContext> = emptyMap(),
) {
    private val date = now.toLocalDate()
    private val byDay =
        logs
            .filter { row ->
                val time = Instant.ofEpochMilli(row.ms).atZone(zone).toLocalDateTime()
                val then = past[time.toLocalDate()]
                if (time.toLocalDate() == date) time <= now
                else if (context != null && then != null) {
                    time <= now &&
                        then.working == context.working &&
                        time.toLocalTime().minuteOfDay() - then.wake <=
                            now.toLocalTime().minuteOfDay() - context.wake
                } else time <= now && time.toLocalTime() <= now.toLocalTime()
            }
            .groupBy { Instant.ofEpochMilli(it.ms).atZone(zone).toLocalDate() }
    val today = byDay[date].orEmpty()
    private val timeZone = zone

    fun series(kind: IntakeKind): JSONObject {
        val days = JSONArray()
        for (n in 0L..28L) {
            val entries = JSONArray()
            byDay[date.minusDays(n)]
                .orEmpty()
                .filter { it.kind == kind }
                .forEach { entry ->
                    entries.put(
                        JSONObject()
                            .put(
                                "minute",
                                Instant.ofEpochMilli(entry.ms)
                                    .atZone(timeZone)
                                    .toLocalTime()
                                    .minuteOfDay(),
                            )
                            .put("amount", entry.amount)
                            .put("manual", entry.id != null || entry.fromJournal)
                            .put("estimateHigh", entry.estimatedHigh)
                            .put("unquantified", entry.unquantified)
                    )
                }
            days.put(entries)
        }
        val last =
            today
                .filter {
                    it.kind == kind &&
                        (it.amount > 0 || kind == IntakeKind.WATER && it.unquantified)
                }
                .maxOfOrNull { it.ms }
        return JSONObject()
            .put("days", days)
            .put(
                "lastMinute",
                last?.let { Instant.ofEpochMilli(it).atZone(timeZone).toLocalTime().minuteOfDay() },
            )
    }
}

internal class Wellbeing(private val run: (String) -> String = NativePlan::generate) {
    private class Prepared(
        val date: LocalDate,
        val zone: ZoneId,
        val records: List<CheckInEvent>,
        val journal: Journal,
    )

    private var prepared: Prepared? = null

    private fun journal(date: LocalDate, zone: ZoneId, entries: List<CheckInEvent>): Journal {
        prepared
            ?.takeIf { it.date == date && it.zone == zone && it.records === entries }
            ?.let {
                return it.journal
            }
        return Journal(entries, date, zone).also { prepared = Prepared(date, zone, entries, it) }
    }

    fun compute(
        d: Dashboard,
        now: LocalDateTime,
        zone: ZoneId,
        local: List<IntakeLog>,
        platform: PlatformTotals,
        screen: ScreenUse,
        music: MusicTime,
    ): DailyBoard =
        compute(
            BodyFrame(
                d.profile,
                d.calendarToday,
                d.today.plan.takeIf { it.date < d.calendarToday.plan.date },
                d.insight,
                d.band,
                d.responses,
            ),
            now,
            zone,
            local,
            platform,
            screen,
            music,
        )

    fun compute(
        d: BodyFrame,
        now: LocalDateTime,
        zone: ZoneId,
        local: List<IntakeLog>,
        platform: PlatformTotals,
        screen: ScreenUse,
        music: MusicTime,
        checkIns: List<CheckInEvent> = emptyList(),
        knownDrinkMinute: Int? = null,
        history: PersonalHistory = PersonalHistory(),
        outside: Outside? = null,
    ): DailyBoard {
        val date = now.toLocalDate()
        val day = d.record
        val today = d.insight.today
        val journal = journal(date, zone, checkIns)
        val logs = local + platform.entries + journal.intake
        val context = DayContext(d.profile.wake, day.plan.hasShift())
        val intake = DailyIntake(logs, now, zone, context, history.calendar)
        val water = intake.series(IntakeKind.WATER)
        val lastDrink =
            listOfNotNull(water.numberOrNull("lastMinute"), knownDrinkMinute).maxOrNull()
        water.put("lastMinute", lastDrink)
        val food = intake.series(IntakeKind.FOOD)
        val offset = now.toLocalTime().minuteOfDay()
        val gaps = waterIntervals(logs, date, zone, lastDrink, context, history.calendar, d.profile)
        val unknownDrinks = intake.today.count { it.kind == IntakeKind.WATER && it.unquantified }
        val currentMs = now.atZone(zone).toInstant().toEpochMilli()
        fun newSinceDrink(ms: Long): Boolean {
            val time = Instant.ofEpochMilli(ms).atZone(zone)
            return time.toLocalDate() == date &&
                ms <= currentMs &&
                (lastDrink == null || time.toLocalTime().minuteOfDay() > lastDrink)
        }
        fun reported(kind: Feeling) =
            journal.active.any {
                it.change.kind == kind &&
                    it.change.degree != Degree.EASING &&
                    newSinceDrink(it.ms) &&
                    currentMs - it.ms < 30 * 60_000L
            }
        val postWorkout =
            platform.workouts.orEmpty().any {
                newSinceDrink(it.end) && currentMs - it.end < 15 * 60_000L
            }
        water
            .put("intervals", JSONArray(gaps))
            .put("unknownAmount", unknownDrinks > 0)
            .put("thirst", reported(Feeling.THIRST))
            .put("afterExercise", postWorkout || reported(Feeling.SWEAT))
        val done =
            if (d.previous == null) d.responses.filterValues { it == Response.DONE }.keys
            else emptySet()
        val eaten = day.plan.blocks.filter { it.mealName in journal.mealNames }.map { it.id }
        fun recentFeeling(kind: Feeling) =
            journal.active.any {
                it.change.kind == kind &&
                    it.change.degree != Degree.EASING &&
                    currentMs - it.ms in 0L until 60 * 60_000L
            }
        val latestMeal = journal.meals.maxOfOrNull { it.ms }
        fun hasAppetiteSignal(kind: Feeling) =
            recentFeeling(kind) &&
                journal.active.any {
                    it.change.kind == kind && (latestMeal == null || it.ms >= latestMeal)
                }
        val hunger = hasAppetiteSignal(Feeling.HUNGER)
        val full = hasAppetiteSignal(Feeling.FULL)
        val canWait =
            journal.today.any {
                currentMs - it.ms in 0L until 60 * 60_000L && "可以等到用餐" in it.data.preferences
            }
        val walked =
            day.plan.blocks.any {
                it.kind == Kind.MOVE && it.id in done && offset - it.end in 0..15
            }
        val request =
            JSONObject().apply {
                put("op", "wellbeing")
                put("awayFromComputer", journal.awayFromComputer(zone))
                put("holdActivity", journal.holdActivity)
                put("nowSeconds", now.toLocalTime().toSecondOfDay())
                put("plan", day.plan.json())
                d.previous?.let { put("previous", it.json()) }
                val subjective =
                    journal.recent
                        .firstOrNull {
                            it.change.kind in
                                setOf(
                                    Feeling.ALERT,
                                    Feeling.SLEEPY,
                                    Feeling.TIRED,
                                    Feeling.DISTRACTED,
                                )
                        }
                        ?.takeIf {
                            !it.change.resolved &&
                                it.change.degree != Degree.EASING &&
                                currentMs - it.ms in 0L until 60 * 60_000L
                        }
                put(
                    "physiology",
                    d.observations(now, zone, platform, music)
                        .put("report", subjective?.change?.kind?.name)
                        .put("neckDiscomfort", recentFeeling(Feeling.NECK))
                        .put("hunger", hunger)
                        .put("full", full)
                        .put("canWait", canWait),
                )
                put("status", d.insight.status.name)
                put("profile", d.profile.forScheduler())
                put("noExercise", day.changes.noExercise)
                put("steps", today?.steps ?: platform.steps)
                put("activeKcal", today?.energyKcal ?: platform.activeKcal)
                put("totalKcal", platform.totalKcal)
                put("recentMotion", walked || (platform.recentSteps ?: 0) > 0)
                put("water", water)
                put("energy", food)
                put("done", JSONArray(done + eaten))
                put(
                    "mealNames",
                    JSONArray(
                        journal.mealNames.filter { it in setOf("早餐", "午餐", "晚餐", "加餐", "夜宵") }
                    ),
                )
                put("foodGroups", JSONArray(journal.foodGroups))
                screen.periods?.let { spans ->
                    put("phone", JSONArray(spans.map { JSONArray().put(it.first).put(it.second) }))
                }
                put("musicSeconds", music.seconds)
                put("playingSeconds", music.playingSeconds)
            }
        val result = JSONObject(run(request.toString()))
        val use = result.getJSONObject("exposure")
        fun amount(key: String, kind: IntakeKind): Amount {
            val entries = intake.today.filter { it.kind == kind }
            val local = entries.any { it.id != null || it.fromJournal }
            val synced = entries.any { it.id == null && !it.fromJournal }
            val item = result.getJSONObject(key)
            val source =
                when {
                    item.optBoolean("unquantified") ->
                        if (kind == IntakeKind.WATER) "另有 $unknownDrinks 次量未知" else "含未估算食物"
                    !item.isNull("estimateHigh") -> "含餐食估算"
                    synced && local -> "两处记录已合并"
                    synced -> "健康平台"
                    local -> "本机记录"
                    !item.isNull("typical") -> "今日暂无记录"
                    else -> "暂无记录"
                }
            return Amount(
                item.numberOrNull("recorded"),
                item.numberOrNull("typical"),
                item.getInt("samples"),
                item.getBoolean("belowUsual"),
                source,
                item.numberOrNull("estimateHigh")?.let { item.getInt("estimateLow")..it },
                item.optBoolean("unquantified"),
            )
        }
        val actions = result.getJSONArray("advice")
        val body = BodyAssessment.from(result.getJSONObject("body"))
        val phone = use.numberOrNull("phoneMinutes")
        val knownScreen = phone != null || use.getInt("computerMinutes") > 0
        val rest =
            day.plan.blocks
                .filter {
                    it.kind in listOf(Kind.PAUSE, Kind.NAP, Kind.QUIET) &&
                        it.id in done &&
                        it.end <= offset
                }
                .maxOfOrNull { it.end }
        val current =
            JSONObject().apply {
                put("daysAgo", 0)
                put("minute", offset)
                put("wake", context.wake)
                put("working", context.working)
                put("task", day.plan.current(offset)?.kind?.name ?: "UNKNOWN")
                put("sleepDelta", d.insight.delta)
                put("steps", result.numberOrNull("steps"))
                put("stepSource", if (today?.steps != null) "Band" else "Platform")
                if (knownScreen) {
                    put("screen120", use.getInt("lastTwoHours"))
                    put("continuous", use.getInt("recentMinutes"))
                }
                if (rest != null) put("sinceRest", offset - rest)
                if (body.recentMotion) put("active", true)
                else if (platform.recentSteps == 0 && platform.workouts != null)
                    put("active", false)
            }
        return DailyBoard(
            day.plan,
            amount("water", IntakeKind.WATER),
            amount("energy", IntakeKind.FOOD),
            result.getInt("mealsDue"),
            result.getInt("mealsDone"),
            result.numberOrNull("activeKcal"),
            result.numberOrNull("totalKcal"),
            result.numberOrNull("steps"),
            use.numberOrNull("phoneMinutes"),
            use.getInt("computerMinutes"),
            use.getInt("screenMinutes"),
            use.getInt("recentMinutes"),
            use.numberOrNull("musicMinutes"),
            use.getInt("musicBout"),
            List(actions.length()) { i ->
                with(actions.getJSONObject(i)) {
                    Advice(
                        getString("blockId"),
                        getInt("at"),
                        getString("title"),
                        getString("reason"),
                        getString("evidence"),
                    )
                }
            },
            intake.today.filter { it.id != null },
            screen,
            music,
            platform,
            body,
            journal,
            knowledgeIds = result.optJSONArray("knowledgeIds").strings(),
            lastDrinkMinute = lastDrink,
            hydration =
                result.optJSONObject("hydration")?.let { DrinkingPattern.parse(it, unknownDrinks) },
            snapshot = current,
            stepReference = history.stepReference(current),
            similar = history.similar(current, date, zone, checkIns, run),
            overlapMinutes = use.numberOrNull("overlapMinutes"),
            screen30 = use.getInt("lastHalfHour"),
            screen60 = use.getInt("lastHour"),
            screen120 = use.getInt("lastTwoHours"),
            visualMinutes = use.getInt("visualMinutes"),
            computerPeriods =
                use.getJSONArray("computerPeriods").let { rows ->
                    List(rows.length()) { i ->
                        val span = rows.getJSONArray(i)
                        span.getInt(0) to span.getInt(1)
                    }
                },
            awaySeconds = use.numberOrNull("awaySeconds"),
            outside = outside,
        )
    }
}
