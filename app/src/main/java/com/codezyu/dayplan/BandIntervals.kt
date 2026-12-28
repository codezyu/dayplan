package com.codezyu.dayplan

/**
 * Compress all available samples into hourly windows only once per Band import. No location, app
 * name, absolute timestamp or raw series leaves the phone.
 */
internal fun intervalFacts(rows: List<BandSample>, start: Long): Map<Int, String> {
    val groups = sortedMapOf<Int, MutableMap<String, MutableList<Int>>>()
    for (row in rows) {
        if (row.t < start || row.metric !in metrics) continue
        val hour = ((row.t - start) / 3600).toInt()
        groups
            .getOrPut(hour) { linkedMapOf() }
            .getOrPut(row.metric) { mutableListOf() }
            .add(row.value.toInt())
    }
    return groups.mapValues { (_, items) ->
        items
            .map { (key, values) ->
                val value =
                    when (key) {
                        "steps",
                        "distance" -> values.sumOf { it.toLong() }.toString()
                        "energy" ->
                            java.math.BigDecimal.valueOf(values.sumOf { it.toLong() }, 3)
                                .stripTrailingZeros()
                                .toPlainString()
                        else -> "${values.min()}–${values.max()}/${values.average().toInt()}"
                    }
                "${metrics[key]} $value(${values.size})"
            }
            .joinToString(" ")
    }
}

private val metrics =
    mapOf(
        "steps" to "步",
        "hr" to "心率",
        "rest" to "静息",
        "spo2" to "血氧%",
        "stress" to "压力",
        "hrv" to "HRV",
        "score" to "睡眠评分",
        "energy" to "活动千卡",
        "distance" to "米",
    )
