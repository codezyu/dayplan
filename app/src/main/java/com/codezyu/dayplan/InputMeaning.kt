package com.codezyu.dayplan

import org.json.JSONArray
import org.json.JSONObject

internal data class Understood(val data: CheckIn, val question: String?)

/** A request only contains the previewed sentence and the related, local journal items. */
internal class InputMeaning(
    val text: String,
    private val journal: Journal,
    private val withHistory: Boolean,
    private val question: String? = null,
) {
    companion object {
        private val contacts =
            Regex(
                """(?i)https?://[^\s，。]+|[\w.+-]+@[\w.-]+\.\w+|(?:\+?86[- ]?)?1\d{2}[- ]?\d{4}[- ]?\d{4}|\d{6,}[Xx]?|(?:电话|身份证|微信号?|手机号|邮箱|详细地址|家庭住址|姓名|我叫|名字是|公司名)[是为:：]?[^\s，,。；;！!？?]+"""
            )
        private val location =
            Regex(
                """(?:我)?(?:和|跟|与|在)[^，,。；;！!？?\n]{1,24}?(?:一起|餐厅|公司|饭店|小区|咖啡店|大厦|学校|医院|街道|路口|号楼)(?=吃|喝|，|,|。|$)"""
            )

        fun redact(value: String) =
            location.replace(contacts.replace(value.trim(), "[已隐藏]"), "[已隐藏]")
    }

    private val meals = if (withHistory) journal.meals.take(3) else emptyList()
    private val active = if (withHistory) journal.active else emptyList()
    val payload: JSONObject
        get() =
            JSONObject().apply {
                put("text", redact(text))
                if (withHistory && !question.isNullOrBlank()) put("replyTo", redact(question))
                put(
                    "meals",
                    JSONArray(
                        meals.mapIndexed { i, m ->
                            JSONObject()
                                .put("id", "M$i")
                                .put("meal", m.data.meal)
                                .put("foods", JSONArray(m.data.foods.map(::redact)))
                        }
                    ),
                )
                put(
                    "active",
                    JSONArray(
                        active.mapIndexed { i, a ->
                            JSONObject()
                                .put("id", "S$i")
                                .put("name", redact(a.change.name))
                                .put("kind", a.change.kind.name)
                        }
                    ),
                )
            }

    fun parse(response: JSONObject): Understood? =
        runCatching {
                val local =
                    CheckInParser.parse(
                        text,
                        active.map { it.change.kind }.toSet(),
                        journal.lastUnknownDrink?.id,
                    )
                val names = response.optJSONArray("foods").strings().map(::redact)
                val groups =
                    response.optJSONArray("parts").validRows().mapNotNull { row ->
                        val items = row.optJSONArray("items").strings().map(::redact)
                        if (items.isEmpty()) return@mapNotNull null
                        val label = redact(row.optString("name"))
                        val minute =
                            row.whole("minute")?.takeIf { it in 0 until DAY }
                                ?: local.parts.singleOrNull { it.name == label }?.minute
                        MealPart(label, items, minute)
                    }
                val parts =
                    when {
                        groups.isNotEmpty() -> groups
                        names == local.foods -> local.parts
                        else -> emptyList()
                    }
                val foods = if (parts.isNotEmpty()) parts.flatMap { it.items } else names
                val mealId = response.textOrNull("correctMeal")
                val original = meals.withIndex().firstOrNull { "M" + it.index == mealId }?.value
                if (mealId != null && original == null) return null
                val range = response.optJSONArray("estimatedKcal")
                val explicit = local.energy?.takeIf { !it.estimated }
                val ai =
                    if (foods.isNotEmpty() && parts.size <= 1 && range?.length() == 2) {
                        val low = range.getInt(0)
                        val high = range.getInt(1)
                        if (low >= 0 && high >= low && high > 0)
                            MealEnergy(
                                low,
                                high,
                                AmountOrigin.AI,
                                redact(response.textOrNull("basis").orEmpty()),
                            )
                        else null
                    } else null
                val energy = explicit ?: ai
                if (original != null && foods.isEmpty() && energy == null) return null
                val changes =
                    response
                        .optJSONArray("feelings")
                        .objects()
                        .mapNotNull { item ->
                            val quote = item.textOrNull("quote") ?: return@mapNotNull null
                            if (!redact(text).contains(quote)) return@mapNotNull null
                            val previous =
                                active
                                    .withIndex()
                                    .firstOrNull { "S" + it.index == item.textOrNull("target") }
                                    ?.value
                                    ?.change
                            val kind =
                                previous?.kind
                                    ?: Feeling.entries.firstOrNull {
                                        it.name == item.optString("kind")
                                    }
                                    ?: Feeling.OTHER
                            val degree = Degree.valueOf(item.getString("degree"))
                            val name =
                                previous?.subject
                                    ?: if (kind == Feeling.OTHER)
                                        redact(item.textOrNull("name") ?: quote)
                                    else ""
                            val change = FeelingChange(kind, degree, name)
                            if (change.resolved && active.none { it.change.key == change.key }) null
                            else change
                        }
                        .distinctBy { it.key }
                val ml =
                    local.waterMl
                        ?: response.whole("waterMl")?.takeIf { it > 0 && !local.drinkUnknown }
                val entry =
                    CheckIn(
                        foods,
                        energy,
                        ml,
                        changes,
                        parts
                            .map { it.name }
                            .filter(String::isNotBlank)
                            .distinct()
                            .joinToString("、")
                            .ifBlank {
                                response.textOrNull("meal")?.let(::redact)
                                    ?: original?.data?.meal.orEmpty()
                            },
                        response.optJSONArray("wishes").strings().map(::redact),
                        original?.id,
                        drinkUnknown =
                            ml == null && (local.drinkUnknown || response.optBoolean("drank")),
                        replacesDrink = local.replacesDrink,
                        offlineEnd = local.offlineEnd,
                        parts = parts,
                        drinkMinute = local.drinkMinute,
                        offlineMinutes =
                            local.offlineMinutes
                                ?: response.whole("offlineMinutes")?.takeIf { it in 1..DAY },
                    )
                Understood(entry, response.textOrNull("question"))
            }
            .getOrNull()
}
