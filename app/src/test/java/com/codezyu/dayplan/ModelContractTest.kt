package com.codezyu.dayplan

import java.io.File
import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ModelContractTest {
    private val ctx =
        AnalysisContext(
            JSONObject(
                """{"requiredDomains":{"WATER":"水分","EARS":"耳朵"},"domainBasis":{"WATER":["DRINK"],"EARS":["MEDIA"]},"requireFollowUp":true,"minutesUntilBed":200,"allowedNotices":["QUIET","WATER"],"actionUnits":{"water":{"minMl":100,"maxMl":200}}}"""
            ),
            mapOf("DAY" to "日程", "DRINK" to "饮水记录", "MEDIA" to "播放记录", "N05" to "一般参考"),
            setOf("DAY", "DRINK", "MEDIA"),
            emptyMap(),
            "test",
            LocalDateTime.of(2026, 12, 29, 11, 0),
        )

    private fun reply() =
        JSONObject(
            """
        {
          "assessments":[
            {"id":"WATER","state":"已记录","reason":"饮水时间记录","basis":["DRINK","N05"],"suggestion":"小口慢饮","followUp":{"mode":"NOTIFY","kind":"WATER","amountMl":150,"text":"小口喝水","inMinutes":5,"reviewInMinutes":60}},
            {"id":"EARS","state":"播放中","reason":"有播放记录","basis":["MEDIA"],"suggestion":"暂停播放","followUp":{"mode":"NOTIFY","kind":"QUIET","text":"暂停播放，安静休息","durationSeconds":300,"inMinutes":10,"reviewInMinutes":20}}
          ],
          "action":{"kind":"WATER","text":"小口喝水","amountMl":150,"basis":["DRINK"],"reason":"适合在这次休息时饮水"},
          "delivery":"NOTIFY","remindInMinutes":5,"reminders":[],"nextReviewInMinutes":90
        }
    """
                .trimIndent()
        )

    @Test
    fun concreteActionsSurviveStorageWithoutInventingIntakeOrDuplicateNotices() {
        val knowledge = Knowledge(File("src/main/assets/knowledge.json").readText())
        assertEquals(100..200, knowledge.drinkReference)
        val result = AnalysisResult.parse(reply(), ctx)!!
        assertEquals("小口喝水约 150 毫升", result.action.label)
        assertEquals(result.action.label, result.finding("WATER")!!.suggestion)
        val saved = AnalysisResult.decode(result.encode())
        val state = NoticeState(ctx.time.toLocalDate())
        state.adopt(saved, 661, requestedAt = 660)
        val restored = NoticeState.read(state.date, state.encode())
        assertEquals(listOf(665, 670), restored.queue.map { it.due })
        assertEquals(listOf("小口喝水约 150 毫升", "暂停播放，安静休息 5 分钟"), restored.queue.map { it.text })
        assertEquals(680, restored.reviewAt)
        assertNull(restored.confirmedDrink)
    }

    @Test
    fun aMissingDrinkDecisionRequestsAiOnlyAndCannotInventAnAlert() {
        val turn =
            ctx.copy(payload = JSONObject(ctx.payload.toString()).put("requireWaterCheck", true))
        val first = reply()
        val water = first.getJSONArray("assessments").getJSONObject(0)
        water.put("followUp", JSONObject().put("mode", "NONE"))
        val coverage = Coverage(turn)
        coverage.add(first)
        assertEquals(
            listOf("WATER"),
            coverage.repair()!!.getJSONArray("missingDecisions").strings(),
        )
        assertEquals(listOf(ActionKind.QUIET), coverage.decisions.mapNotNull { it.notice?.kind })
        assertFalse(coverage.decisionsComplete)
        val revised =
            JSONObject(water.toString())
                .put("followUp", JSONObject().put("mode", "REVIEW").put("reviewInMinutes", 30))
        coverage.add(JSONObject().put("assessments", JSONArray().put(revised)))
        assertTrue(coverage.decisionsComplete)
        assertNull(coverage.repair())
        assertTrue(coverage.decisions.none { it.notice?.kind == ActionKind.WATER })
        assertTrue(coverage.decisions.any { it.reviewIn == 30 })
    }

    @Test
    fun independentStepsStayUnfinishedUntilConfirmedEvenAfterSendingOrRestart() {
        val result = AnalysisResult.parse(reply(), ctx)!!
        val review = Review(17, ctx.time.toLocalDate(), 660, "token", result)
        val water = review.steps().first { it.domain == "WATER" }
        val ears = review.steps().first { it.domain == "EARS" }
        assertEquals(water.key, review.steps().first { it.domain == "MAIN" }.key)
        val before = review.stepFeedback(emptyMap(), 670).objects()
        assertTrue(before.none { it.getBoolean("completed") })
        assertFalse(before.toString().contains(water.key))
        val state = NoticeState(review.day)
        state.adopt(result, 660, review = review)
        state.adopt(result, 663, requestedAt = 663, review = review)
        assertEquals(listOf(665, 670), state.queue.map { it.due })
        assertEquals(680, state.reviewAt)
        state.delivered(TimedAction(665, setOf(ActionKind.WATER), water.text), 665)
        val restored = NoticeState.read(state.date, state.encode())
        assertEquals(water.key, restored.lastBatch.single().stepKey)
        assertEquals(ears.key, restored.queue.single().stepKey)
        assertTrue(
            review.stepFeedback(emptyMap(), 690).objects().none { it.getBoolean("completed") }
        )
        val after = review.stepFeedback(mapOf(water.key to Response.DONE), 690).objects()
        assertEquals(
            listOf("WATER"),
            after.filter { it.getBoolean("completed") }.map { it.getString("domain") },
        )
        assertTrue(
            review
                .copy(id = 18)
                .stepFeedback(mapOf(water.key to Response.DONE), 700)
                .objects()
                .none { it.getBoolean("completed") }
        )
    }

    @Test
    fun missingOrContradictoryActionsAreNeverTurnedIntoAnImmediatePush() {
        for (field in listOf(null, -1, 0, 220, 9000, "150", 150.5)) {
            val reply = reply()
            reply
                .getJSONArray("assessments")
                .getJSONObject(0)
                .getJSONObject("followUp")
                .put("amountMl", field)
            val coverage = Coverage(ctx)
            coverage.add(reply)
            assertEquals(
                listOf("WATER"),
                coverage.repair()!!.getJSONArray("missingDecisions").strings(),
            )
            assertEquals(ActionKind.QUIET, coverage.decisions.single().notice!!.kind)
            assertEquals(2, coverage.findings().size)
        }
        assertNull(AnalysisResult.parse(reply().put("remindInMinutes", -5), ctx))
        assertNull(AnalysisResult.parse(reply().apply { remove("remindInMinutes") }, ctx))
        assertNull(
            AnalysisResult.parse(
                reply()
                    .put("hold", JSONArray("""[{"kind":"WATER","what":"暂缓","basis":["DRINK"]}]""")),
                ctx,
            )
        )
        val disabled =
            ctx.copy(
                payload =
                    JSONObject(ctx.payload.toString())
                        .put("allowedNotices", JSONArray().put("QUIET"))
            )
        assertNull(AnalysisResult.parse(reply(), disabled))
    }

    @Test
    fun duplicateOrWrongEvidenceTriggersOneTargetedRepairAndPreservesTheOtherResult() {
        val first = reply()
        first.getJSONArray("assessments").getJSONObject(1).put("basis", JSONArray().put("DAY"))
        val coverage = Coverage(ctx)
        coverage.add(first)
        assertEquals(listOf("EARS"), coverage.missingDomains())
        assertEquals(
            listOf("EARS"),
            coverage.repair()!!.getJSONObject("domainBasis").keys().asSequence().toList(),
        )
        val ambiguous = reply()
        val rows = ambiguous.getJSONArray("assessments")
        rows.put(rows.getJSONObject(1))
        coverage.add(ambiguous)
        assertEquals(listOf("EARS"), coverage.missingDomains())
        coverage.add(reply())
        assertNull(coverage.repair())
        assertEquals(2, coverage.findings().size)
    }
}
