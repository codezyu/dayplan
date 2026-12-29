package com.codezyu.dayplan

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ObservationModelTest {
    private val day = LocalDate.of(2026, 12, 29)
    private val plan =
        Plan(
            day,
            listOf(
                Block("work", Kind.WORK, 540, 680, work = true),
                Block("lunch", Kind.LUNCH, 680, 710),
                Block("extra", Kind.EXTRA, 710, 830, work = true),
                Block("dinner", Kind.DINNER, 1050, 1085),
            ),
            Pace.USUAL,
        )

    @Test
    fun sleepComparisonsPreserveGapsAndDistinguishWakeTimeFromAScheduledAlarm() {
        val now = 68_000_000L
        val today =
            BandDay(day, sleepMinutes = 525, sleepEnd = now - 539 * 60_000L, napMinutes = 17)
        val days = listOf(today, BandDay(day.minusDays(2), sleepMinutes = 445))
        val first = ObservationModel.recentSleep(day, days, today, 480, now)
        assertEquals(7, first.getJSONArray("nights").length())
        assertTrue(first.getJSONArray("nights").getJSONObject(1).isNull("minutes"))
        assertEquals(445, first.getJSONArray("nights").getJSONObject(2).getInt("minutes"))
        assertEquals(539, first.getInt("sinceMainSleepEndMinutes"))
        assertEquals(45, first.getInt("changeFromPersonalMedianMinutes"))
        assertTrue(first.isNull("changeFromYesterdayMinutes"))
        assertTrue(first.isNull("awakeDuringSleepMinutes"))
        val later =
            ObservationModel.recentSleep(
                day,
                days + BandDay(day.minusDays(1), sleepMinutes = 530),
                today.copy(sleepEnd = now + 1),
                null,
                now,
            )
        assertEquals(-5, later.getInt("changeFromYesterdayMinutes"))
        assertTrue(later.isNull("sinceMainSleepEndMinutes"))
        assertTrue(later.isNull("changeFromPersonalMedianMinutes"))
    }

    @Test
    fun workExcludesLunchAndFutureBlocks() {
        val workload = ObservationModel.recentPlan(plan, 740)
        assertEquals(30, workload.getInt("plannedWorkLastHourMinutes"))
        assertEquals(60, workload.getInt("plannedWorkPreviousHourMinutes"))
        assertEquals(30, workload.getInt("currentBlockElapsedMinutes"))
        assertEquals(90, workload.getInt("currentBlockRemainingMinutes"))
    }

    @Test
    fun nextEvaluationFollowsChangesInTheActualPlanAndExplicitWindows() {
        val prompt = AdviceRule.examples.single()
        val meal = prompt.copy(trigger = AdviceTrigger.BLOCK, block = Kind.DINNER, before = 20)
        val fixed = prompt.copy(trigger = AdviceTrigger.PERIOD, start = 985, end = 1000)
        val opts = AiSettings(enabled = true, adviceRules = listOf(meal, fixed))
        assertEquals(985, opts.nextAdviceWindow(plan, Profile(), 800))
        assertEquals(1030, opts.nextAdviceWindow(plan, Profile(), 985))
        assertEquals(listOf("Q1"), opts.adviceAt(plan, 985).map { it.id })
        assertTrue(opts.adviceAt(plan, 1000).isEmpty())
        assertEquals(listOf("Q0"), opts.adviceAt(plan, 1050).map { it.id })
        assertTrue(opts.adviceAt(plan, 1085).isEmpty())
        val changed =
            plan.copy(blocks = plan.blocks.dropLast(1) + Block("moved", Kind.DINNER, 1120, 1150))
        assertEquals(1100, opts.nextAdviceWindow(changed, Profile(), 985))
        assertNull(opts.copy(journal = false).nextAdviceWindow(plan, Profile(), 985))
        assertNull(opts.copy(adviceRules = listOf(prompt)).nextAdviceWindow(plan, Profile(), 985))
    }
}
