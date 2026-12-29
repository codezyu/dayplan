package com.codezyu.dayplan

import kotlin.math.roundToInt
import org.json.JSONObject

enum class Sex(val label: String) {
    MALE("男"),
    FEMALE("女"),
}

enum class UsualActivity(val label: String) {
    INACTIVE("久坐为主"),
    LOW("轻活动"),
    ACTIVE("活跃"),
    HIGH("高活动量"),
}

/** Local inputs to the adult energy requirement equations. All dimensions are explicit. */
data class Measurements(
    val birthYear: Int? = null,
    val heightCm: Double? = null,
    val weightKg: Double? = null,
    val sex: Sex? = null,
    val activity: UsualActivity = UsualActivity.INACTIVE,
) {
    fun age(year: Int) = birthYear?.let { year - it }

    fun ageGroup(year: Int, fallback: Age): Age {
        val age = age(year) ?: return fallback
        return when {
            age < 18 -> Age.UNKNOWN
            age <= 60 -> Age.ADULT
            age <= 64 -> Age.MATURE
            else -> Age.SENIOR
        }
    }

    // Chinese Dietary Guidelines 2022, beverages in mild conditions and low activity.
    fun waterReference(year: Int): Int? {
        if ((age(year) ?: 0) < 18 || activity !in setOf(UsualActivity.INACTIVE, UsualActivity.LOW))
            return null
        return when (sex) {
            Sex.MALE -> 1700
            Sex.FEMALE -> 1500
            null -> null
        }
    }

    // 2023 DRI adult EER (kcal/day). This includes activity. Do not add tracker calories again.
    fun maintenance(year: Int): Int? {
        val a = age(year)?.takeIf { it >= 19 } ?: return null
        val h = heightCm?.takeIf { it > 0 && it.isFinite() } ?: return null
        val w = weightKg?.takeIf { it > 0 && it.isFinite() } ?: return null
        val kcal =
            when (sex) {
                Sex.MALE ->
                    when (activity) {
                        UsualActivity.INACTIVE -> 753.07 - 10.83 * a + 6.50 * h + 14.10 * w
                        UsualActivity.LOW -> 581.47 - 10.83 * a + 8.30 * h + 14.94 * w
                        UsualActivity.ACTIVE -> 1004.82 - 10.83 * a + 6.52 * h + 15.91 * w
                        UsualActivity.HIGH -> -517.88 - 10.83 * a + 15.61 * h + 19.11 * w
                    }
                Sex.FEMALE ->
                    when (activity) {
                        UsualActivity.INACTIVE -> 584.90 - 7.01 * a + 5.72 * h + 11.71 * w
                        UsualActivity.LOW -> 575.77 - 7.01 * a + 6.60 * h + 12.14 * w
                        UsualActivity.ACTIVE -> 710.25 - 7.01 * a + 6.54 * h + 12.34 * w
                        UsualActivity.HIGH -> 511.83 - 7.01 * a + 9.07 * h + 12.56 * w
                    }
                null -> return null
            }
        return kcal.roundToInt().takeIf { it > 0 }
    }

    internal fun json() =
        JSONObject()
            .put("birthYear", birthYear)
            .put("heightCm", heightCm)
            .put("weightKg", weightKg)
            .put("sex", sex?.name)
            .put("activity", activity.name)

    companion object {
        internal fun read(o: JSONObject?) =
            Measurements(
                o?.whole("birthYear"),
                o?.optDouble("heightCm")?.takeIf { it.isFinite() },
                o?.optDouble("weightKg")?.takeIf { it.isFinite() },
                Sex.entries.find { it.name == o?.optString("sex") },
                UsualActivity.entries.find { it.name == o?.optString("activity") }
                    ?: UsualActivity.INACTIVE,
            )
    }
}

internal fun DailyBoard.waterProgress(minimum: Int?): String? {
    minimum ?: return null
    val known = water.recorded ?: 0
    return when {
        known >= minimum -> "已达 $minimum 毫升"
        water.unquantified -> "目标 $minimum 毫升"
        else -> "距目标 ${minimum-known} 毫升"
    }
}

internal fun Amount.foodProgress(limit: Int?): String? {
    limit ?: return null
    val range = estimates ?: recorded?.let { it..it }
    return when {
        range == null -> "上限 $limit 千卡"
        range.first > limit -> "已超出至少 ${range.first-limit} 千卡"
        range.last > limit -> "可能超出 $limit 千卡"
        range.first == limit -> "已达上限 $limit 千卡"
        else -> "上限 $limit 千卡"
    }
}
