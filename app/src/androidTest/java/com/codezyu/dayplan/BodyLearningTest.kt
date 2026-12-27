package com.codezyu.dayplan

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BodyLearningTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val date = LocalDate.of(2026, 12, 27)
    private val now = date.atMinute(685)
    private val profile =
        Profile(
            wake = 480,
            office = 630,
            lunch = 780,
            restStart = 810,
            resume = 840,
            leave = 1260,
            bed = 1410,
            age = Age.ADULT,
            waterAllowed = true,
            workDays = (1..7).toSet(),
            reminders = false,
        )

    private fun time(minutes: Int, ago: Long = 0) =
        date.minusDays(ago).atMinute(minutes).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun personalClockCorrectionsAndSimilarityReachTheDashboardAndStayInScope() {
        val plan = Planner().build(date, profile, Changes(), Insight())
        val frame =
            BodyFrame(
                profile,
                DayRecord(Changes(), plan, "", ""),
                null,
                Insight(),
                BandResult(BandAccess.MISSING),
                emptyMap(),
            )
        val gaps = listOf(60, 70, 75, 85, 90, 100, 110, 120, 130, 150)
        val logs =
            gaps.flatMapIndexed { index, gap ->
                listOf(500, 590, 590 + gap, 590 + gap + 95).map { minute ->
                    IntakeLog(time(minute, index + 1L), IntakeKind.WATER, 200)
                }
            } +
                listOf(
                    IntakeLog(time(490), IntakeKind.WATER, 250),
                    IntakeLog(time(590), IntakeKind.WATER, 200),
                )
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "situations-${UUID.randomUUID()}.db"
        val screen = ScreenUse(true, listOf(665 * 60 to 685 * 60))
        val music = MusicTime(true, true, 3900, 3900)
        val well = Wellbeing()
        val first = well.compute(frame, now, zone, logs, PlatformTotals(), screen, music)
        val h = first.hydration!!
        assertEquals(95, h.typical)
        assertEquals(685, h.next)
        assertEquals(5, h.remaining)
        assertEquals(3, h.within30)
        try {
            Store(ctx, name).use { db ->
                for (day in 1L..12L) {
                    val past = date.minusDays(day)
                    db.recordBody(BodyPoint.from(past.atMinute(685), first))
                    if (day <= 8)
                        db.recordCheckIn(
                            CheckInParser.parse(if (day <= 6) "我有点困" else "我很清醒"),
                            time(690, day),
                        )
                    if (day <= 3) {
                        val id = "care-685-SCREEN"
                        db.offered(past, id, ActionKind.SCREEN)
                        if (day == 1L) db.react(past, id, Response.DONE)
                        if (day == 2L) db.react(past, id, Response.LATER)
                    }
                }
                db.recordCheckIn(CheckInParser.parse("11:15 刚喝过水"), time(685))
            }
            Store(ctx, name).use { db ->
                val past = db.priorHistory(date)
                val events = db.checkIns(0, time(685))
                val b =
                    well.compute(
                        frame,
                        now,
                        zone,
                        logs,
                        PlatformTotals(),
                        screen,
                        music,
                        events,
                        history = past,
                    )
                assertEquals(450, b.water.recorded)
                assertEquals(675, b.lastDrinkMinute)
                assertEquals(1, b.hydration!!.unknownCount)
                assertEquals(770, b.hydration!!.next)
                val stats = b.similar!!
                assertEquals(12, stats.days)
                assertEquals(6, stats.tired)
                assertEquals(2, stats.clear)
                assertEquals(4, stats.unknown)
                assertEquals(1, stats.actions.single().done)
                assertEquals(1, stats.actions.single().later)
                assertEquals(0, stats.actions.single().helped)
                val source =
                    BodySources(
                        now,
                        zone,
                        logs,
                        PlatformTotals(),
                        screen,
                        music,
                        events,
                        history = past,
                    )
                val k = (ctx.applicationContext as DayApp).knowledge
                fun outbound(options: AiSettings) =
                    AnalysisInput.build(options, frame, source, b, k).payload.toString()
                assertTrue(outbound(AiSettings(enabled = true)).contains("HISTORY"))
                for (s in
                    listOf(
                        AiSettings(health = false),
                        AiSettings(journal = false),
                        AiSettings(exposure = false),
                    )) {
                    assertFalse(outbound(s).contains("HISTORY"))
                    assertFalse(outbound(s).contains("EFFECT0"))
                }
            }
        } finally {
            ctx.deleteDatabase(name)
        }
    }
}
