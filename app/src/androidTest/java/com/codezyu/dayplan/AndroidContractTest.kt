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
        )

    @Test
    fun daySummaryDistinguishesNullsAndZero() {
        MatrixCursor(readerColumns).use { cursor ->
            cursor.addRow(arrayOf<Any?>("$date", 1000L, 20000L, null, 0L, null, 1234L))
            val result = BandReader.decode(cursor, date)!!
            assertNull(result.sleepMinutes)
            assertNull(result.activeMinutes)
            assertEquals(0, result.steps)
            assertEquals(1234L, result.lastSync)
            assertNull(BandReader.decode(cursor, date.plusDays(1)))
        }
        MatrixCursor(readerColumns).use { cursor ->
            cursor.addRow(arrayOf<Any?>("$date", null, null, null, null, null, null))
            assertEquals(BandDay(date), BandReader.decode(cursor, date))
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
        val tired =
            planner.build(
                date,
                p,
                Changes(),
                Insight(today = BandDay(date, sleepMinutes = 370), baselineMinutes = 438),
            )
        assertEquals(Pace.LIGHT, tired.pace)
        assertEquals(Kind.SLEEP, tired.current(1440)!!.kind)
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
