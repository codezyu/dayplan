package com.codezyu.dayplan

import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CheckInTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val date = LocalDateTime.of(2026, 12, 27, 19, 10)
    private val now = date.atZone(zone).toInstant().toEpochMilli()
    private val meal = "今晚吃了一碗米饭和两个鸡蛋，现在有点恶心"

    private fun journal(vararg events: CheckInEvent) =
        Journal(events.toList(), date.toLocalDate(), zone)

    @Test
    fun repliesOnlyIncludeTheSelectedQuestionWhenSharingIsEnabled() {
        val prompt = "可以把晚餐提前吗？"
        val yes = InputMeaning("可以", journal(), true, prompt)
        assertEquals(prompt, yes.payload.getString("replyTo"))
        assertFalse(InputMeaning("可以", journal(), false, prompt).payload.has("replyTo"))
        assertFalse(InputMeaning("可以", journal(), true).payload.has("replyTo"))
        val answer = yes.parse(JSONObject("""{"wishes":["想提前吃晚餐"]}"""))!!.data
        assertEquals("想提前吃晚餐", answer.preferences.single())
        assertTrue(answer.foods.isEmpty())
        assertNull(answer.energy)
    }

    @Test
    fun dinnerIsNotTheCauseOfAFeeling() {
        val entry = CheckInParser.parse(meal)
        assertEquals(listOf("一碗米饭", "两个鸡蛋"), entry.foods)
        assertEquals("晚餐", entry.meal)
        assertEquals(350, entry.energy!!.low)
        assertEquals(440, entry.energy.high)
        assertEquals(398, PortionTable.estimate(listOf("186克米饭", "两个鸡蛋"))!!.low)
        assertEquals(AmountOrigin.REFERENCE, entry.energy.origin)
        assertEquals(FeelingChange(Feeling.NAUSEA, Degree.MILD), entry.feelings.single())
        assertEquals(entry, CheckIn.decode(entry.encode()))
        assertFalse(entry.encode().contains(meal))
    }

    @Test
    fun measuredWaterAndConsumptionAreSeparate() {
        for (text in listOf("喝了300毫升水", "水300ml", "喝水 300 ml", "刚喝了0.3升水")) {
            val entry = CheckInParser.parse(text)
            assertEquals(text, 300, entry.waterMl)
            assertTrue(text, entry.foods.isEmpty())
        }
        val entry = CheckInParser.parse("吃了一个苹果，共计80千卡，喝了250ml水")
        assertEquals(250, entry.waterMl)
        assertEquals(MealEnergy(80, 80, AmountOrigin.USER), entry.energy)
        assertNull(PortionTable.estimate(listOf("一碗米饭", "火锅")))
        assertNull(PortionTable.estimate(listOf("鸡蛋炒饭")))
    }

    @Test
    fun doNotInventReportsOrMeals() {
        for (s in
            listOf(
                "我没吃午餐",
                "明晚吃一碗米饭",
                "今晚打算吃牛肉面",
                "我没有恶心",
                "我不觉得恶心",
                "朋友说很恶心",
                "昨天头晕",
                "想喝300毫升水",
                "今晚吃什么",
                "还没吃苹果",
            )) {
            assertTrue(s, CheckInParser.parse(s).empty)
        }
        assertTrue(CheckInParser.parse("还想吃甜的").foods.isEmpty())
        val x = CheckInParser.parse("有点饿，能等到晚饭，眼睛也有点酸")
        assertEquals(setOf(Feeling.HUNGER, Feeling.EYES), x.feelings.map { it.kind }.toSet())
        assertTrue(x.foods.isEmpty())
        assertEquals(listOf("可以等到用餐"), x.preferences)
    }

    @Test
    fun anUpdateCanResolveOnlyOneIssue() {
        val original = CheckInEvent(1, now, CheckInParser.parse("$meal，眼睛也有点酸，喝了200毫升水"))
        val active = journal(original).active.map { it.change.kind }.toSet()
        val next = CheckInEvent(2, now + 10, CheckInParser.parse("不恶心了，但眼睛好些了", active))
        val day = journal(next, original)
        assertEquals(Feeling.EYES, day.active.single().change.kind)
        assertEquals(Degree.EASING, day.active.single().change.degree)
        assertFalse(day.holdActivity)
        assertTrue(journal(original).holdActivity)
        val update =
            CheckInEvent(3, now + 20, CheckInParser.parse("吃了一碗米饭和一个鸡蛋").copy(replacesMeal = 1))
        val changed = journal(original, next, update)
        assertEquals(270, changed.intake.single { it.kind == IntakeKind.FOOD }.amount)
        assertEquals(200, changed.intake.single { it.kind == IntakeKind.WATER }.amount)
        assertEquals(350, day.intake.single { it.kind == IntakeKind.FOOD }.amount)
        assertEquals(1, changed.meals.size)
        assertTrue(Journal(listOf(original), date.plusDays(1).toLocalDate(), zone).active.isEmpty())
    }

    @Test
    fun semanticResponseIsADraftWithProvenance() {
        val input = InputMeaning(meal, journal(), true)
        val reply =
            JSONObject(
                """{"foods":["一碗米饭","两个鸡蛋"],"estimatedKcal":[350,440],"basis":"按熟蛋计算","feelings":[{"kind":"NAUSEA","degree":"MILD","quote":"有点恶心"},{"kind":"DIZZY","degree":"PRESENT","quote":"头晕"}]}"""
            )
        val entry = input.parse(reply)!!.data
        assertEquals(AmountOrigin.AI, entry.energy!!.origin)
        assertEquals(440, entry.energy.high)
        assertEquals(Feeling.NAUSEA, entry.feelings.single().kind)
        assertEquals(350, CheckInEvent(1, now, entry).intake().single().amount)
        assertEquals(440, CheckInEvent(1, now, entry).intake().single().estimatedHigh)
        assertEquals(
            720,
            InputMeaning("这餐一共720千卡", journal(), true).parse(reply)!!.data.energy!!.high,
        )
        val prior = journal(CheckInEvent(1, now, entry))
        val fix = InputMeaning("鸡蛋其实只吃一个", prior, true)
        val result = fix.parse(JSONObject("""{"foods":["一碗米饭","一个鸡蛋"],"correctMeal":"M0"}"""))!!
        assertEquals(1L, result.data.replacesMeal)
        assertEquals(270, result.data.energy!!.low)
        val privateText =
            InputMeaning("我叫张三，手机号码13800000000，联系a@b.com，有点饿", prior, false).payload.toString()
        listOf("张三", "13800000000", "a@b.com", "鸡蛋", "恶心").forEach {
            assertFalse(it, privateText.contains(it))
        }
    }
}
