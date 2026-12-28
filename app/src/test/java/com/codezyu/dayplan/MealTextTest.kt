package com.codezyu.dayplan

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class MealTextTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val date = LocalDate.of(2025, 5, 13)
    private val time = date.atTime(19, 1).atZone(zone).toInstant().toEpochMilli()
    private val words = "早上8点半块鸡排一根香蕉今天午餐二两米饭一份豆干炒牛肉一份番茄炒蛋"

    @Test
    fun separatesTimesQuantitiesAndUnpunctuatedMeals() {
        val draft = CheckInParser.parse(words)
        assertEquals(listOf("半块鸡排", "一根香蕉", "二两米饭", "一份豆干炒牛肉", "一份番茄炒蛋"), draft.foods)
        assertEquals(listOf("早餐", "午餐"), draft.mealParts.map { it.name })
        assertEquals(480, draft.mealParts.first().minute)
        assertNull(draft.mealParts.last().minute)
        assertNull(draft.energy)
        assertEquals(draft, CheckIn.decode(draft.encode()))
        val a = CheckInParser.parse("早上9点半吃了七颗樱桃")
        assertEquals(570, a.mealParts.single().minute)
        assertNull(a.energy)
    }

    @Test
    fun repricesOldFieldsWithoutRewritingOrCountingTwice() {
        val old = CheckIn(foods = listOf(words), meal = "早餐", waterMl = 320)
        val events = listOf(CheckInEvent(1, time, old))
        val journal = Journal(events, date, zone)
        assertEquals(listOf("早餐", "午餐"), journal.mealNames)
        assertEquals(1, journal.intake.count { it.kind == IntakeKind.FOOD })
        assertEquals(320, journal.intake.single { it.kind == IntakeKind.WATER }.amount)
        assertNull(old.energy)
        val correction = CheckInParser.parse("午餐吃了一个鸡蛋").copy(replacesMeal = 1)
        val changed = Journal(events + CheckInEvent(2, time + 1000, correction), date, zone)
        assertEquals(listOf("半块鸡排", "一根香蕉", "一个鸡蛋"), changed.meals.single().data.foods)
        assertEquals(1, changed.intake.count { it.kind == IntakeKind.FOOD })
        assertEquals(320, changed.intake.single { it.kind == IntakeKind.WATER }.amount)
    }

    @Test
    fun unsupportedItemsNeverMasqueradeAsACompleteTotal() {
        val data = CheckInParser.parse("今天午饭吃了一碗米饭和一份招牌炖肉")
        assertTrue(data.foods.contains("一份招牌炖肉"))
        val values = CheckInEvent(1, time, data).intake()
        assertTrue(values.any { it.unquantified })
        assertTrue(values.none { it.estimatedHigh != null })
        assertEquals(data, CheckIn.decode(data.encode()))
        assertEquals(420, CheckInParser.parse("午饭吃了鸡排合计420千卡").energy!!.low)
        assertTrue(CheckInParser.parse("早餐没吃，午餐还没吃").empty)
        assertTrue(CheckInParser.parse("明天早上8点打算吃一根香蕉").empty)
    }
}
