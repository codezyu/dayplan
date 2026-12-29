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
    val until: Int? = null,
) {
    fun encode() =
        JSONObject()
            .put("kind", kind.name)
            .put("inMinutes", delay)
            .put("text", text)
            .put("basis", JSONArray(refs))
            .put("until", until)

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

/** A suggestion is prose. Only a separate, explicit decision can schedule an action or review. */
internal data class FollowUp(val notice: PlannedNotice? = null, val reviewIn: Int? = null) {
    companion object {
        fun read(row: JSONObject): FollowUp? {
            val item = row.optJSONObject("followUp") ?: return null
            val review = item.whole("reviewInMinutes")?.takeIf { it in 1..DAY }
            return when (item.optString("mode").uppercase()) {
                "NONE" -> FollowUp()
                "REVIEW" -> review?.let { FollowUp(reviewIn = it) }
                "NOTIFY" -> {
                    val notice = PlannedNotice.parse(item) ?: return null
                    if (notice.kind == ActionKind.WORKOUT) return null
                    FollowUp(
                        notice.copy(refs = row.optJSONArray("basis").strings().distinct()),
                        review,
                    )
                }
                else -> null
            }
        }
    }
}

/** One batch, then at most one repair for missing or ungrounded sections only. */
internal class Coverage(private val context: AnalysisContext) {
    val domains =
        context.payload.optJSONObject("requiredDomains")?.keys()?.asSequence()?.toList().orEmpty()
    val meals = context.payload.optJSONArray("mealIds").strings()
    private val questions =
        context.payload.optJSONArray("adviceRequests").validRows().associateBy {
            it.getString("id")
        }
    private val expected = domains + questions.keys
    private val observations = linkedMapOf<String, JSONObject>()
    private val estimates = linkedMapOf<String, JSONObject>()
    private val requested = context.payload.optBoolean("requireFollowUp")
    private val requiredBasis = context.payload.optJSONObject("domainBasis")
    private val allowed = context.payload.optJSONArray("allowedNotices")?.strings()?.toSet()

    fun permitted(kind: ActionKind) =
        kind != ActionKind.WORKOUT && (allowed == null || kind.name in allowed)

    private val timeLeft = context.payload.whole("minutesUntilBed") ?: DAY

    fun notice(item: JSONObject): PlannedNotice? {
        val draft = PlannedNotice.parse(item) ?: return null
        if (!permitted(draft.kind) || draft.delay >= timeLeft) return null
        val text = ModelContract.actionText(item, draft.kind, context.payload, true) ?: return null
        return draft.copy(text = text)
    }

    private fun decision(row: JSONObject): FollowUp? {
        val result = FollowUp.read(row) ?: return null
        val wire = row.getJSONObject("followUp")
        if (
            row.optString("id").uppercase() == "WATER" &&
                context.payload.optBoolean("requireWaterCheck")
        ) {
            if (result.notice != null && result.notice.kind != ActionKind.WATER) return null
            if (result.notice == null && (result.reviewIn == null || result.reviewIn >= timeLeft))
                return null
        }
        if (!wire.isNull("reviewInMinutes") && result.reviewIn == null) return null
        if (result.notice == null) {
            if (
                !wire.isNull("kind") ||
                    !wire.isNull("inMinutes") ||
                    !wire.isNull("text") ||
                    !wire.isNull("amountMl") ||
                    !wire.isNull("durationSeconds")
            )
                return null
            return result
        }
        val action = notice(wire) ?: return null
        val question = questions[row.optString("id").uppercase()]
        if (
            question != null &&
                (!question.optBoolean("allowNotice") ||
                    row.optBoolean("skip") ||
                    action.delay >= question.optInt("untilMinutes"))
        )
            return null
        return result.copy(
            notice =
                action.copy(
                    refs = result.notice.refs,
                    until =
                        question?.let {
                            context.time.toLocalTime().minuteOfDay() + it.getInt("untilMinutes")
                        },
                )
        )
    }

    private fun complete(row: JSONObject) = !requested || decision(row) != null

    val decisions: List<FollowUp>
        get() = if (requested) observations.values.mapNotNull(::decision) else emptyList()

    val decisionsComplete: Boolean
        get() = !requested || expected.all { observations[it]?.let(::complete) == true }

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
        val grouped =
            json.optJSONArray("assessments").validRows().groupBy { it.optString("id").uppercase() }
        for ((id, rows) in grouped) {
            // Re-request an ambiguous section rather than choosing between conflicting actions.
            val o = rows.singleOrNull() ?: continue
            val question = questions[id]
            val cited = o.optJSONArray("basis").strings()
            val required = requiredBasis?.optJSONArray(id).strings()
            val usable =
                if (question != null) {
                    // The phone supplies the destination and allowed sources. A skipped condition
                    // can request a later review, but can never create a card or notification.
                    val inputs = question.getJSONArray("inputs").strings()
                    o.optBoolean("skip") ||
                        (o.textOrNull("suggestion") != null &&
                            o.textOrNull("reason") != null &&
                            cited.isNotEmpty() &&
                            cited.all { it in inputs } &&
                            valid(cited))
                } else
                    id in domains &&
                        (id != "EXERCISE" ||
                            context.afterWork == null ||
                            parseExercise(o) != null) &&
                        o.textOrNull("state")?.isFindingLabel() == true &&
                        o.textOrNull("reason") != null &&
                        (o.textOrNull("suggestion") != null || !o.optBoolean("actionable", true)) &&
                        valid(cited) &&
                        (required.isEmpty() || required.any(cited::contains))
            if (usable) {
                val prior = observations[id]
                if (prior == null || (!complete(prior) && complete(o))) observations[id] = o
            }
        }
        for (rows in
            json.optJSONArray("mealEstimates").validRows().groupBy { it.optString("id") }.values) {
            val o = rows.singleOrNull() ?: continue
            val e = EstimateMeal.parse(o) ?: continue
            if (
                e.id in meals && (estimates[e.id] == null || estimates[e.id]?.isNull("low") == true)
            )
                estimates[e.id] = o
        }
    }

    fun valid(ids: List<String>) =
        ids.any { it in context.personal } && ids.all { it in context.evidence }

    fun missingDomains() = domains.filterNot(observations::containsKey)

    fun missingMeals() = meals.filterNot(estimates::containsKey)

    fun findings(): List<Finding> =
        observations.mapNotNull { (id, it) ->
            val question = questions[id]
            if (question != null && it.optBoolean("skip")) return@mapNotNull null
            val scheduled = if (requested) decision(it)?.notice else null
            Finding(
                question?.getString("name") ?: it.getString("state"),
                it.textOrNull("unknown").orEmpty(),
                it.getJSONArray("basis").strings(),
                kind = scheduled?.kind,
                domain = id,
                reason = it.getString("reason"),
                suggestion =
                    if (question != null) it.getString("suggestion")
                    else scheduled?.text ?: it.optString("suggestion"),
                plannedAt =
                    scheduled?.let { notice ->
                        context.time.toLocalTime().minuteOfDay() + notice.delay
                    },
                adviceTitle = question?.getString("name"),
                actionable = scheduled != null || it.optBoolean("actionable", true),
                target = question?.textOrNull("target"),
                confidence =
                    Confidence.entries.firstOrNull { level ->
                        level.name == it.optString("confidence").uppercase()
                    },
            )
        }

    fun repair(): JSONObject? {
        val absent = expected.filter { observations[it]?.let(::complete) != true }
        val unpriced = meals.filter { estimates[it]?.isNull("low") != false }
        if (absent.isEmpty() && unpriced.isEmpty()) return null
        return JSONObject(context.payload.toString())
            .apply {
                if ("EXERCISE" !in absent) remove("afterWork")
                val basis = optJSONObject("domainBasis")
                for (id in domains - absent.toSet()) basis?.remove(id)
                put("missingDecisions", JSONArray(absent.filter(observations::containsKey)))
                put(
                    "adviceRequests",
                    JSONArray(questions.filterKeys { it in absent }.values.toList()),
                )
            }
            .put("requiredDomains", JSONObject(AI_DOMAINS.filterKeys { it in absent }))
            .put("mealIds", JSONArray(unpriced))
            .put("repair", true)
    }

    fun merge(first: JSONObject): JSONObject {
        if (expected.isNotEmpty()) first.put("assessments", JSONArray(observations.values.toList()))
        return first.put("mealEstimates", JSONArray(estimates.values.toList()))
    }
}
