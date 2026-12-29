package com.codezyu.dayplan

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** A report is an observation by the person, independent of any sensor or AI estimate. */
internal enum class Feeling(val label: String) {
    NAUSEA("恶心"),
    STOMACH("胃腹不适"),
    DIZZY("头晕"),
    HEAD("头痛"),
    TIRED("疲惫"),
    TENSE("紧张焦虑"),
    EYES("眼睛不适"),
    EARS("耳朵不适"),
    NECK("肩颈不适"),
    MUSCLE("肩颈或身体酸痛"),
    PALPITATIONS("心慌"),
    CHEST("胸痛或胸闷"),
    BREATH("呼吸困难"),
    HUNGER("饥饿"),
    FULL("饱胀"),
    APPETITE("食欲"),
    THIRST("口渴"),
    SLEEPY("困倦"),
    MOOD("情绪变化"),
    ALERT("精神清醒"),
    DISTRACTED("难以集中"),
    SWEAT("明显出汗"),
    OTHER("身体不适"),
}

internal enum class Degree(val prefix: String) {
    MILD("轻微"),
    PRESENT(""),
    STRONG("明显"),
    EASING("减轻中 · "),
    CLEARED(""),
}

internal data class FeelingChange(
    val kind: Feeling,
    val degree: Degree = Degree.PRESENT,
    val subject: String = "",
) {
    val name
        get() = subject.ifBlank { kind.label }

    val key
        get() = if (subject.isBlank()) kind.name else "自由/$subject"

    val resolved
        get() = degree == Degree.CLEARED

    val label
        get() = if (resolved) name + "已缓解" else degree.prefix + name
}

internal enum class AmountOrigin(val label: String) {
    USER("本人填写"),
    REFERENCE("参考份量估算"),
    AI("AI 估算"),
}

internal data class MealEnergy(
    val low: Int,
    val high: Int,
    val origin: AmountOrigin,
    val basis: String = "",
    val missing: List<String> = emptyList(),
) {
    val estimated
        get() = origin != AmountOrigin.USER

    val text
        get() =
            (if (missing.isEmpty()) "" else "可估部分 ") +
                when {
                    low != high -> "$low–$high 千卡"
                    estimated -> "约 $low 千卡"
                    else -> "$low 千卡"
                }
}

