package com.codezyu.dayplan

import org.json.JSONArray
import org.json.JSONObject

internal val AI_DOMAINS =
    linkedMapOf(
        "MIND" to "精神",
        "SLEEP" to "睡眠恢复",
        "EYES" to "眼睛",
        "POSTURE" to "肩颈与活动",
        "EARS" to "耳朵",
        "WATER" to "水分补给",
        "FUEL" to "能量补给",
        "HEART" to "心率",
        "EXERCISE" to "运动与体力",
        "OUTSIDE" to "室外环境",
    )

internal fun AiSettings.inScope(id: String): Boolean =
    when (id) {
        "EYES",
        "EARS" -> exposure
        "OUTSIDE" -> environment
        "HEART",
        "SLEEP",
        "EXERCISE" -> health
        "FUEL",
        "WATER" -> journal
        else -> id in AI_DOMAINS
    }

/** Older versions recorded these UI messages as if they were observations. */
internal fun String.isFindingLabel(): Boolean =
    isNotBlank() &&
        replace(" ", "") !in setOf("待AI分析", "待分析", "AI分析中", "正在分析", "尚未分析", "未分析", "暂无本轮AI结果。")

internal data class EstimateMeal(val id: String, val low: Int?, val high: Int?, val basis: String) {
    val amount
        get() =
            if (low != null && high != null) MealEnergy(low, high, AmountOrigin.AI, basis) else null

    fun json() = JSONObject().put("id", id).put("low", low).put("high", high).put("basis", basis)

    companion object {
        fun parse(o: JSONObject): EstimateMeal? {
            val id = o.textOrNull("id") ?: return null
            val low = o.whole("low")
            val high = o.whole("high")
            if (low != null || high != null) {
                if (low == null || high == null || low < 0 || high < low || high <= 0) return null
            }
            return EstimateMeal(id, low, high, o.textOrNull("basis") ?: return null)
        }
    }
}

internal data class PlannedNotice(
    val kind: ActionKind,
    val delay: Int,
    val text: String,
    val refs: List<String>,
) {
    fun encode() =
        JSONObject()
            .put("kind", kind.name)
            .put("inMinutes", delay)
            .put("text", text)
            .put("basis", JSONArray(refs))

    companion object {
        fun parse(o: JSONObject): PlannedNotice? {
            val type =
                ActionKind.entries.firstOrNull { it.name == o.optString("kind").uppercase() }
                    ?: return null
            return PlannedNotice(
                type,
                o.whole("inMinutes")?.takeIf { it in 0..DAY } ?: return null,
                o.textOrNull("text") ?: return null,
                o.optJSONArray("basis").strings().distinct(),
            )
        }
    }
}

internal fun JSONArray?.validRows(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/** One batch, then at most one repair for missing or ungrounded sections only. */
internal class Coverage(private val context: AnalysisContext) {
    val domains =
        context.payload.optJSONObject("requiredDomains")?.keys()?.asSequence()?.toList().orEmpty()
    val meals = context.payload.optJSONArray("mealIds").strings()
    private val observations = linkedMapOf<String, JSONObject>()
    private val estimates = linkedMapOf<String, JSONObject>()

    private fun parseExercise(row: JSONObject) =
        context.afterWork?.let {
            WorkoutAdvice.parse(row, it, context.time.toLocalTime().minuteOfDay())
        }

    fun workout(json: JSONObject): WorkoutAdvice? =
        json
            .optJSONArray("assessments")
            .validRows()
            .firstOrNull { it.optString("id").uppercase() == "EXERCISE" }
            ?.let(::parseExercise)

    fun add(json: JSONObject) {
        for (o in json.optJSONArray("assessments").validRows()) {
            val id = o.optString("id").uppercase()
            if (
                id in domains &&
                    (id != "EXERCISE" || context.afterWork == null || parseExercise(o) != null) &&
                    o.textOrNull("state")?.isFindingLabel() == true &&
                    o.textOrNull("reason") != null &&
                    o.textOrNull("suggestion") != null &&
                    valid(o.optJSONArray("basis").strings())
            ) {
                observations.putIfAbsent(id, o)
            }
        }
        for (o in json.optJSONArray("mealEstimates").validRows()) {
            val e = EstimateMeal.parse(o) ?: continue
            if (e.id in meals) estimates.putIfAbsent(e.id, o)
        }
    }

    fun valid(ids: List<String>) =
        ids.any { it in context.personal } && ids.all { it in context.evidence }

    fun missingDomains() = domains.filterNot(observations::containsKey)

    fun missingMeals() = meals.filterNot(estimates::containsKey)

    fun findings(): List<Finding> =
        observations.map { (id, it) ->
            Finding(
                it.getString("state"),
                it.textOrNull("unknown").orEmpty(),
                it.getJSONArray("basis").strings(),
                domain = id,
                reason = it.getString("reason"),
                suggestion = it.getString("suggestion"),
            )
        }

    fun repair(): JSONObject? {
        val absent = missingDomains()
        val unpriced = missingMeals()
        if (absent.isEmpty() && unpriced.isEmpty()) return null
        return JSONObject(context.payload.toString())
            .apply { if ("EXERCISE" !in absent) remove("afterWork") }
            .put("requiredDomains", JSONObject(AI_DOMAINS.filterKeys { it in absent }))
            .put("mealIds", JSONArray(unpriced))
            .put("repair", true)
    }

    fun merge(first: JSONObject): JSONObject {
        if (domains.isNotEmpty()) first.put("assessments", JSONArray(observations.values.toList()))
        return first.put("mealEstimates", JSONArray(estimates.values.toList()))
    }
}
