package com.codezyu.dayplan

internal fun MealPart.priceKey(index: Int) =
    fingerprint(
        org.json
            .JSONArray()
            .put(index)
            .put(name)
            .put(org.json.JSONArray(items))
            .put(minute)
            .toString()
    )

/**
 * A single confirmed statement can contain several independently estimated meals. Row IDs remain
 * local. Only temporary M0, M1 ... names refer to them in a model turn.
 */
internal data class MealInput(
    val key: String,
    val event: CheckInEvent,
    val parts: List<MealPart>,
    val previousDay: Boolean,
    val partIndex: Int = 0,
) {
    val priceKey by lazy { parts.first().priceKey(partIndex) }
    val saved
        get() =
            if (event.data.energy != null || parts.size != 1) null
            else event.data.savedMeals[priceKey]

    val energy
        get() = event.data.energy ?: saved?.amount

    val needsEstimate
        get() = energy == null && parts.any { it.items.isNotEmpty() }

    val title
        get() =
            parts
                .map { it.name }
                .filter(String::isNotBlank)
                .distinct()
                .joinToString("、")
                .ifBlank { "未标餐次" }

    fun describe(minute: Int, age: Long): String {
        val timing = if (previousDay) "前一天" else "当天"
        val what =
            parts.joinToString("；") { part ->
                val offset =
                    part.minute
                        ?.let {
                            val minutes = minute - it + if (previousDay) DAY else 0
                            if (minutes >= 0) "约 $minutes 分钟前" else "时间待核对"
                        }
                        .orEmpty()
                InputMeaning.redact(part.name + offset + " " + part.items.joinToString("、"))
            }
        return "$timing · 记录于 $age 分钟前 · $what ${energy?.text?:"热量待估计"}。记录时刻不等于进食时刻。"
    }
}

internal fun mealInputs(today: List<CheckInEvent>, previous: List<CheckInEvent>): List<MealInput> =
    buildList {
        fun addEvent(event: CheckInEvent, prior: Boolean) {
            val groups = event.data.mealParts
            // A confirmed sum for the entire statement is one quantity, not a separate copy per
            // meal.
            if (event.data.energy != null) add(MealInput("M$size", event, groups, prior))
            else
                for ((index, part) in groups.withIndex()) add(
                    MealInput("M$size", event, listOf(part), prior, index)
                )
        }
        today.forEach { addEvent(it, false) }
        previous.forEach { addEvent(it, true) }
    }

internal data class MealAssessment(val input: MealInput, val estimate: EstimateMeal?) {
    val amount
        get() = estimate?.amount

    val line
        get() =
            input.title + " · " + (amount?.text ?: if (estimate != null) "份量不足，暂不能估算" else "已记食物")
}

internal fun Journal.assessedMeals(report: AnalysisResult?): List<MealAssessment> {
    val estimates = report?.mealEstimates.orEmpty().associateBy { it.id }
    return mealInputs
        .filter { it.needsEstimate || it.saved != null }
        .map { MealAssessment(it, it.saved ?: estimates[it.key]) }
}
