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

    @Test
    fun aiIntakeRetainsSeparateMealsAndTimesEvenWhenFoodsAreReworded() {
        val entry =
            InputMeaning("八点早餐两片吐司，午餐一碗汤面", Journal(emptyList(), date, zone), true)
                .parse(
                    org.json.JSONObject(
                        """{"foods":["吐司","汤面"],"parts":[{"name":"早餐","minute":480,"items":["吐司两片"]},{"name":"午餐","minute":null,"items":["一碗汤面"]}],"estimatedKcal":[450,600]}"""
                    )
                )!!
                .data
        assertNull(entry.energy)
        assertEquals(listOf("吐司两片", "一碗汤面"), entry.foods)
        val journal =
            Journal(listOf(CheckInEvent(1, time, CheckIn.decode(entry.encode()))), date, zone)
        assertEquals(listOf("早餐", "午餐"), journal.mealInputs.map { it.title })
        assertEquals(listOf(480, null), journal.mealInputs.map { it.parts.single().minute })
        assertTrue(journal.mealInputs.all { it.needsEstimate })
    }

    @Test
    fun pricedMealsSurviveNewEventsCorrectionsReorderingAndUndo() {
        val original = CheckInEvent(7, time, CheckInParser.parse("早餐一杯牛奶午餐两个包子"))
        val first = Journal(listOf(original), date, zone)
        val report =
            AnalysisResult(
                emptyList(),
                Finding("test", "", emptyList()),
                ActionKind.REST,
                emptyList(),
                Delivery.IN_APP,
                null,
                emptyList(),
                emptyMap(),
                mealEstimates =
                    listOf(EstimateMeal("M0", 110, 170, "按一杯"), EstimateMeal("M1", 300, 440, "按两个")),
            )
        val row = first.pricedRows(report).single()
        val priced = row.copy(data = CheckIn.decode(row.data.encode()))
        val newDinner = CheckInEvent(8, time + 60_000, CheckInParser.parse("晚餐一碗汤面"))
        val next = Journal(listOf(priced, newDinner), date, zone)
        assertEquals(listOf(true, false, false), next.mealInputs.map { it.needsEstimate })
        assertEquals(listOf(null, 110, 300), next.assessedMeals(null).map { it.amount?.low })
        assertEquals(410, next.intake.sumOf { it.amount })
        assertEquals(610, next.intake.sumOf { it.estimatedHigh ?: 0 })
        val correction =
            CheckInEvent(9, time + 120_000, CheckInParser.parse("午餐一碗米饭").copy(replacesMeal = 7))
        val amended = Journal(listOf(priced, newDinner, correction), date, zone)
        assertEquals(listOf(null, 110, null), amended.assessedMeals(null).map { it.amount?.low })
        val corrected =
            amended
                .pricedRows(
                    report.copy(mealEstimates = listOf(EstimateMeal("M2", 160, 240, "按一碗")))
                )
                .single()
        assertEquals(
            160,
            Journal(listOf(corrected, correction), date, zone).mealInputs.last().energy?.low,
        )
        val undo = Journal(listOf(corrected), date, zone)
        assertEquals(listOf(110, 300), undo.assessedMeals(null).map { it.amount?.low })
        assertEquals(410, undo.intake.sumOf { it.amount })
    }

    @Test
    fun separateIdsForEachMealWithoutInventingAnExtraMealOrReusingYesterday() {
        val journal =
            Journal(
                listOf(
                    CheckInEvent(5, time, CheckInParser.parse("早餐一杯牛奶午餐两个包子")),
                    CheckInEvent(6, time - 86400000, CheckInParser.parse("晚饭一份咖喱饭")),
                    CheckInEvent(7, time - 2 * 86400000, CheckInParser.parse("早餐鸡蛋")),
                ),
                date,
                zone,
            )
        assertEquals(listOf("早餐", "午餐", "晚餐"), journal.mealInputs.map { it.title })
        assertEquals(listOf("M0", "M1", "M2"), journal.mealInputs.map { it.key })
        val report =
            AnalysisResult(
                emptyList(),
                Finding("待复核", "", emptyList()),
                ActionKind.REST,
                emptyList(),
                Delivery.IN_APP,
                null,
                emptyList(),
                emptyMap(),
                mealEstimates =
                    listOf(EstimateMeal("M0", 60, 130, "估算"), EstimateMeal("M2", 400, 480, "昨日")),
            )
        val estimates = journal.assessedMeals(report)
        assertEquals(60, estimates.first().amount!!.low)
        assertNull(estimates[1].amount)
        assertTrue(estimates.last().input.previousDay)
        assertEquals(1, estimates.count { it.amount != null && !it.input.previousDay })
        val measured =
            Journal(listOf(CheckInEvent(1, time, CheckInParser.parse("午饭一碗面 共计410千卡"))), date, zone)
        assertFalse(measured.mealInputs.single().needsEstimate)
    }
}