/** Only the confirmed fields are persisted. Never store the input sentence or the model reply. */
internal data class CheckIn(
    val foods: List<String> = emptyList(),
    val energy: MealEnergy? = null,
    val waterMl: Int? = null,
    val feelings: List<FeelingChange> = emptyList(),
    val meal: String = "",
    val preferences: List<String> = emptyList(),
    val replacesMeal: Long? = null,
    val drinkUnknown: Boolean = false,
    val replacesDrink: Long? = null,
    val fromReminder: Boolean = false,
    val offlineMinutes: Int? = null,
    val offlineEnd: Int? = null,
    val drinkMinute: Int? = null,
    val parts: List<MealPart> = emptyList(),
    val savedMeals: Map<String, EstimateMeal> = emptyMap(),
) {
    val mealParts
        get() =
            parts.ifEmpty {
                if (foods.isNotEmpty() || energy != null) listOf(MealPart(meal, foods))
                else emptyList()
            }

    val foodDescription
        get() = mealParts.joinToString("\n") { it.description }.ifBlank { "能量摄入" }

    val empty
        get() =
            foods.isEmpty() &&
                energy == null &&
                waterMl == null &&
                !drinkUnknown &&
                offlineMinutes == null &&
                feelings.isEmpty() &&
                preferences.isEmpty()

    val offlineText
        get() =
            if (offlineEnd != null && offlineMinutes != null)
                "${(offlineEnd-offlineMinutes).clock()}–${offlineEnd.clock()} 没用电脑"
            else "过去 $offlineMinutes 分钟没用电脑"

    val drinkTime
        get() = drinkMinute?.let { it.clock() + " " }.orEmpty()

    val title
        get() =
            buildList {
                    if (foods.isNotEmpty() || energy != null) add(foodDescription)
                    waterMl?.let { add(drinkTime + "饮水 $it 毫升") }
                    if (drinkUnknown) add(drinkTime + "已喝水 · 量未知")
                    offlineMinutes?.let { add(offlineText) }
                    addAll(feelings.map { it.label })
                    addAll(preferences)
                }
                .joinToString("，")

    fun encode() =
        JSONObject()
            .apply {
                put("foods", JSONArray(foods))
                if (parts.isNotEmpty()) put("parts", JSONArray(parts.map { it.json() }))
                if (savedMeals.isNotEmpty())
                    put("priced", JSONArray(savedMeals.values.map { it.json() }))
                put("meal", meal)
                put("preferences", JSONArray(preferences))
                put("replaces", replacesMeal)
                put("water", waterMl)
                put("drinkUnknown", drinkUnknown)
                put("replacesDrink", replacesDrink)
                put("fromReminder", fromReminder)
                put("offlineMinutes", offlineMinutes)
                put("offlineEnd", offlineEnd)
                put("drinkMinute", drinkMinute)
                energy?.let {
                    put(
                        "energy",
                        JSONObject()
                            .put("low", it.low)
                            .put("high", it.high)
                            .put("origin", it.origin.name)
                            .put("basis", it.basis),
                    )
                }
                put(
                    "feelings",
                    JSONArray(
                        feelings.map {
                            JSONObject()
                                .put("kind", it.kind.name)
                                .put("degree", it.degree.name)
                                .put("subject", it.subject)
                        }
                    ),
                )
                if (energy != null && energy.missing.isNotEmpty())
                    put("unpriced", JSONArray(energy.missing))
            }
            .toString()

    companion object {
        fun decode(text: String): CheckIn {
            val value = JSONObject(text)
            val names = value.getJSONArray("foods")
            val changes = value.getJSONArray("feelings")
            val kcal =
                value.optJSONObject("energy")?.let {
                    MealEnergy(
                        it.getInt("low"),
                        it.getInt("high"),
                        AmountOrigin.valueOf(it.getString("origin")),
                        it.optString("basis"),
                        value.optJSONArray("unpriced").strings(),
                    )
                }
            return CheckIn(
                List(names.length()) { names.getString(it) },
                kcal,
                if (value.isNull("water")) null else value.getInt("water"),
                List(changes.length()) { i ->
                    val entry = changes.getJSONObject(i)
                    FeelingChange(
                        Feeling.valueOf(entry.getString("kind")),
                        Degree.valueOf(entry.getString("degree")),
                        entry.optString("subject"),
                    )
                },
                value.optString("meal"),
                value.optJSONArray("preferences").strings(),
                if (value.isNull("replaces")) null else value.getLong("replaces"),
                value.optBoolean("drinkUnknown"),
                if (value.isNull("replacesDrink")) null else value.getLong("replacesDrink"),
                value.optBoolean("fromReminder"),
                value.whole("offlineMinutes"),
                value.whole("offlineEnd"),
                value.whole("drinkMinute"),
                value.optJSONArray("parts").objects().map(MealPart::decode),
                value.optJSONArray("priced").objects().mapNotNull(EstimateMeal::parse).associateBy {
                    it.id
                },
            )
        }
    }
}

internal data class CheckInEvent(val id: Long, val ms: Long, val data: CheckIn) {
    fun intake(zone: ZoneId = ZoneId.systemDefault()): List<IntakeLog> = buildList {
        val at =
            data.drinkMinute?.let {
                Instant.ofEpochMilli(ms)
                    .atZone(zone)
                    .toLocalDate()
                    .atMinute(it)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
            } ?: ms
        if (data.replacesDrink == null) {
            if (data.drinkUnknown)
                add(
                    IntakeLog(
                        at,
                        IntakeKind.WATER,
                        0,
                        fromJournal = true,
                        unquantified = true,
                        fromReminder = data.fromReminder,
                    )
                )
            data.waterMl?.let {
                add(
                    IntakeLog(
                        at,
                        IntakeKind.WATER,
                        it,
                        fromJournal = true,
                        fromReminder = data.fromReminder,
                    )
                )
            }
        }
        if (data.replacesMeal != null) return@buildList
        val amounts =
            data.energy?.let { listOf(it) }
                ?: data.mealParts.mapIndexed { index, part ->
                    data.savedMeals[part.priceKey(index)]?.amount
                }
        for (meal in amounts.filterNotNull()) {
            add(
                IntakeLog(
                    ms,
                    IntakeKind.FOOD,
                    meal.low,
                    fromJournal = true,
                    estimatedHigh = if (meal.estimated) meal.high else null,
                )
            )
        }
        if (amounts.any { it == null || it.missing.isNotEmpty() })
            add(IntakeLog(ms, IntakeKind.FOOD, 0, fromJournal = true, unquantified = true))
    }
}

internal data class ActiveFeeling(val change: FeelingChange, val ms: Long)

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList()
    else List(length()) { opt(it) as? String }.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }

