package com.codezyu.dayplan

import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BodyModelTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val whenNow = LocalDateTime.of(2026, 12, 27, 11, 25)
    private val stamp = whenNow.atZone(zone).toInstant().toEpochMilli()

    private fun waterEvent(id: Long, minutesAgo: Long, text: String) =
        CheckInEvent(id, stamp - minutesAgo * 60000, CheckInParser.parse(text))

    @Test
    fun unknownWaterRefreshesTheClockAndARevisionKeepsTheOriginalTime() {
        val records =
            listOf(
                waterEvent(1, 195, "喝了250毫升水"),
                waterEvent(2, 95, "喝了200毫升水"),
                waterEvent(3, 10, "刚喝过水"),
            )
        val day = Journal(records, whenNow.toLocalDate(), zone)
        assertEquals(450, day.intake.sumOf { it.amount })
        assertTrue(day.lastUnknownDrink!!.data.drinkUnknown)
        val summary = DailyIntake(day.intake, whenNow, zone).series(IntakeKind.WATER)
        assertEquals(675, summary.getInt("lastMinute"))
        val correction = CheckInParser.parse("刚才那杯是300毫升", lastDrink = 3)
        assertEquals(correction, CheckIn.decode(correction.encode()))
        val updated =
            Journal(records + CheckInEvent(4, stamp, correction), whenNow.toLocalDate(), zone)
        assertEquals(3, updated.intake.size)
        assertEquals(750, updated.intake.sumOf { it.amount })
        assertEquals(stamp - 600000, updated.intake.single { it.amount == 300 }.ms)
        assertNull(updated.lastUnknownDrink)
        assertFalse(CheckInParser.parse("还没喝过水").drinkUnknown)
        assertFalse(CheckInParser.parse("准备喝水").drinkUnknown)
        assertEquals(250, CheckInParser.parse("喝了半瓶500毫升的水").waterMl)
        val model = InputMeaning("刚喝过水", day, true)
        val reply = model.parse(JSONObject("""{"drank":true,"waterMl":250}"""))!!
        assertTrue(reply.data.drinkUnknown)
        assertNull(reply.data.waterMl)
    }

    @Test
    fun exactTimesAreDistinctFromSubmissionAndRelativeCorrections() {
        val data = CheckInParser.parse("10:30 到 11:15 是线下会议")
        assertEquals(45, data.offlineMinutes)
        assertEquals(675, data.offlineEnd)
        val entry = CheckInEvent(1, stamp, CheckIn.decode(data.encode()))
        val ranges = Journal(listOf(entry), whenNow.toLocalDate(), zone).awayFromComputer(zone)
        assertEquals(630 * 60, ranges.getJSONArray(0).getInt(0))
        assertEquals(675 * 60, ranges.getJSONArray(0).getInt(1))
        assertEquals(45, CheckInParser.parse("刚才45分钟没看电脑").offlineMinutes)
        assertNull(CheckInParser.parse("明天45分钟线下会议").offlineMinutes)
        val past = waterEvent(2, 0, "09:50喝了200ml水")
        assertEquals(stamp - 95 * 60000, past.intake(zone).single().ms)
        assertFalse(CheckInParser.parse("想喝水").drinkUnknown)
    }

    @Test
    fun currentSleepinessAndEarlierReportsKeepTheirOwnMeaning() {
        val old = waterEvent(1, 24 * 60, "我有点恶心")
        val sleepy = waterEvent(2, 12, "我有点困")
        val clear = waterEvent(3, 2, "我现在挺清醒")
        val day = Journal(listOf(old, sleepy, clear), whenNow.toLocalDate(), zone)
        assertEquals(Feeling.ALERT, day.alertness()!!.change.kind)
        assertEquals(Feeling.NAUSEA, day.earlier.single().change.kind)
        assertFalse(day.holdActivity)
        assertTrue(day.active.none { it.change.kind == Feeling.SLEEPY })
        assertEquals(Feeling.DISTRACTED, CheckInParser.parse("有点难以集中").feelings.single().kind)
    }

    @Test
    fun cumulativeAmountUsesOnlyComparableClockAndDayType() {
        val date = whenNow.toLocalDate()
        val context = DayContext(480, false)
        val history =
            mapOf(
                date.minusDays(1) to DayContext(420, false),
                date.minusDays(2) to DayContext(480, true),
            )
        val values =
            DailyIntake(
                    listOf(
                        IntakeLog(stamp - 24 * 3600_000L - 40 * 60_000L, IntakeKind.WATER, 200),
                        IntakeLog(stamp - 24 * 3600_000L - 70 * 60_000L, IntakeKind.WATER, 100),
                        IntakeLog(stamp - 48 * 3600_000L - 70 * 60_000L, IntakeKind.WATER, 900),
                    ),
                    whenNow,
                    zone,
                    context,
                    history,
                )
                .series(IntakeKind.WATER)
                .getJSONArray("days")
        assertEquals(1, values.getJSONArray(1).length())
        assertEquals(100, values.getJSONArray(1).getJSONObject(0).getInt("amount"))
        assertEquals(0, values.getJSONArray(2).length())
        assertNull(Amount(null, 500, 8, false, "未知").display)
    }
}
