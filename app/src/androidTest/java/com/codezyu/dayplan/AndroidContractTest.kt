package com.codezyu.dayplan

import android.database.MatrixCursor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidContractTest {
    private val date = LocalDate.of(2026, 12, 28)
    private val readerColumns =
        arrayOf(
            "date",
            "sleep_start_ms",
            "sleep_end_ms",
            "sleep_minutes",
            "steps",
            "active_minutes",
            "last_sync_ms",
            "resting_hr_bpm",
            "sleep_avg_hr_bpm",
            "stress_avg",
            "hrv_avg_ms",
            "spo2_avg_pct",
            "deep_sleep_minutes",
            "light_sleep_minutes",
            "rem_sleep_minutes",
            "awake_minutes",
            "nap_minutes",
            "active_energy_kcal",
        )

    @Test
    fun daySummaryDistinguishesNullsAndZero() {
        MatrixCursor(readerColumns).use { cursor ->
            cursor.addRow(
                arrayOf<Any?>(
                    "$date",
                    1000L,
                    20000L,
                    null,
                    0L,
                    null,
                    1234L,
                    56L,
                    61L,
                    41L,
                    48L,
                    97L,
                    null,
                    null,
                    null,
                    0L,
                    15L,
                    210L,
                )
            )
            val result = BandReader.decode(cursor, date)!!
            assertNull(result.sleepMinutes)
            assertNull(result.activeMinutes)
            assertEquals(0, result.steps)
            assertEquals(1234L, result.lastSync)
            assertEquals(0, result.awakeMinutes)
            assertEquals(48, result.hrv)
            assertNull(BandReader.decode(cursor, date.plusDays(1)))
        }
        MatrixCursor(readerColumns).use { cursor ->
            cursor.addRow(arrayOfNulls<Any>(readerColumns.size).apply { this[0] = date.toString() })
            assertEquals(BandDay(date), BandReader.decode(cursor, date))
        }
        MatrixCursor(readerColumns).use { cursor ->
            cursor.addRow(
                arrayOf<Any?>(
                    "$date",
                    1000L,
                    20000L,
                    438L,
                    7809L,
                    null,
                    1234L,
                    56L,
                    61L,
                    41L,
                    48L,
                    97L,
                    90L,
                    267L,
                    81L,
                    12L,
                    15L,
                    210L,
                )
            )
            assertEquals(
                BandDay(
                    date,
                    1000L,
                    20000L,
                    438,
                    7809,
                    null,
                    1234L,
                    56,
                    61,
                    41,
                    48,
                    97,
                    90,
                    267,
                    81,
                    12,
                    15,
                    210,
                ),
                BandReader.decode(cursor, date),
            )
        }
    }

    @Test
    fun rustJniRoundTripAndFixedTime() {
        val p = Profile(age = Age.ADULT, waterAllowed = true, managed = setOf("private"))
        val planner = Planner()
        val initial = planner.build(date, p, Changes(), Insight())
        assertEquals(Kind.PAUSE, initial.current(595)?.kind)
        assertEquals(395, initial.workMinutes)
        assertTrue(initial.current(595)!!.evidence.contains("N02"))
        assertTrue(initial.blocks.any { it.kind == Kind.INBOX })
        val change = IntentParser.parse("下午三点到四点开会", date, p, Changes())!!
        val next = planner.build(date, p, change.changes, Insight())
        assertEquals(Kind.EVENT, next.current(916)!!.kind)
        assertEquals(initial.current(595), next.current(595))
        assertEquals(
            initial.blocks.first { it.id == "wind" },
            next.blocks.first { it.id == "wind" },
        )
        assertEquals(next, planFrom(next.json()))
        val previous =
            (1L..3L).map {
                BandDay(date.minusDays(it), sleepMinutes = 438, restingHr = 56, stress = 41)
            }
        fun estimate(today: BandDay) =
            DailyEstimator().estimate(BandResult(BandAccess.CONNECTED, previous + today), date)
        val info = estimate(BandDay(date, sleepMinutes = 370))
        assertEquals(Status.EASE, info.status)
        assertEquals(-68, info.delta)
        assertEquals(listOf(Signal.SHORT_SLEEP), info.signals)
        val tired = planner.build(date, p, Changes(), info)
        assertEquals(Pace.LIGHT, tired.pace)
        assertEquals(Kind.SLEEP, tired.current(1440)!!.kind)
        val multi = estimate(BandDay(date, restingHr = 60, stress = 45))
        assertEquals(Status.EASE, multi.status)
        assertEquals(listOf(Signal.RESTING_HR, Signal.STRESS), multi.signals)
        val options = planner.candidates(date, p, Changes(), multi, null, 0)
        assertEquals(tired, options.local)
        assertEquals(options.local, options.choices.first())
        assertTrue(options.choices.all { it.conflicts.isEmpty() })
        assertEquals(options.choices.size, options.choices.map { it.pace }.distinct().size)
        val merged = planner.merge(tired, initial, 640)
        assertEquals(initial.current(595), merged.current(595))
    }

    @Test
    fun separateLunchAndRestCues() {
        val p = Profile(lunch = 713, restStart = 767, resume = 810)
        val plan = Planner().build(date, p, Changes(), Insight())
        assertEquals(Kind.LUNCH, plan.current(713)?.kind)
        assertEquals(Kind.QUIET, plan.current(767)?.kind)
        assertEquals(Kind.WORK, plan.current(810)?.kind)
        val cues = plan.cues(p, emptyMap())
        assertEquals(listOf("午餐"), cues.filter { it.at == 713 }.map { it.title })
        assertEquals(listOf("午休"), cues.filter { it.at == 767 }.map { it.title })
        assertEquals(plan, planFrom(plan.json()))
    }

    @Test
    fun assistantWorkflowOnEmptyInstallation() {
        val app =
            InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as DayApp
        org.junit.Assume.assumeTrue(app.store.profile() == null)
        val now = LocalDateTime.of(2026, 12, 28, 9, 55)
        try {
            val engine = app.engine
            assertNull(engine.setProfile(Profile(reminders = false), now).error)
            val start = engine.snapshot(now)!!
            assertFalse(start.hasKey)
            val saved = start.today.plan
            assertNotNull(
                engine.change(Edit(date, Changes(netMinutes = 420), "too long"), now).error
            )
            assertEquals(saved, engine.snapshot(now)!!.today.plan)
            assertNull(engine.respond(date, "break-am-0", Response.LATER, now).error)
            val later = engine.snapshot(now)!!
            assertEquals(Kind.WORK, later.today.plan.current(595)!!.kind)
            assertEquals(Kind.PAUSE, later.today.plan.current(605)!!.kind)
            assertNull(
                engine.change(Edit(date.plusDays(1), Changes(workday = false), "休假"), now).error
            )
            assertEquals(0, engine.snapshot(now)!!.tomorrow.plan.workMinutes)
            engine.refresh(now)
            assertEquals(Kind.PAUSE, engine.snapshot(now)!!.today.plan.current(605)!!.kind)
            val evening = now.withHour(21).withMinute(15)
            val extra = Edit(date, Changes(extraWork = 60), "加班")
            assertNull(engine.change(extra, evening).error)
            val extraSlot =
                engine.snapshot(evening)!!.today.plan.blocks.single { it.kind == Kind.EXTRA }
            assertEquals(1275, extraSlot.start)
            assertEquals(60, extraSlot.length)
            val night = now.plusDays(1).withHour(1)
            engine.refresh(night)
            assertEquals(date.plusDays(1), engine.snapshot(night)!!.calendarToday.plan.date)
            assertEquals(date.plusDays(2), engine.snapshot(night)!!.calendarTomorrow.plan.date)
        } finally {
            app.engine.clear()
        }
    }
}