internal class Journal(events: List<CheckInEvent>, date: LocalDate, zone: ZoneId) {
    // A correction revises only the meal at its original time. The symptom or drink
    // submitted alongside it keeps its own timestamp and lifetime.
    private val ordered =
        events.sortedWith(compareByDescending<CheckInEvent> { it.ms }.thenByDescending { it.id })
    private val revisions =
        ordered.filter { it.data.replacesMeal != null }.groupBy { it.data.replacesMeal }
    private val drinks =
        ordered.filter { it.data.replacesDrink != null }.groupBy { it.data.replacesDrink }
    private val current =
        ordered.map { event ->
            val meal = revisions[event.id]?.firstOrNull()?.data
            val amount = drinks[event.id]?.firstOrNull()?.data?.waterMl
            var data = MealText.fromSaved(event.data)
            if (meal != null) data = data.withMealCorrection(MealText.fromSaved(meal))
            if (amount != null) data = data.copy(waterMl = amount, drinkUnknown = false)
            event.copy(data = data)
        }
    val today = current.filter { Instant.ofEpochMilli(it.ms).atZone(zone).toLocalDate() == date }
    val lastUnknownDrink = today.firstOrNull { it.data.drinkUnknown }
    val meals =
        today.filter {
            it.data.replacesMeal == null && (it.data.foods.isNotEmpty() || it.data.energy != null)
        }
    private val previousMeals =
        current.filter { e ->
            Instant.ofEpochMilli(e.ms).atZone(zone).toLocalDate() == date.minusDays(1) &&
                e.data.replacesMeal == null &&
                (e.data.foods.isNotEmpty() || e.data.energy != null)
        }
    val mealInputs by lazy { mealInputs(meals, previousMeals) }

    // M0, M1, ... are valid for one request only. Save each answer against the exact
    // portion on its original row. Edits and their undo select different portion keys.
    fun pricedRows(report: AnalysisResult): List<CheckInEvent> {
        val quotes = report.mealEstimates.filter { it.amount != null }.associateBy { it.id }
        val updates =
            mealInputs.filter { it.needsEstimate && it.key in quotes }.groupBy { it.event.id }
        return ordered.mapNotNull { original ->
            val parts = updates[original.id] ?: return@mapNotNull null
            val values =
                parts.associate { part ->
                    val key = part.priceKey
                    key to quotes.getValue(part.key).copy(id = key)
                }
            original.copy(data = original.data.copy(savedMeals = original.data.savedMeals + values))
        }
    }

    val mealNames =
        meals.flatMap { it.data.mealParts }.map { it.name }.filter { it.isNotBlank() }.distinct()
    val recent =
        today
            .asSequence()
            .flatMap { r -> r.data.feelings.map { ActiveFeeling(it, r.ms) } }
            .distinctBy {
                if (it.change.kind in setOf(Feeling.ALERT, Feeling.SLEEPY)) "清醒程度"
                else it.change.key
            }
            .toList()
    val active = recent.filterNot { it.change.resolved }
    // Previous-day reports are history, never reissued as current symptoms.
    val earlier =
        ordered
            .asSequence()
            .filter { Instant.ofEpochMilli(it.ms).atZone(zone).toLocalDate() == date.minusDays(1) }
            .flatMap { e -> e.data.feelings.map { ActiveFeeling(it, e.ms) } }
            .distinctBy { it.change.key }
            .filterNot { prior ->
                prior.change.resolved ||
                    recent.any { it.change.key == prior.change.key } ||
                    prior.change.kind == Feeling.ALERT
            }
            .toList()

    fun alertness() =
        recent
            .firstOrNull { it.change.kind in setOf(Feeling.ALERT, Feeling.TIRED, Feeling.SLEEPY) }
            ?.takeUnless { it.change.resolved }

    fun awayFromComputer(zone: ZoneId): JSONArray =
        JSONArray(
            today.mapNotNull { e ->
                e.data.offlineMinutes?.let { mins ->
                    val stop =
                        e.data.offlineEnd?.times(60)
                            ?: Instant.ofEpochMilli(e.ms).atZone(zone).toLocalTime().toSecondOfDay()
                    JSONArray().put((stop - mins * 60).coerceAtLeast(0)).put(stop)
                }
            }
        )

    val intake = current.flatMap { it.intake(zone) }
    val urgent = active.any { it.change.kind == Feeling.BREATH || it.change.kind == Feeling.CHEST }
    val holdActivity =
        urgent ||
            active.any {
                it.change.kind in setOf(Feeling.NAUSEA, Feeling.DIZZY, Feeling.PALPITATIONS)
            }
    val revision = ordered.map { it.id }.joinToString(".")
}
