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
) {
    val estimated
        get() = origin != AmountOrigin.USER

    val text
        get() =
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
) {
    val empty
        get() =
            foods.isEmpty() &&
                energy == null &&
                waterMl == null &&
                feelings.isEmpty() &&
                preferences.isEmpty()

    val title
        get() =
            buildList {
                    if (foods.isNotEmpty())
                        add((if (meal.isEmpty()) "" else "$meal · ") + foods.joinToString("、"))
                    else if (energy != null) add(meal.ifEmpty { "能量摄入" })
                    waterMl?.let { add("饮水 $it 毫升") }
                    addAll(feelings.map { it.label })
                    addAll(preferences)
                }
                .joinToString("，")

    fun encode() =
        JSONObject()
            .apply {
                put("foods", JSONArray(foods))
                put("meal", meal)
                put("preferences", JSONArray(preferences))
                put("replaces", replacesMeal)
                put("water", waterMl)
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
            )
        }
    }
}

internal data class CheckInEvent(val id: Long, val ms: Long, val data: CheckIn) {
    fun intake(): List<IntakeLog> = buildList {
        data.waterMl?.let { add(IntakeLog(ms, IntakeKind.WATER, it, fromJournal = true)) }
        if (data.replacesMeal != null) return@buildList
        val meal = data.energy
        if (meal != null)
            add(
                IntakeLog(
                    ms,
                    IntakeKind.FOOD,
                    meal.low,
                    fromJournal = true,
                    estimatedHigh = if (meal.estimated) meal.high else null,
                )
            )
        else if (data.foods.isNotEmpty())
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
    private val current =
        ordered.map { event ->
            val meal = revisions[event.id]?.firstOrNull()?.data
            if (meal == null) event
            else
                event.copy(
                    data =
                        event.data.copy(foods = meal.foods, energy = meal.energy, meal = meal.meal)
                )
        }
    val today = current.filter { Instant.ofEpochMilli(it.ms).atZone(zone).toLocalDate() == date }
    val meals =
        today.filter {
            it.data.replacesMeal == null && (it.data.foods.isNotEmpty() || it.data.energy != null)
        }
    val recent =
        today
            .asSequence()
            .flatMap { r -> r.data.feelings.map { ActiveFeeling(it, r.ms) } }
            .distinctBy { it.change.key }
            .toList()
    val active = recent.filterNot { it.change.resolved }
    val intake = current.flatMap { it.intake() }
    val urgent = active.any { it.change.kind == Feeling.BREATH || it.change.kind == Feeling.CHEST }
    val holdActivity =
        urgent ||
            active.any {
                it.change.kind in setOf(Feeling.NAUSEA, Feeling.DIZZY, Feeling.PALPITATIONS)
            }
    val revision = ordered.map { it.id }.joinToString(".")
}
