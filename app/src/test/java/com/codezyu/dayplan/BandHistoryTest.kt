package com.codezyu.dayplan

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class BandHistoryTest {
    private val date = LocalDate.of(2025, 6, 15)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val start = date.atStartOfDay(zone).toEpochSecond()
    private val sync = (start + 20 * 3600) * 1000
    private val stamp = BandStamp(sync + 45000, sync, sync + 12000, 0L)

    private fun at(minute: Int) = start + minute * 60L

    private fun point(minute: Int, key: String, value: Long) = BandSample(at(minute), key, value)

    private fun stage(from: Int, to: Int, phase: Int, source: Int = 2) =
        BandSample(at(from), "stage", at(to), source, phase)

    private fun history(vararg rows: BandSample) =
        bandHistory(date, zone, rows.sortedBy { it.t }, stamp.copy(count = rows.size.toLong()))

    @Test
    fun modelAndDailySummaryUseKilocaloriesWithoutAddingDailyCounters() {
        val rows =
            listOf(
                point(2, "energy", 1565),
                point(4, "energy", 2935),
                point(61, "energy", 8431),
                point(64, "total_energy", 800000),
            )
        val hours = intervalFacts(rows, start)
        assertEquals("活动千卡 4.5(2)", hours[0])
        assertEquals("活动千卡 8.431(1)", hours[1])
        assertEquals(12, history(*rows.toTypedArray()).first().energyKcal)
    }

    @Test
    fun dailyCaloriesAreConvertedOnlyAfterSummingAndCountersAreNotAddedTwice() {
        val rows =
            history(
                point(0, "steps", 335),
                point(1, "energy", 20990),
                point(2, "energy", 39999),
                point(3, "energy", 40123),
                point(4, "energy", 39296),
                point(5, "total_steps", 3950),
                point(6, "total_steps", 3520),
                point(7, "total_energy", 5000),
                point(-3, "total_energy", 155),
                point(-2, "total_steps", 30),
                point(-1, "steps", 51),
                point(-1442, "steps", 0),
                point(-1441, "energy", 0),
            )
        assertEquals(140, rows[0].energyKcal)
        assertEquals(3520, rows[0].steps)
        assertEquals(at(4) * 1000, rows[0].activitySampleMs)
        assertNull(rows[0].activeMinutes)
        assertEquals(51, rows[1].steps)
        assertNull(rows[1].energyKcal)
        assertEquals(0, rows[2].steps)
        assertEquals(0, rows[2].energyKcal)
        assertNull(rows[2].lastStepMs)
        assertEquals(at(-1441) * 1000, rows[2].activitySampleMs)
        assertNull(rows[3].steps)
        assertNull(rows[3].energyKcal)
        assertNull(rows[3].activitySampleMs)
    }

    @Test
    fun crossMidnightSleepUsesTheWinningStagesAndIntervalPulseOnTheWakeDate() {
        val days =
            history(
                stage(-60, 120, 0, 0),
                stage(-60, 120, 1, 1),
                stage(-55, -25, 3),
                stage(-30, -20, 2),
                stage(0, 10, 4),
                stage(150, 175, 5),
                stage(185, 215, 1),
                stage(600, 610, 5),
                point(-60, "hr", 52),
                point(-25, "hr", 61),
                point(50, "hr", 64),
                point(120, "hr", 90),
                point(121, "hr", 255),
                point(122, "hr", 0),
                point(0, "rest", 62),
                point(0, "active", 5),
                point(0, "hrv", 35),
                point(1, "rest", 63),
                point(5, "steps", 61),
                point(10, "steps", 0),
                point(15, "energy", 6234),
                point(23, "distance", 1),
                point(120, "hrv", 40),
                point(300, "stress", 32),
                point(301, "stress", 35),
                point(400, "spo2", 98),
                point(401, "spo2", 97),
            )
        assertEquals(
            BandDay(
                date = date,
                sleepStart = at(-60) * 1000,
                sleepEnd = at(120) * 1000,
                sleepMinutes = 170,
                steps = 61,
                activeMinutes = 5,
                lastSync = sync,
                restingHr = 63,
                nightHr = 59,
                stress = 34,
                hrv = 38,
                spo2 = 98,
                deepMinutes = 25,
                lightMinutes = 135,
                remMinutes = 10,
                awakeMinutes = 10,
                napMinutes = 35,
                energyKcal = 6,
                latestHr = 90,
                latestHrMs = at(120) * 1000,
                lastStepMs = at(5) * 1000,
                activitySampleMs = at(23) * 1000,
                timedAccess = true,
            ),
            days.first(),
        )
        assertNull(days[1].sleepMinutes)
        assertEquals(61, days[1].latestHr)
    }

    @Test
    fun unobservedGapsDoNotCountAsSleepAndUnspecifiedStagesStayUnknown() {
        val today = history(stage(0, 60, 1), stage(150, 180, 2), stage(271, 351, 3)).first()
        assertEquals(90, today.sleepMinutes)
        assertEquals(at(180) * 1000, today.sleepEnd)
        assertNull(today.deepMinutes)
        val partial = history(stage(-30, 30, 0, 0), stage(-20, 30, 3), point(-10, "hr", 55)).first()
        assertNull(partial.sleepMinutes)
        assertEquals(50, partial.deepMinutes)
        assertEquals(55, partial.nightHr)
        assertNull(partial.latestHr)
        assertNull(partial.latestHrMs)
    }

    @Test
    fun localDayBoundariesHandleDaylightSavingAndTheEarliestNightsLeadIn() {
        val zone = ZoneId.of("Europe/Paris")
        val date = LocalDate.of(2026, 3, 29)
        val oldest = date.minusDays(BAND_HISTORY_DAYS)
        val first = oldest.atStartOfDay(zone).toEpochSecond()
        val next = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
        val rows =
            listOf(
                BandSample(first - 1800, "stage", first, 2, 1),
                BandSample(first - 45, "hr", 62),
                BandSample(first - 1, "steps", 12),
                BandSample(first, "steps", 100),
                BandSample(next - 1, "steps", 29),
                BandSample(next, "steps", 37),
            )
        val days = bandHistory(date, zone, rows, stamp.copy(lastSyncMs = null))
        assertEquals((0L..BAND_HISTORY_DAYS).map(date::minusDays), days.map { it.date })
        assertEquals(29, days.first().steps)
        assertEquals(100, days.last().steps)
        assertEquals(30, days.last().sleepMinutes)
        assertEquals(62, days.last().nightHr)
        assertNull(days.last().latestHr)
        assertTrue(days.all { it.lastSync == null && it.timedAccess })
    }
}
