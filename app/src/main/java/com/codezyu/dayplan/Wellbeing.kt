package com.codezyu.dayplan

import java.time.Instant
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
    val value: Int?
        get() = recorded ?: typical?.takeUnless { unquantified }

    val estimated: Boolean
        get() = recorded == null && typical != null && !unquantified && estimates == null

    val display: String?
        get() =
            estimates?.let {
                if (it.first == it.last) "约 ${it.first}" else "${it.first}–${it.last}"
            } ?: value?.let { (if (estimated) "约 " else "") + it }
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
) {
    fun actions(block: Block) =
        advice.filter { it.id == block.id && it.at in block.start until block.end }
}

private fun JSONObject.numberOrNull(key: String) = if (isNull(key)) null else getInt(key)

internal class DailyIntake(logs: List<IntakeLog>, now: LocalDateTime, zone: ZoneId) {
    private val date = now.toLocalDate()
    private val byDay =
        logs
            .filter { row ->
                val time = Instant.ofEpochMilli(row.ms).atZone(zone).toLocalDateTime()
                time <= now && time.toLocalTime() <= now.toLocalTime()
            }
            .groupBy { Instant.ofEpochMilli(it.ms).atZone(zone).toLocalDate() }
    val today = byDay[date].orEmpty()
    private val timeZone = zone

    fun series(kind: IntakeKind): JSONObject {
        val days = JSONArray()
        for (n in 0L..7L) {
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
        val last = today.filter { it.kind == kind && it.amount > 0 }.maxOfOrNull { it.ms }
        return JSONObject()
            .put("days", days)
            .put(
                "lastMinute",
                last?.let { Instant.ofEpochMilli(it).atZone(timeZone).toLocalTime().minuteOfDay() },
            )
    }
}

internal class Wellbeing(private val run: (String) -> String = NativePlan::generate) {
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
    ): DailyBoard {
        val date = now.toLocalDate()
        val day = d.record
        val today = d.insight.today
        val journal = Journal(checkIns, date, zone)
        val intake = DailyIntake(local + platform.entries + journal.intake, now, zone)
        val water = intake.series(IntakeKind.WATER)
        val lastDrink =
            listOfNotNull(water.numberOrNull("lastMinute"), knownDrinkMinute).maxOrNull()
        water.put("lastMinute", lastDrink)
        val food = intake.series(IntakeKind.FOOD)
        val offset = now.toLocalTime().minuteOfDay()
        val done =
            if (d.previous == null) d.responses.filterValues { it == Response.DONE }.keys
            else emptySet()
        val walked =
            day.plan.blocks.any {
                it.kind == Kind.MOVE && it.id in done && offset - it.end in 0..15
            }
        val request =
            JSONObject().apply {
                put("op", "wellbeing")
                put("holdActivity", journal.holdActivity)
                put("nowSeconds", now.toLocalTime().toSecondOfDay())
                put("plan", day.plan.json())
                d.previous?.let { put("previous", it.json()) }
                put("physiology", d.observations(now, zone, platform, music))
                put("status", d.insight.status.name)
                put("profile", d.profile.forScheduler())
                put("noExercise", day.changes.noExercise)
                put("steps", today?.steps ?: platform.steps)
                put("activeKcal", today?.energyKcal ?: platform.activeKcal)
                put("totalKcal", platform.totalKcal)
                put("recentMotion", walked || (platform.recentSteps ?: 0) > 0)
                put("water", water)
                put("energy", food)
                put("done", JSONArray(done))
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
                    item.optBoolean("unquantified") -> "含未估算食物"
                    !item.isNull("estimateHigh") -> "含餐食估算"
                    synced && local -> "两处记录已合并"
                    synced -> "健康平台"
                    local -> "本机记录"
                    !item.isNull("typical") -> "按近期同期估计"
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
            BodyAssessment.from(result.getJSONObject("body")),
            journal,
            knowledgeIds = result.optJSONArray("knowledgeIds").strings(),
            lastDrinkMinute = lastDrink,
        )
    }
}
