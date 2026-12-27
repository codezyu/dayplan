package com.codezyu.dayplan

import android.app.usage.UsageEvents.Event
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class DailyStateTest {
    @Test
    fun firstScreenAfterBootCanPrecedeStartupMarker() {
        val window = ScreenIntervals(0, 600000)
        window.accept(Event.SCREEN_INTERACTIVE, 0)
        window.accept(Event.DEVICE_SHUTDOWN, 60000)
        window.accept(Event.SCREEN_INTERACTIVE, 400000)
        window.accept(Event.DEVICE_STARTUP, 401000)
        window.accept(Event.SCREEN_NON_INTERACTIVE, 520000)
        assertEquals(listOf(0 to 60, 400 to 520), window.finish())
    }

    @Test
    fun phoneUnlocksExcludeLockscreenAndSleep() {
        val window = ScreenIntervals(10000L, 120000L)
        window.accept(Event.SCREEN_INTERACTIVE, 2000L)
        window.accept(Event.SCREEN_NON_INTERACTIVE, 30000L)
        window.accept(Event.KEYGUARD_SHOWN, 30500L)
        window.accept(Event.SCREEN_INTERACTIVE, 45000L)
        window.accept(Event.KEYGUARD_HIDDEN, 60000L)
        window.accept(Event.SCREEN_INTERACTIVE, 61000L)
        window.accept(Event.KEYGUARD_SHOWN, 70000L)
        window.accept(Event.SCREEN_NON_INTERACTIVE, 80000L)
        window.accept(Event.SCREEN_INTERACTIVE, 90000L)
        window.accept(Event.KEYGUARD_HIDDEN, 105000L)
        assertEquals(listOf(0 to 20, 50 to 60, 95 to 110), window.finish())
    }

    @Test
    fun foodAndWaterAreAlignedToTheSameTimeOfDay() {
        val now = LocalDateTime.of(2026, 12, 28, 12, 30)
        val zone = ZoneId.of("Asia/Shanghai")
        fun log(days: Long, hour: Int, amount: Int, manual: Boolean) =
            IntakeLog(
                now.minusDays(days).withHour(hour).atZone(zone).toInstant().toEpochMilli(),
                IntakeKind.WATER,
                amount,
                if (manual) 1L else null,
            )
        val data =
            DailyIntake(
                listOf(
                    log(0, 10, 250, true),
                    log(0, 11, 200, false),
                    log(1, 9, 180, false),
                    log(1, 10, 220, true),
                    log(1, 20, 400, true),
                    log(2, 10, 300, true),
                    log(3, 9, 250, true),
                    log(8, 6, 100, true),
                    log(0, 19, 350, true),
                ),
                now,
                zone,
            )
        val water = data.series(IntakeKind.WATER)
        val days = water.getJSONArray("days")
        assertEquals(29, days.length())
        assertEquals(100, days.getJSONArray(8).getJSONObject(0).getInt("amount"))
        assertEquals(2, days.getJSONArray(0).length())
        assertEquals(690, water.getInt("lastMinute"))
        assertEquals(2, days.getJSONArray(1).length())
        assertEquals(180, days.getJSONArray(1).getJSONObject(0).getInt("amount"))
        assertEquals(1, days.getJSONArray(3).length())
        assertEquals(0, days.getJSONArray(4).length())
        val food = data.series(IntakeKind.FOOD)
        assertTrue(food.isNull("lastMinute"))
        assertEquals(0, food.getJSONArray("days").getJSONArray(0).length())
    }

    @Test
    fun holidayEditsPreserveIndependentPreferences() {
        val old = Changes(noExercise = true, extraWork = 30, overtimeEnd = 1260, netMinutes = 300)
        val leave = old.withMode(DayMode.LEAVE)
        assertEquals(Changes(noExercise = true, workday = false), leave)
        val custom = leave.withMode(DayMode.SHIFT, Shift(840, 1020))
        assertEquals(custom, changesFrom(custom.json()))
        assertEquals(DayMode.SHIFT, custom.mode)
        assertEquals(Changes(noExercise = true), custom.withMode(DayMode.AUTO))
        val date = LocalDateTime.of(2027, 1, 1, 9, 0).toLocalDate()
        val parsed = IntentParser.parse("假期下午两点到五点加班", date, Profile(), Changes())
        assertEquals(Shift(840, 1020), parsed?.changes?.shift)
        assertEquals(
            Shift(840, 1080),
            IntentParser.parse("加班到下午六点", date, Profile(), custom)?.changes?.shift,
        )
    }
}
