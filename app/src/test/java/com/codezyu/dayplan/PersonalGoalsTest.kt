package com.codezyu.dayplan

import org.junit.Assert.*
import org.junit.Test

class PersonalGoalsTest {
    @Test
    fun preciseAgeBodyUnitsAndActivityAffectMaintenanceButNotManualTargets() {
        val person = Measurements(1996, 175.0, 70.0, Sex.MALE)
        assertEquals(30, person.age(2026))
        assertEquals(2553, person.maintenance(2026))
        assertEquals(1700, person.waterReference(2026))
        val female = person.copy(sex = Sex.FEMALE)
        assertEquals(2195, female.maintenance(2026))
        assertEquals(1500, female.waterReference(2026))
        assertNotEquals(person.maintenance(2026), person.maintenance(2027))
        assertNull(person.copy(birthYear = 2008).maintenance(2026))
        assertNull(person.copy(heightCm = null).maintenance(2026))
        assertNull(person.copy(activity = UsualActivity.HIGH).waterReference(2026))
        assertEquals(
            4,
            UsualActivity.entries
                .map { person.copy(activity = it).maintenance(2026) }
                .distinct()
                .size,
        )
        val profile =
            Profile(
                measurements = person,
                waterGoalMl = 1730,
                foodLimitKcal = 2200,
                activeKcalGoal = 500,
            )
        assertEquals(profile, profileFrom(profile.json()))
        assertFalse(profile.forScheduler().has("measurements"))
        assertEquals(Age.ADULT.name, profile.forScheduler(2026).getString("age"))
        assertEquals(Profile(), profileFrom(Profile().json()))
    }

    @Test
    fun mealEstimatesOnlyCompareTheRecordedPartOfTheDay() {
        val unknown = Amount(null, null, 0, false, "未记录", unquantified = true)
        assertEquals("上限 1250 千卡", unknown.foodProgress(1250))
        val meals = unknown.copy(estimates = 1100..1500)
        assertEquals("可能超出 1250 千卡", meals.foodProgress(1250))
        assertEquals("已超出至少 100 千卡", meals.foodProgress(1000))
        assertNull(meals.foodProgress(null))
        assertFalse(meals.foodProgress(2000)!!.contains("还能"))
    }
}
