package com.codezyu.dayplan

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AfterWorkTest {
    private val date = LocalDate.of(2025, 6, 12)
    private val p =
        Profile(
            wake = 480,
            office = 630,
            lunch = 780,
            restStart = 810,
            resume = 840,
            leave = 1260,
            bed = 1410,
            commute = 30,
            activeKcalGoal = 400,
        )
    private val plan =
        Plan(
            date,
            listOf(
                Block("work", Kind.WORK, 840, 1260, work = true),
                Block("home", Kind.HOME, 1260, 1290),
                Block("a", Kind.FREE, 1290, 1310),
                Block("meeting", Kind.EVENT, 1310, 1325, fixed = true),
                Block("exercise", Kind.MOVE, 1325, 1350),
                Block("b", Kind.FREE, 1350, 1380),
                Block("wind", Kind.WIND, 1380, 1410),
                Block("sleep", Kind.SLEEP, 1410, 1920),
            ),
            Pace.USUAL,
        )
    private val window = plan.afterWork(p, Changes())!!

    @Test
    fun noMissingOrDoubleCountedCaloriesAndTargetSurvivesUpgrade() {
        assertNull(ActivityProgress(400, null).remaining)
        assertEquals(400, ActivityProgress(400, 0).remaining)
        assertEquals(110, ActivityProgress(400, 290).remaining)
        assertEquals(0, ActivityProgress(400, 490).remaining)
        assertEquals(p, profileFrom(p.json()))
        assertNull(profileFrom(p.json().apply { remove("activeKcalGoal") }).activeKcalGoal)
        assertNull(p.copy(activeKcalGoal = null).issue())
        assertNotNull(p.copy(activeKcalGoal = 0).issue())
        assertFalse(p.forScheduler().has("activeKcalGoal"))
    }

    @Test
    fun appointmentCommuteAndEveningShiftAreRespected() {
        assertEquals(1290, window.reviewAt)
        assertNull(window.request(1289))
        assertTrue(window.available(1290, 20))
        assertFalse(window.available(1290, 21))
        assertFalse(window.available(1318, 5))
        assertFalse(window.available(1325, 26))
        assertFalse(window.available(1379, 2))
        assertNull(window.request(1380))
        assertNull(plan.afterWork(p.copy(movement = false), Changes()))
        assertNull(plan.afterWork(p.copy(activityMinutes = 0), Changes()))
        assertNull(plan.afterWork(p, Changes(noExercise = true)))
        assertNull(plan.afterWork(p.copy(activeKcalGoal = null), Changes()))
        val off = plan.copy(blocks = plan.blocks.drop(2))
        assertNull(off.afterWork(p, Changes()))
        val extended =
            plan.copy(
                blocks =
                    plan.blocks.map {
                        if (it.kind == Kind.MOVE) it.copy(work = true, kind = Kind.EXTRA) else it
                    }
            )
        assertEquals(1350, extended.afterWork(p, Changes())!!.reviewAt)
        val lateMeal =
            plan.copy(
                blocks = plan.blocks.map { if (it.id == "a") it.copy(kind = Kind.DINNER) else it }
            )
        assertEquals(1325, lateMeal.afterWork(p, Changes())!!.reviewAt)
        assertEquals(1290, nextAlarmMinute(1280, 1310, 1300, 1290))
        assertEquals(1285, nextAlarmMinute(1280, 1310, 1285, 1290))
        assertEquals(1300, nextAlarmMinute(1290, 1310, 1300, 1290))
    }

    private val context =
        AnalysisContext(
            JSONObject()
                .put("requiredDomains", JSONObject().put("EXERCISE", "运动与体力"))
                .put("afterWork", window.request(1290)),
            mapOf("ACTIVE_GOAL" to "本人目标", "DAY" to "日程"),
            setOf("ACTIVE_GOAL", "DAY"),
            emptyMap(),
            "example",
            date.atMinute(1290),
            window,
        )

    private fun reply(
        action: String = "MOVE",
        delay: Int = 3,
        duration: Int = 12,
        ref: String = "ACTIVE_GOAL",
    ) =
        JSONObject(
                """{"action":{"text":"按日程执行","kind":"ROUTINE","basis":["DAY"]},"delivery":"IN_APP","reminders":[]}"""
            )
            .put(
                "assessments",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "EXERCISE")
                            .put("state", "可以活动")
                            .put("reason", "结合当天活动和安排")
                            .put("suggestion", "看看当前空档")
                            .put("basis", JSONArray().put(ref))
                            .put(
                                "afterWork",
                                JSONObject()
                                    .put("decision", action)
                                    .put("activity", "散步")
                                    .put("intensity", "轻松")
                                    .put("startInMinutes", delay)
                                    .put("minutes", duration)
                                    .put("notify", true),
                            )
                    ),
            )

    @Test
    fun missingOrOutOfWindowExerciseIsRepairedOnce() {
        for (bad in
            listOf(
                reply(delay = 22),
                reply(duration = 19),
                reply(duration = 0),
                reply(ref = "DAY"),
                reply("OTHER"),
            )) {
            val coverage = Coverage(context)
            coverage.add(bad)
            val missing = coverage.repair()!!
            assertTrue(missing.has("afterWork"))
            assertEquals("运动与体力", missing.getJSONObject("requiredDomains").getString("EXERCISE"))
            coverage.add(reply())
            assertNull(coverage.repair())
            val result = AnalysisResult.parse(coverage.merge(bad), context)!!
            assertEquals(1293, result.afterWork!!.start)
            assertEquals(12, result.afterWork!!.minutes)
            assertEquals(result.afterWork, AnalysisResult.decode(result.encode()).afterWork)
            assertNull(AnalysisResult.parse(reply(), context.copy(afterWork = null))!!.afterWork)
        }
    }

    @Test
    fun restOrCompletionCancelsWorkoutWithoutDuplicatingNextSync() {
        fun decision(name: String) = AnalysisResult.parse(reply(name), context)!!
        val state = NoticeState(date)
        state.adopt(decision("MOVE"), 1291, requestedAt = 1290, evening = window)
        val saved = NoticeState.read(date, state.encode())
        val move = saved.queue.single()
        assertEquals(ActionKind.WORKOUT, move.kind)
        assertEquals(1293, move.due)
        assertEquals(400, move.workoutTarget)
        assertEquals(12, move.workoutMinutes)
        assertEquals("散步 · 轻松 · 12 分钟", move.text)
        assertFalse(move.text.contains("400"))
        val late = ActionCheck(move.kind, move.due, move.text, move.workoutMinutes)
        assertTrue(ActionTiming.schedule(plan, listOf(late), saved, 1305, emptyList()).isEmpty())
        for (name in listOf("REST", "WAIT", "DONE")) {
            saved.adopt(decision(name), 1292, evening = window)
            assertTrue(saved.queue.isEmpty())
            saved.adopt(decision("MOVE"), 1292, evening = window)
        }
        val item = saved.queue.single()
        val id = saved.delivered(TimedAction(item.due, setOf(item.kind), item.text), item.due)
        assertTrue(saved.answer(id, Response.DONE, item.due + 1))
        saved.adopt(decision("MOVE"), 1296, evening = window)
        assertTrue(saved.queue.isEmpty())
    }
}
