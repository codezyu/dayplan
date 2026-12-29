package com.codezyu.dayplan

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class DailyInputTest {
    private val today = LocalDate.of(2026, 12, 29)

    private fun parse(text: String) = DailyInput.parse(text, today, Profile(), { Changes() })

    @Test
    fun onePreviewSeparatesLunchFeelingAndAnEveningChange() {
        val entry = parse("中午吃了碗面，有点恶心，今晚加班到九点半")
        assertEquals("中午吃了碗面，有点恶心", entry.observation)
        assertEquals("午餐", entry.local.meal)
        assertEquals(listOf("碗面"), entry.local.foods)
        assertEquals(Feeling.NAUSEA, entry.local.feelings.single().kind)
        assertEquals(today, entry.edits.single().date)
        assertEquals(1290, entry.edits.single().changes.overtimeEnd)
    }

    @Test
    fun separateClocksDontTurnTwoMealsOrAnOfflinePeriodIntoAnAppointment() {
        assertTrue(parse("08:20 吃了两个鸡蛋，12:30 吃了碗米饭").edits.isEmpty())
        assertTrue(parse("10:30 到 11:30 没用电脑").edits.isEmpty())
        assertTrue(parse("今天有点累").edits.isEmpty())
        assertTrue(parse("我现在有点恶心").edits.isEmpty())
        assertEquals(300, parse("刚喝了300毫升水，明天请假").local.waterMl)
        assertEquals(today.plusDays(1), parse("刚喝了300毫升水，明天请假").edits.single().date)
    }

    @Test
    fun multipleDatesAndCalendarOnlyTextStayOutOfTheOptionalTextRequest() {
        val entry = parse("刚喝过水，下午三点到四点开会，今晚加班到九点半，明天休假")
        assertEquals("刚喝过水", entry.observation)
        assertTrue(entry.local.drinkUnknown)
        assertEquals(2, entry.edits.size)
        val updated = entry.edits.first().changes
        assertEquals(900, updated.events.single().start)
        assertEquals(1290, updated.overtimeEnd)
        assertEquals(false, entry.edits.last().changes.workday)
        assertTrue(parse("明天休假").observation.isBlank())
        assertTrue(parse("今晚加班到九点半").local.empty)
        assertEquals(1290, parse("今晚加班到九点半").edits.single().changes.overtimeEnd)
    }
}
