package com.codezyu.dayplan

import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ActionTimerTest {
    private val at = LocalDateTime.of(2026, 12, 29, 14, 10)
    private val clock = TimerClock(123000L, 1798500000000L, 5)

    private fun input(withNotifications: Boolean = false) =
        AnalysisContext(
            JSONObject(
                    """{"requiredDomains":{"EYES":"眼睛","FUEL":"能量"},"requireActionSteps":true,
          "actionUnits":{"durationUnit":"seconds","water":{"minMl":100,"maxMl":200}},
          "minutesUntilBed":450,"allowedNotices":["SCREEN","WATER"]}"""
                )
                .put("requireFollowUp", withNotifications),
            mapOf("DAY" to "日程", "EYES" to "用屏", "FOOD" to "食物"),
            setOf("DAY", "EYES", "FOOD"),
            emptyMap(),
            "test",
            at,
        )

    private fun answer() =
        JSONObject(
            """{
      "assessments":[
        {"id":"EYES","state":"连续用眼","reason":"本段用屏","basis":["EYES"],
          "actionable":true,"suggestion":"放下手机，看向窗外远处",
          "step":{"kind":"SCREEN","durationSeconds":90,"inMinutes":0},"followUp":{"mode":"NONE"}},
        {"id":"FUEL","state":"临近晚餐","reason":"有用餐安排","basis":["FOOD"],
          "actionable":true,"suggestion":"晚餐点虾仁蒸蛋配米饭",
          "step":{"kind":"MEAL","portion":"蒸蛋一份，米饭一小碗","inMinutes":20},"followUp":{"mode":"NONE"}}
      ],"action":{"kind":"SCREEN","text":"放下手机，看向窗外远处","durationSeconds":90,"basis":["DAY"]},
      "delivery":"IN_APP","reminders":[]
    }"""
        )

    @Test
    fun timedAndPortionedActionsSurviveStorageAndOnlyTimedActionsCanBeStarted() {
        val context = input()
        val result = AnalysisResult.parse(answer(), context)!!
        val review =
            Review(42, at.toLocalDate(), 850, "test", AnalysisResult.decode(result.encode()))
        val steps = review.steps().associateBy { it.domain }
        val eye = steps.getValue("EYES")
        assertEquals(eye.key, steps.getValue("MAIN").key)
        assertEquals(90, eye.durationSeconds)
        assertEquals("放下手机，看向窗外远处 1 分 30 秒", eye.text)
        val meal = steps.getValue("FUEL")
        assertTrue(meal.text.contains("米饭一小碗"))
        assertEquals(870, meal.at)
        assertNull(ActionTimer.start(review.day, meal, clock))
        assertNull(ActionTimer.start(review.day, eye.copy(kind = ActionKind.WATER), clock))
        val active = review.stepFeedback(emptyMap(), 850, setOf(eye.key)).getJSONObject(0)
        assertTrue(active.getBoolean("inProgress"))
        assertFalse(active.getBoolean("completed"))
        assertTrue(result.reminders.isEmpty())
    }

    @Test
    fun missingTimeOrPortionRepairsOnlyThatStepAndKeepsTheObservation() {
        for ((id, index, field) in
            listOf(Triple("EYES", 0, "durationSeconds"), Triple("FUEL", 1, "portion"))) {
            val bad = answer()
            bad.getJSONArray("assessments").getJSONObject(index).getJSONObject("step").remove(field)
            val coverage = Coverage(input())
            coverage.add(bad)
            val repair = coverage.repair()!!
            assertEquals(listOf(id), repair.getJSONArray("missingSteps").strings())
            assertEquals(
                setOf(id),
                repair.getJSONObject("requiredDomains").keys().asSequence().toSet(),
            )
            assertEquals(2, coverage.findings().size)
            val partial = coverage.findings().first { it.domain == id }
            assertTrue(partial.suggestion.isBlank())
            assertFalse(partial.actionable)
            coverage.add(
                JSONObject()
                    .put(
                        "assessments",
                        JSONArray().put(answer().getJSONArray("assessments")[index]),
                    )
            )
            assertNull(coverage.repair())
            assertTrue(coverage.findings().all { it.actionable })
        }
    }

    @Test
    fun theReminderAndTheVisibleStepShareOneDurationEvenIfThePhoneTextDiffers() {
        val message = answer()
        message
            .getJSONArray("assessments")
            .getJSONObject(0)
            .put(
                "followUp",
                JSONObject(
                    """{"mode":"NOTIFY","kind":"SCREEN","inMinutes":1,"durationSeconds":120,"text":"看向窗外"}"""
                ),
            )
        val reply = AnalysisResult.parse(message, input(true))!!
        assertEquals(120, reply.finding("EYES")!!.durationSeconds)
        assertEquals(120, AnalysisResult.decode(reply.encode()).reminders.single().durationSeconds)
        assertEquals(reply.reminders.single().text, reply.finding("EYES")!!.suggestion)
        assertTrue(reply.finding("EYES")!!.suggestion.endsWith("2 分钟"))
    }

    @Test
    fun elapsedTimeSurvivesClockChangeAndBootAndRoundsOnlyForDisplay() {
        val step = SuggestedStep("step-8-EYES", "EYES", ActionKind.SCREEN, "看远处", 850, 90)
        val timer = ActionTimer.start(at.toLocalDate(), step, clock)!!
        val stored = ActionTimer.read(JSONObject(timer.json().toString()))
        assertEquals(timer, stored)
        assertEquals(
            85000L,
            stored
                .restored(clock.copy(epoch = clock.epoch + 3600000))
                .remaining(clock.elapsed + 5000),
        )
        val reboot = TimerClock(2000, clock.epoch + 70000, 6)
        assertEquals(20000L, stored.restored(reboot).remaining(2000))
        assertEquals(0L, stored.restored(reboot.copy(epoch = timer.wallEnd + 1)).remaining(2000))
        assertEquals("01:30", timerText(89999))
        assertEquals("00:01", timerText(1))
        assertEquals("01:01:01", timerText(3661000))
        assertEquals("00:00", timerText(-1))
        assertNull(
            ActionTimer.start(
                at.toLocalDate(),
                step.copy(text = "休息 10 分钟", durationSeconds = null),
                clock,
            )
        )
    }

    @Test
    fun aVagueMainActionIsRepairedWithoutReplacingOtherFields() {
        val source = answer()
        source.getJSONObject("action").remove("durationSeconds")
        val coverage = Coverage(input())
        coverage.add(source)
        val request = coverage.repair()!!
        assertEquals("SCREEN", request.getString("missingMainStep"))
        assertEquals(0, request.getJSONObject("requiredDomains").length())
        coverage.add(
            JSONObject().put("action", answer().getJSONObject("action")).put("delivery", "NOTIFY")
        )
        val fixed = AnalysisResult.parse(coverage.merge(source), input())!!
        assertEquals(90, fixed.action.durationSeconds)
        assertEquals(Delivery.IN_APP, fixed.delivery)
        assertTrue(fixed.reminders.isEmpty())
    }
}
