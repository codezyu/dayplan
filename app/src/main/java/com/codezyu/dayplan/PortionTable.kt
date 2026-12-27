package com.codezyu.dayplan

import kotlin.math.roundToInt

/** Reference servings from the HK Department of Health table linked in the user guide. */
internal object PortionTable {
    private data class Reference(
        val aliases: Set<String>,
        val units: String,
        val grams: Int,
        val kcal: Int,
    )

    private val foods =
        listOf(
            Reference(setOf("米饭", "白饭", "白米饭", "熟米饭"), "碗", 186, 242),
            Reference(setOf("糙米饭"), "碗", 195, 218),
            Reference(setOf("熟燕麦片", "燕麦粥"), "碗", 234, 166),
            Reference(setOf("白粥", "白米粥"), "", 100, 32),
            Reference(setOf("全麦面包", "全麦吐司"), "片", 28, 69),
            Reference(setOf("白面包", "白吐司"), "片", 25, 66),
            Reference(setOf("牛角包", "可颂"), "个只", 76, 260),
            Reference(setOf("鸡蛋", "水煮蛋", "水煮鸡蛋", "煮鸡蛋", "白煮蛋", "白煮鸡蛋", "熟鸡蛋"), "个只颗枚", 50, 78),
            Reference(setOf("蛋白", "鸡蛋白"), "个只枚", 33, 16),
            Reference(setOf("苹果"), "个只颗", 138, 72),
            Reference(setOf("香蕉"), "个根只", 118, 105),
            Reference(setOf("橙", "橙子"), "个只", 131, 62),
            Reference(setOf("豆腐"), "", 100, 76),
            Reference(setOf("去皮鸡胸肉", "去皮鸡胸"), "", 100, 114),
        )
    private val portion =
        Regex("""^(\d+(?:\.\d+)?|[一二两三四五六七八九十半]+)(公斤|千克|克|kg|g|碗|个|只|颗|枚|根|片)(?:的)?(.+)$""")
    private val reversed =
        Regex("""^(.+?)(\d+(?:\.\d+)?|[一二两三四五六七八九十半]+)(公斤|千克|克|kg|g|碗|个|只|颗|枚|根|片)$""")

    private data class Serving(val low: Double, val high: Double, val basis: String)

    private fun one(item: String): Serving? {
        val text = item.lowercase().removePrefix("约")
        val words = portion.matchEntire(text)?.groupValues
        val (num, unit, food) =
            if (words != null) Triple(words[1], words[2], words[3])
            else {
                val tail = reversed.matchEntire(text)?.groupValues ?: return null
                Triple(tail[2], tail[3], tail[1])
            }
        val row = foods.firstOrNull { food in it.aliases } ?: return null
        val n =
            if (num == "半") 0.5
            else num.toDoubleOrNull() ?: IntentParser.number(num)?.toDouble() ?: return null
        val grams =
            when (unit) {
                "kg",
                "公斤",
                "千克" -> n * 1000
                "g",
                "克" -> n
                in row.units -> n * row.grams
                else -> return null
            }
        fun energy(weight: Double) = weight * row.kcal / row.grams
        // A bowl is not a measured weight. The displayed bounds are explicit serving assumptions.
        if (unit == "碗" && "米饭" in row.aliases)
            return Serving(energy(n * 150), energy(n * 220), "$food 按每碗 150–220 克")
        return Serving(energy(grams), energy(grams), "$food 约 ${grams.roundToInt()} 克")
    }

    fun estimate(names: List<String>): MealEnergy? {
        if (names.isEmpty()) return null
        // Never return a partial total for an unrecognized dish or missing portion.
        val parts = names.map { one(it) ?: return null }
        val low = parts.sumOf { it.low }
        val high = parts.sumOf { it.high }
        if (high <= 0) return null
        val roundTo = if (low != high && low >= 50) 10 else 1
        return MealEnergy(
            (low / roundTo).roundToInt() * roundTo,
            (high / roundTo).roundToInt() * roundTo,
            AmountOrigin.REFERENCE,
            parts.joinToString("、") { it.basis } + if (low != high) "，未另计油和配菜" else "",
        )
    }
}
