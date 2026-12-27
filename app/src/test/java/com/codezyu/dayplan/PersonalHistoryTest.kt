package com.codezyu.dayplan

import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PersonalHistoryTest {
    private val date = LocalDate.of(2026, 12, 27)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val profile = Profile(wake = 480, workDays = (1..7).toSet())
    private val today = DayContext(profile.wake, true)

    private fun day(ago: Int) = date.minusDays(ago.toLong())

    private fun stamp(ago: Int, minute: Int) =
        day(ago).atMinute(minute).atZone(zone).toInstant().toEpochMilli()

    private fun sample(
        minute: Int = 690,
        wake: Int = 480,
        working: Boolean = true,
        task: String = "WORK",
    ) =
        JSONObject()
            .put("daysAgo", 0)
            .put("minute", minute)
            .put("wake", wake)
            .put("working", working)
            .put("task", task)
            .put("sleepDelta", -20)
            .put("screen120", 72)
            .put("continuous", 44)
            .put("sinceRest", 50)

    private fun report(ago: Int, minute: Int, kind: Feeling, degree: Degree = Degree.PRESENT) =
        CheckInEvent(
            minute.toLong(),
            stamp(ago, minute),
            CheckIn(
                foods = listOf("私人餐食详情"),
                preferences = listOf("公司内部会议"),
                feelings = listOf(FeelingChange(kind, degree, "刚才在某处的原话")),
            ),
        )

    @Test
    fun matchesWakeRelativeWorkAndJoinsOnlyExplicitReportsWithinThirtyMinutes() {
        val moments =
            listOf(
                PriorMoment(day(1), sample(660, 450)),
                PriorMoment(day(2), sample()),
                PriorMoment(day(3), sample()),
                PriorMoment(day(4), sample()),
                PriorMoment(day(5), sample()),
                PriorMoment(day(6), sample(working = false)),
                PriorMoment(day(7), sample(task = "FREE")),
                PriorMoment(day(8), sample(751)),
            )
        val actions =
            mapOf(
                day(1) to
                    listOf(
                        PastAction(689, ActionKind.REST, Response.LATER),
                        PastAction(661, ActionKind.SCREEN, Response.DONE),
                    ),
                day(2) to listOf(PastAction(720, ActionKind.SCREEN, effect = ActionEffect.HELPED)),
                day(3) to listOf(PastAction(691, ActionKind.SCREEN, Response.SKIP)),
                day(4) to listOf(PastAction(721, ActionKind.REST, Response.DONE)),
            )
        val reports =
            listOf(
                report(1, 690, Feeling.TIRED),
                report(2, 692, Feeling.ALERT),
                report(3, 693, Feeling.TIRED, Degree.CLEARED),
                report(4, 694, Feeling.SLEEPY, Degree.EASING),
                report(4, 721, Feeling.SLEEPY),
                report(4, 689, Feeling.ALERT),
            )
        val history = PersonalHistory(moments = moments, actions = actions)
        val found =
            history.similar(sample(), date, zone, reports) { wire ->
                val request = JSONObject(wire)
                assertEquals("similar", request.getString("op"))
                assertEquals(0, request.getJSONObject("current").getInt("daysAgo"))
                val rows =
                    request.getJSONArray("history").objects().associateBy { it.getInt("daysAgo") }
                assertEquals(setOf(1, 2, 3, 4, 5), rows.keys)
                assertTrue(rows.getValue(1).getBoolean("tired"))
                assertFalse(rows.getValue(2).getBoolean("tired"))
                for (d in 3..5) assertTrue(rows.getValue(d).isNull("tired"))
                assertEquals("SCREEN", rows.getValue(1).getString("action"))
                assertEquals("DONE", rows.getValue(1).getString("execution"))
                assertTrue(rows.getValue(1).isNull("effect"))
                assertEquals("HELPED", rows.getValue(2).getString("effect"))
                assertTrue(rows.getValue(2).isNull("execution"))
                assertEquals("SKIP", rows.getValue(3).getString("execution"))
                assertTrue(rows.getValue(4).isNull("action"))
                for (s in
                    listOf(
                        "私人餐食详情",
                        "公司内部会议",
                        "刚才在某处的原话",
                        ActionKind.SCREEN.title,
                        day(1).toString(),
                    )) {
                    assertFalse(s, wire.contains(s))
                }
                """{"days":[1,2,3,4,5],"tired":1,"clear":1,"unknown":3,"actions":[{"kind":"SCREEN","offered":3,"done":1,"later":0,"skipped":1,"helped":1,"unchanged":0,"unsuitable":0}]}"""
            }
        assertEquals(
            SimilarMoments(5, 1, 1, 3, listOf(Habit(ActionKind.SCREEN, 3, 1, 0, 1, 1, 0, 0))),
            found,
        )
    }

    @Test
    fun correctionsAffectOnlyTheComparisonAndUndoRestoresTheOriginalInputs() {
        val history = PersonalHistory(moments = listOf(PriorMoment(day(1), sample())))
        val correction = CheckInEvent(1, stamp(1, 705), CheckIn(offlineMinutes = 30))
        for (corrected in listOf(true, false)) {
            val reports =
                if (corrected) listOf(correction, report(1, 700, Feeling.SLEEPY)) else emptyList()
            val result =
                history.similar(sample(), date, zone, reports) { wire ->
                    val row = JSONObject(wire).getJSONArray("history").getJSONObject(0)
                    assertEquals(corrected, row.isNull("continuous"))
                    assertEquals(corrected, row.isNull("screen120"))
                    assertEquals(-20, row.getInt("sleepDelta"))
                    if (corrected) {
                        assertTrue(row.getBoolean("tired"))
                        """{"days":[1],"tired":1,"clear":0,"unknown":0,"actions":[]}"""
                    } else {
                        assertTrue(row.isNull("tired"))
                        """{"days":[1],"tired":0,"clear":0,"unknown":1,"actions":[]}"""
                    }
                }
            assertNotNull(result)
        }
        assertNull(
            history.similar(sample(task = "FREE"), date, zone, emptyList()) {
                error("No matching task")
            }
        )
    }

    private fun water(ago: Int, minute: Int) = IntakeLog(stamp(ago, minute), IntakeKind.WATER, 250)

    @Test
    fun waterIntervalsUseTheClosestOpportunityPerComparableDayWithinFourWeeks() {
        val logs =
            listOf(
                water(1, 525),
                water(1, 570).copy(id = 1L),
                water(1, 574),
                water(1, 665),
                water(1, 760),
                water(2, 500),
                water(2, 600),
                water(2, 700),
                water(28, 500),
                water(28, 600).copy(amount = 0, unquantified = true),
                water(28, 685),
                water(29, 500),
                water(29, 600),
                water(29, 710),
                water(0, 500),
                water(0, 600),
                water(0, 705),
            )
        val calendar = mapOf(day(1) to DayContext(450, true), day(2) to DayContext(480, false))
        assertEquals(
            listOf(95, 85),
            waterIntervals(logs.reversed(), date, zone, 600, today, calendar, profile),
        )
        assertTrue(waterIntervals(logs, date, zone, null, today, calendar, profile).isEmpty())
        assertTrue(waterIntervals(logs, date, zone, 470, today, calendar, profile).isEmpty())
    }

    @Test
    fun sparseDaysAndReminderDrivenDrinksCannotTeachTheTimersOwnCadence() {
        val logs =
            listOf(
                water(1, 600).copy(id = 2L),
                water(1, 605),
                water(1, 695),
                water(2, 500),
                water(2, 600),
                water(2, 604).copy(fromReminder = true),
                water(2, 695),
                water(2, 800),
                water(3, 600),
                water(3, 660).copy(fromReminder = true),
                water(3, 720),
                water(3, 850),
                water(4, 600),
                water(4, 680).copy(kind = IntakeKind.FOOD),
                water(4, 700),
                water(4, 795).copy(amount = 0),
            )
        assertTrue(waterIntervals(logs, date, zone, 600, today, emptyMap(), profile).isEmpty())
    }
}
