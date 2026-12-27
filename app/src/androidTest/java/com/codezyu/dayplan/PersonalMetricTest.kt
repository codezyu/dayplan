package com.codezyu.dayplan

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PersonalMetricTest {
    private val day = LocalDate.of(2026, 12, 27)

    @Test
    fun bandSummariesUseActualDatesAndComparableSampleCounts() {
        val readings = buildList {
            add(BandDay(day, sleepMinutes = 360, restingHr = 63, hrv = 40, steps = 0))
            val nights = listOf(390, 405, 415, 420, 430, 440, 455)
            for ((index, age) in listOf(1L, 2L, 7L, 8L, 12L, 20L, 28L).withIndex()) {
                add(
                    BandDay(
                        day.minusDays(age),
                        sleepMinutes = nights[index],
                        restingHr = if (age <= 7) 60 else null,
                        hrv = if (age > 7) 43 else null,
                        steps = 7100,
                    )
                )
            }
            add(BandDay(day.plusDays(1), sleepMinutes = 520, restingHr = 80))
            add(BandDay(day.minusDays(29), sleepMinutes = 510, restingHr = 82))
        }
        val result =
            DailyEstimator().estimate(BandResult(BandAccess.CONNECTED, readings.reversed()), day)
        val stats = result.metrics.associateBy { it.key }
        assertEquals(setOf("SLEEP", "RESTHR", "HRV"), stats.keys)
        val sleep = stats.getValue("SLEEP")
        assertEquals(28, sleep.windowDays)
        assertEquals(7, sleep.samples)
        assertEquals(420, sleep.median)
        assertEquals(15, sleep.mad)
        assertEquals(-60, sleep.delta)
        assertEquals("分钟", sleep.unit)
        assertTrue(sleep.trend.contains("低 30"))
        assertEquals(result.baselineMinutes, sleep.median)
        assertEquals(result.delta, sleep.delta)
        val rest = stats.getValue("RESTHR")
        assertEquals(7, rest.windowDays)
        assertEquals(3, rest.samples)
        assertEquals(0, rest.mad)
        assertEquals(3, rest.delta)
        assertTrue(rest.trend.isEmpty())
        val hrv = stats.getValue("HRV")
        assertEquals(40, hrv.value)
        assertNull(hrv.median)
        assertNull(hrv.delta)
        assertFalse(result.signals.contains(Signal.STEPS))
    }
}
