package com.codezyu.dayplan

import org.json.JSONObject

internal val Block.mealName: String?
    get() =
        when (kind) {
            Kind.BREAKFAST -> "早餐"
            Kind.LUNCH -> "午餐"
            Kind.DINNER -> "晚餐"
            else -> null
        }

/** These describe only ingredients explicitly present in the confirmed list. */
internal val Journal.foodGroups: List<String>
    get() {
        val items = meals.flatMap { it.data.foods }
        return buildList {
            fun group(label: String, pattern: String) {
                val re = Regex(pattern)
                if (items.any(re::containsMatchIn)) add(label)
            }
            group("主食", "米饭|白饭|面包|面条|面粉|馒头|面饼|米线|红薯|土豆|燕麦|粥|吐司")
            group("肉蛋豆奶", "肉|鸡|牛排|鱼|虾|蛋|豆干|豆腐|香干|豆浆|牛奶|酸奶")
            group("蔬菜", "蔬菜|青菜|生菜|黄瓜|西兰花|花椰菜|番茄|西红柿|白菜|菠菜|蘑菇|芹菜|胡萝卜")
            group("水果", "苹果|香蕉|车厘子|樱桃|橙子|葡萄|草莓|西瓜|梨子")
        }
    }

/** A single confirmation may describe more than one meal. Times are only taken from the text. */
internal data class MealPart(val name: String, val items: List<String>, val minute: Int? = null) {
    val heading
        get() = listOfNotNull(name.ifBlank { null }, minute?.clock()).joinToString(" ")

    val description
        get() =
            listOf(heading, items.joinToString("、")).filter { it.isNotBlank() }.joinToString(" · ")

    fun json() =
        JSONObject().put("name", name).put("items", org.json.JSONArray(items)).put("minute", minute)

    companion object {
        fun decode(o: JSONObject) =
            MealPart(o.optString("name"), o.optJSONArray("items").strings(), o.whole("minute"))
    }
}

internal object MealText {
    private val heading = Regex("""(?:今天|今日)?(?:早餐|早饭|早上|今早|中午|午餐|午饭|晚饭|晚餐|今晚|晚上|夜宵|加餐|下午茶)""")
    private val time =
        Regex(
            """(?:早上|上午|中午|下午|晚上|今早|今晚)?(?:[01]?\d|2[0-3])(?:[:：][0-5]\d|点(?:半(?!个|份|块|只|两|杯|碗|盒|片|盘|瓶|斤|根)|[0-5]?\d分)?)"""
        )
    private val portion =
        Regex(
            """(?:\d+(?:\.\d+)?|[一二两三四五六七八九十百半]+)(?:公斤|千克|毫升|公克|市两|克|斤|两|kg|ml|g|碗|个|只|颗|枚|粒|根|片|块|杯|盘|盒|份)"""
        )
    private val clockDigits = Regex("""\d+""")

    /** Insert a boundary only between food quantities, not inside 十一个 or 120克. */
    fun separate(value: String): List<String> {
        val split = mutableListOf<String>()
        var from = 0
        var end = 0
        for (mark in portion.findAll(value)) {
            if (mark.range.first > from && mark.range.first > end) {
                val left = value.substring(from, mark.range.first)
                if (left.isNotBlank() && end > from) {
                    split += left
                    from = mark.range.first
                }
            }
            end = mark.range.last + 1
        }
        split += value.substring(from)
        return split.filter(String::isNotBlank)
    }

    fun label(value: String) =
        when {
            "早" in value -> "早餐"
            "午" in value && "茶" !in value -> "午餐"
            "晚" in value -> "晚餐"
            "夜宵" in value -> "夜宵"
            else -> "加餐"
        }

    fun sections(text: String): List<String> {
        val tags = heading.findAll(text).toList()
        if (tags.size < 2) return listOf(text)
        val result = mutableListOf<String>()
        var from = 0
        var prev = tags.first()
        for (tag in tags.drop(1)) {
            val prefix = text.substring(prev.range.last + 1, tag.range.first)
            if (
                label(tag.value) != label(prev.value) &&
                    prefix.isNotBlank() &&
                    !prefix.endsWith("等到") &&
                    !prefix.endsWith("还没吃") &&
                    !prefix.endsWith("没吃") &&
                    !prefix.endsWith("不吃") &&
                    !prefix.endsWith("打算吃")
            ) {
                result += text.substring(from, tag.range.first)
                from = tag.range.first
            }
            prev = tag
        }
        result += text.substring(from)
        return result
    }

    // "9点半个苹果" means half an apple at 09:00, while "9点半吃了" means 09:30.
    fun cleanPrefix(text: String): String {
        val h = heading.find(text)
        val mark = time.find(text)
        val clean =
            if (mark != null && mark.range.first <= 8) text.removeRange(mark.range) else text
        if (h == null || h.range.first > 3) return clean
        val rest = clean.replaceFirst(h.value, "").trimStart('：', ':', '，', ',')
        if (
            rest.isBlank() ||
                !(portion.containsMatchIn(rest) || rest.startsWith("吃") || rest.startsWith("喝"))
        )
            return clean
        return label(h.value) + rest
    }

    fun minute(text: String): Int? {
        val m = time.find(text)?.takeIf { it.range.first <= 8 } ?: return null
        val nums = clockDigits.findAll(m.value).map { it.value.toInt() }.toList()
        val hour = nums.first()
        val min = nums.getOrNull(1) ?: if (m.value.endsWith("半")) 30 else 0
        val pm =
            hour in 1..11 &&
                (text.take(m.range.last + 1).let {
                    "下午" in it || "晚" in it || ("午" in it && hour <= 3)
                })
        return (hour + if (pm) 12 else 0) * 60 + min
    }

    /** Keep previously confirmed food fields intact on disk. Re-evaluate only unpriced items. */
    fun fromSaved(source: CheckIn): CheckIn {
        if (source.foods.isEmpty() || source.energy != null || source.parts.isNotEmpty())
            return source
        val groups = CheckInParser.mealParts(source.foods.joinToString("、"), source.meal)
        if (groups.isEmpty()) return source
        val names = groups.flatMap { it.items }
        return source.copy(
            foods = names,
            parts = groups,
            meal = groups.map { it.name }.filter(String::isNotBlank).distinct().joinToString("、"),
            energy = null,
        )
    }
}

/** Editing a named meal within one multi-meal report must leave the other food intact. */
internal fun CheckIn.withMealCorrection(correction: CheckIn): CheckIn {
    val partsBefore = mealParts
    val replacement = correction.mealParts.singleOrNull()
    if (
        partsBefore.size > 1 &&
            replacement != null &&
            replacement.name.isNotBlank() &&
            partsBefore.count { it.name == replacement.name } == 1
    ) {
        val updated =
            partsBefore.map {
                if (it.name == replacement.name)
                    replacement.copy(minute = replacement.minute ?: it.minute)
                else it
            }
        val items = updated.flatMap { it.items }
        return copy(foods = items, energy = null, parts = updated)
    }
    return copy(
        foods = correction.foods,
        energy = correction.energy,
        meal = correction.meal,
        parts = correction.parts,
    )
}
