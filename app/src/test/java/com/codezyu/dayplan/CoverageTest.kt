package com.codezyu.dayplan

import java.time.LocalDateTime
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class CoverageTest {
    private val context =
        AnalysisContext(
            JSONObject()
                .put("requiredDomains", JSONObject(AI_DOMAINS))
                .put("mealIds", JSONArray().put("M0")),
            mapOf("DAY" to "日程", "M0" to "食物", "DRINK" to "饮水开关"),
            setOf("DAY", "M0", "DRINK"),
            emptyMap(),
            "test",
            LocalDateTime.of(2025, 7, 3, 11, 7),
        )

    private fun fact(id: String, ref: String = "DAY") =
        JSONObject()
            .put("id", id)
            .put("state", "分项$id")
            .put("reason", "依据")
            .put("suggestion", "行动")
            .put("basis", JSONArray().put(ref))

    @Test
    fun domainDecisionsAreGroundedAndMissingDecisionsOnlyRepairTheirOwnSection() {
        val turn =
            context.copy(
                payload =
                    JSONObject()
                        .put("requireFollowUp", true)
                        .put(
                            "requiredDomains",
                            JSONObject().put("EARS", "耳朵").put("MIND", "精神").put("WATER", "水分"),
                        )
            )
        val first =
            JSONObject(
                    """{"action":{"text":"继续工作","kind":"ROUTINE","basis":["DAY"]},"delivery":"IN_APP","reminders":[],"nextReviewInMinutes":80}"""
                )
                .put(
                    "assessments",
                    JSONArray()
                        .put(
                            fact("EARS")
                                .put(
                                    "followUp",
                                    JSONObject(
                                        """{"mode":"NOTIFY","kind":"QUIET","inMinutes":12,"text":"暂停播放","reviewInMinutes":33}"""
                                    ),
                                )
                        )
                        .put(
                            fact("WATER", "DRINK")
                                .put(
                                    "followUp",
                                    JSONObject("""{"mode":"REVIEW","reviewInMinutes":24}"""),
                                )
                        )
                        .put(fact("MIND")),
                )
        val cover = Coverage(turn)
        cover.add(first)
        assertEquals(3, cover.findings().size)
        assertEquals(
            listOf("MIND"),
            cover.repair()!!.getJSONObject("requiredDomains").keys().asSequence().toList(),
        )
        val partial = AnalysisResult.parse(cover.merge(first), turn)!!
        assertFalse(partial.replacesReminders)
        assertEquals(24, partial.nextReview)
        assertEquals("暂停播放", partial.reminders.single().text)
        assertEquals(listOf("DAY"), partial.reminders.single().refs)
        cover.add(
            JSONObject()
                .put(
                    "assessments",
                    JSONArray()
                        .put(fact("MIND").put("followUp", JSONObject("""{"mode":"NONE"}""")))
                        .put(fact("EARS").put("followUp", JSONObject("""{"mode":"NONE"}"""))),
                )
        )
        assertNull(cover.repair())
        val stored =
            AnalysisResult.decode(AnalysisResult.parse(cover.merge(first), turn)!!.encode())
        assertTrue(stored.replacesReminders)
        val state = NoticeState(turn.time.toLocalDate())
        state.adopt(stored, 670, requestedAt = 667)
        assertEquals(ActionKind.QUIET, state.queue.single().kind)
        assertEquals(679, state.queue.single().due)
        assertEquals(691, state.reviewAt)
    }

    @Test
    fun proseAndIncompleteOrOutOfScopeDecisionsCannotCreateReminders() {
        val turn =
            context.copy(
                payload =
                    JSONObject()
                        .put("requireFollowUp", true)
                        .put("requiredDomains", JSONObject().put("EARS", "耳朵"))
            )
        for (row in
            listOf(
                """{"mode":"NOTIFY","kind":"QUIET","inMinutes":0}""",
                """{"mode":"NOTIFY","kind":"WORKOUT","text":"散步","inMinutes":12}""",
                """{"mode":"REVIEW","reviewInMinutes":0}""",
                """{"mode":"NOTIFY","kind":"QUIET","text":"安静片刻","inMinutes":-1}""",
            )) {
            val answer =
                JSONObject(
                        """{"action":{"text":"继续工作","kind":"ROUTINE","basis":["DAY"]},"delivery":"IN_APP","reminders":[]}"""
                    )
                    .put(
                        "assessments",
                        JSONArray()
                            .put(
                                fact("EARS")
                                    .put("suggestion", "暂停播放")
                                    .put("followUp", JSONObject(row))
                            )
                            .put(
                                fact("WATER")
                                    .put(
                                        "followUp",
                                        JSONObject(
                                            """{"mode":"NOTIFY","kind":"WATER","text":"喝水","inMinutes":0}"""
                                        ),
                                    )
                            ),
                    )
            val cover = Coverage(turn)
            cover.add(answer)
            assertNotNull(cover.repair())
            val result = AnalysisResult.parse(cover.merge(answer), turn)!!
            assertTrue(result.reminders.isEmpty())
            assertNull(result.nextReview)
            assertFalse(result.replacesReminders)
        }
    }

    @Test
    fun repairRequestsMissingDomainsAndUnpricedMealsOnly() {
        val first =
            JSONObject(
                """{"action":{"text":"安排休息","kind":"REST","basis":["DAY"]},"delivery":"IN_APP","reminders":[{"kind":"WATER","inMinutes":37,"text":"带上杯子","basis":["DRINK"]}],"nextReviewInMinutes":49}"""
            )
        first.put(
            "assessments",
            JSONArray(AI_DOMAINS.keys.map { fact(it, if (it == "FUEL") "FAKE" else "DAY") }),
        )
        val cover = Coverage(context)
        cover.add(first)
        val patch = cover.repair()!!
        assertEquals(
            listOf("FUEL"),
            patch.getJSONObject("requiredDomains").keys().asSequence().toList(),
        )
        assertEquals(listOf("M0"), patch.getJSONArray("mealIds").strings())
        cover.add(
            JSONObject()
                .put("assessments", JSONArray().put(fact("FUEL", "M0")))
                .put(
                    "mealEstimates",
                    JSONArray()
                        .put(JSONObject("""{"id":"M0","low":210,"high":380,"basis":"参考份量"}""")),
                )
        )
        assertNull(cover.repair())
        val review = AnalysisResult.parse(cover.merge(first), context)!!
        assertTrue(review.missing.isEmpty())
        val stored = AnalysisResult.decode(review.encode())
        assertEquals(10, stored.findings.size)
        assertEquals(210, stored.mealEstimates.single().amount!!.low)
        val alerts = NoticeState(context.time.toLocalDate())
        alerts.adopt(stored, 667)
        val saved = NoticeState.read(alerts.date, alerts.encode())
        assertEquals(704, saved.queue.single().due)
        assertEquals(716, saved.reviewAt)
        assertEquals("带上杯子", saved.queue.single().text)
    }

    @Test
    fun invalidScheduleDoesNotDiscardGroundedStateOrIssueActions() {
        val first =
            JSONObject(
                """{"action":{"text":"应被拒绝的安排","kind":"MEAL","basis":["INVALID"]},"delivery":"NOTIFY","remindInMinutes":0}"""
            )
        first.put(
            "assessments",
            JSONArray().put(fact("WATER", "DRINK")).put(JSONObject.NULL).put(fact("MIND", "NONE")),
        )
        val cover = Coverage(context)
        cover.add(first)
        val merged = cover.merge(first)
        assertNull(AnalysisResult.parse(merged, context))
        val safe = AnalysisResult.observationsOnly(merged, context)!!
        assertEquals("分项WATER", safe.finding("WATER")!!.label)
        assertNull(safe.finding("MIND"))
        assertFalse(safe.canSchedule)
        assertTrue(safe.reminders.isEmpty())
        assertSame(Delivery.IN_APP, safe.delivery)
        val read = AnalysisResult.decode(safe.encode())
        assertFalse(read.canSchedule)
        assertEquals(9, read.missing.size)
        assertEquals(listOf("M0"), read.unpriced)
    }

    @Test
    fun anOmittedListCannotClearAcceptedAlertsAndAnExplicitEmptyListCan() {
        val state = NoticeState(context.time.toLocalDate())
        fun answer(items: JSONArray? = null) =
            AnalysisResult.parse(
                JSONObject(
                        """{"action":{"kind":"REST","text":"休息","basis":["DAY"]},"delivery":"IN_APP"}"""
                    )
                    .put("assessments", JSONArray().put(fact("WATER")))
                    .put("reminders", items),
                context,
            )!!
        val prior = ModelNotice(ActionKind.WATER, 611, 680, "喝水")
        state.queue = listOf(prior)
        state.reviewAt = 685
        state.adopt(answer(), 635)
        assertEquals(listOf(prior), state.queue)
        assertEquals(685, state.reviewAt)
        val corrupt =
            answer(
                JSONArray()
                    .put(JSONObject.NULL)
                    .put(PlannedNotice(ActionKind.SCREEN, 20, "离屏", listOf("DAY")).encode())
            )
        state.adopt(AnalysisResult.decode(corrupt.encode()), 653, requestedAt = 650)
        assertEquals(listOf(670, 680), state.queue.map { it.due })
        assertEquals(685, state.reviewAt)
        state.adopt(answer(JSONArray()), 655)
        assertTrue(state.queue.isEmpty())
        assertNull(state.reviewAt)
    }

    @Test
    fun hiddenGroupsAreNotRegardedAsMissedAnalyses() {
        val c =
            context.copy(
                payload = JSONObject().put("requiredDomains", JSONObject().put("MIND", "精神"))
            )
        val result =
            AnalysisResult.observationsOnly(
                JSONObject().put("assessments", JSONArray().put(fact("MIND"))),
                c,
            )!!
        assertTrue(result.missing.isEmpty())
        assertEquals(listOf("MIND"), result.requested)
    }
}
