package com.codezyu.dayplan

import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoAnalysisTest {
    private val knowledge = Knowledge(File("src/main/assets/knowledge.json").readText())
    private val date = LocalDateTime.of(2026, 12, 27, 18, 10)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val screen = ScreenUse(true, listOf(200 to 600))
    private val music = MusicTime(true, true, 1200, 60)
    private val local = PlatformTotals()
    private val event =
        CheckInEvent(
            27,
            date.atZone(zone).toInstant().toEpochMilli(),
            CheckInParser.parse("有点饿，能等到晚饭，眼睛也有点酸"),
        )
    private val options = AiSettings(enabled = true)

    private fun turn(
        settings: AiSettings = options,
        minutes: Long = 0,
        person: Profile? = null,
        change: (DailyBoard) -> DailyBoard = { it },
    ): AnalysisContext {
        val today = date.toLocalDate()
        val now = date.plusMinutes(minutes)
        val band =
            BandDay(
                today,
                sleepMinutes = 407,
                steps = 12345,
                stress = 12,
                latestHr = 88,
                latestHrMs = event.ms - 2400000,
            )
        val history =
            List(5) { BandDay(today.minusDays((it + 1).toLong()), sleepMinutes = 420 + it) }
        val p =
            person
                ?: Profile(
                    personalGoal = "某健康目标",
                    managed = setOf("private.chat"),
                    officeApps = setOf("office.chat"),
                )
        val record =
            DayRecord(
                Changes(events = listOf(Appointment(1200, 1230, "保密会议"))),
                Plan(
                    today,
                    listOf(
                        Block("privateId", Kind.FREE, 1080, 1110),
                        Block("dinner", Kind.DINNER, 1110, 1140),
                        Block("meeting", Kind.EVENT, 1200, 1230, title = "保密会议", fixed = true),
                        Block("walk", Kind.MOVE, 1230, 1250),
                    ),
                    Pace.USUAL,
                ),
                "",
                "",
            )
        val frame =
            BodyFrame(
                p,
                record,
                null,
                Insight(
                    band,
                    metrics =
                        listOf(PersonalMetric("SLEEP", "主睡眠", "分钟", 407, 422, 1, 5, 7, -15, "")),
                ),
                BandResult(BandAccess.CONNECTED, listOf(band) + history),
                emptyMap(),
            )
        val src = BodySources(now, zone, emptyList(), local, screen, music, listOf(event))
        val amount = Amount(null, null, 0, false, "未知")
        val board =
            DailyBoard(
                record.plan,
                amount,
                amount,
                0,
                0,
                null,
                null,
                12345,
                15,
                45,
                50,
                50,
                20,
                1,
                emptyList(),
                emptyList(),
                screen,
                music,
                local,
                BodyAssessment(
                    emptyList(),
                    BodyPolicy("""{"light":false,"offscreen":false}"""),
                    null,
                    "测量时活动未知",
                ),
                Journal(src.checkIns, today, zone),
                knowledgeIds = listOf("W01", "N01", "N05"),
                screen30 = 30,
                screen60 = 50,
                screen120 = 50,
            )
        return AnalysisInput.build(
            settings,
            frame,
            src,
            change(board),
            knowledge,
            listOf("离屏 · 有帮助"),
        )
    }

    private fun answer() =
        JSONObject(
            """{"assessments":[{"id":"FUEL","state":"轻微饥饿","basis":["R0","FOOD"],"reason":"本人刚报告饥饿","suggestion":"看看用餐安排","followUp":{"mode":"NONE"},"unknown":"上一餐摄入未知"}],"action":{"text":"先离屏","kind":"SCREEN","basis":["EYES","W01","T0"]},"hold":[{"what":"无需额外提醒","basis":["WISH","T1"],"release":"感受变化"}],"plan":{"move":{"target":"T3","startInMinutes":0},"basis":["WISH","T1"]},"delivery":"in_app","reviewOn":["晚餐变化"]}"""
        )

    @Test
    fun ruleQuestionsCanShareATurnWithoutLeakingInactiveInputsOrCallingEveryMinute() {
        val meal = AdviceRule.examples.single()
        val timed =
            AdviceRule(
                name = "通勤前准备",
                trigger = AdviceTrigger.BLOCK,
                block = Kind.DINNER,
                before = 15,
                condition = "需要准备时",
                output = "给我准备清单",
            )
        val opts =
            options.copy(
                adviceRules = listOf(meal, timed, timed.copy(name = "已暂停的要求", enabled = false))
            )
        val early = turn(opts)
        assertEquals(
            listOf("Q0"),
            early.payload.getJSONArray("adviceRequests").objects().map { it.getString("id") },
        )
        assertFalse(early.payload.toString().contains("给我准备清单"))
        val due = turn(opts, 5)
        val requests = due.payload.getJSONArray("adviceRequests").objects()
        assertEquals(listOf("Q0", "Q1"), requests.map { it.getString("id") })
        assertFalse(due.payload.toString().contains("已暂停的要求"))
        assertTrue("R0" in requests.first().getJSONArray("inputs").strings())
        assertTrue("R0" !in requests.last().getJSONArray("inputs").strings())
        val mealSlot =
            due.payload
                .getJSONArray("facts")
                .objects()
                .single { it.getString("id") == "MEALS" }
                .getJSONObject("fields")
                .getJSONArray("slots")
                .objects()
                .single()
        assertEquals(15, mealSlot.getInt("fromMinutes"))
        assertEquals("晚餐", mealSlot.getString("name"))
        assertNotEquals(early.token, due.token)
        assertEquals(due.token, turn(opts, 6).token)
        val restricted = turn(opts.copy(journal = false), 5)
        assertEquals(
            "Q1",
            restricted.payload.getJSONArray("adviceRequests").objects().single().getString("id"),
        )
        assertFalse(restricted.payload.toString().contains(meal.name))
        assertFalse(restricted.payload.toString().contains(meal.output))
        assertEquals(opts, AiSettings.decode(opts.encode()))
        assertTrue(
            AiSettings.decode(opts.copy(adviceRules = emptyList()).encode()).adviceRules.isEmpty()
        )
    }

    @Test
    fun actionableMealDoesNotReplaceIntakeOrSendAnUnrequestedNotice() {
        val ctx = turn()
        val extra =
            JSONObject()
                .put("id", "Q0")
                .put("basis", JSONArray().put("MEALS").put("R0"))
                .put("suggestion", "晚餐可以点番茄鸡蛋、青菜和一小碗米饭")
                .put(
                    "step",
                    JSONObject().put("kind", "MEAL").put("portion", "一小碗米饭").put("inMinutes", 0),
                )
                .put("reason", "快到下一餐，有饥饿感")
                .put("confidence", "MEDIUM")
                .put(
                    "followUp",
                    JSONObject()
                        .put("mode", "NOTIFY")
                        .put("kind", "MEAL")
                        .put("text", "看一下用餐建议")
                        .put("inMinutes", 5),
                )
        val reply = answer().apply { getJSONArray("assessments").put(extra) }
        val parsed = AnalysisResult.parse(reply, ctx)!!
        val saved = AnalysisResult.decode(parsed.encode())
        val tip = saved.finding("Q0")!!
        assertEquals("FUEL", tip.target)
        assertEquals("下一餐怎么吃", tip.adviceTitle)
        assertEquals(Confidence.MEDIUM, tip.confidence)
        assertTrue(tip.suggestion.contains("一小碗米饭"))
        assertTrue(saved.mealEstimates.isEmpty())
        assertTrue(saved.reminders.isEmpty())
        val scope = Coverage(ctx)
        scope.add(reply)
        assertEquals(1, scope.repair()!!.getJSONArray("adviceRequests").length())
        val allowed =
            turn(
                options.copy(adviceRules = listOf(AdviceRule.examples.single().copy(notify = true)))
            )
        val accepted = AnalysisResult.parse(reply, allowed)!!
        assertEquals("看一下用餐建议", accepted.reminders.single().text)
        assertEquals(1095, accepted.finding("Q0")!!.plannedAt)
        assertEquals(tip.suggestion, accepted.finding("Q0")!!.suggestion)
        extra.put("basis", JSONArray().put("PULSE"))
        assertNull(AnalysisResult.parse(reply, allowed)!!.finding("Q0"))
        extra
            .put("skip", true)
            .put("followUp", JSONObject().put("mode", "REVIEW").put("reviewInMinutes", 10))
        val deferred = AnalysisResult.parse(reply, allowed)!!
        assertNull(deferred.finding("Q0"))
        assertEquals(10, deferred.nextReview)
        assertTrue(deferred.reminders.isEmpty())
    }

    @Test
    fun observationOriginUnitsAgeAndSourceRequirementsAreScoped() {
        val ctx = turn()
        val data = ctx.payload
        val facts = data.getJSONArray("facts").objects().associateBy { it.getString("id") }
        fun fields(id: String) = facts.getValue(id).getJSONObject("fields")
        assertEquals("DEVICE_ESTIMATE", facts.getValue("SLEEP").getString("type"))
        assertEquals(407, fields("SLEEP").getInt("value"))
        assertEquals(422, fields("SLEEP").getInt("referenceMedian"))
        assertEquals(40, fields("PULSE").getInt("sampleAgeMinutes"))
        assertEquals(88, fields("PULSE").getInt("bpm"))
        assertEquals(45, fields("EYES").getInt("computerEstimatedMinutes"))
        assertEquals(15, fields("EYES").getInt("phoneObservedMinutes"))
        assertEquals(50, fields("EYES").getInt("unionMinutes"))
        assertTrue(fields("WATER").isNull("recorded"))
        assertEquals("SELF_REPORT", facts.getValue("R0").getString("type"))
        assertEquals(
            listOf("SLEEP"),
            data.getJSONObject("domainBasis").getJSONArray("MIND").strings(),
        )
        assertFalse("WATER" in data.getJSONArray("allowedNotices").strings())
        assertFalse(data.getJSONObject("actionUnits").has("water"))
        val limited = turn(options.copy(health = false, exposure = false, journal = false))
        val limitedBasis = limited.payload.getJSONObject("domainBasis")
        assertFalse(limitedBasis.has("SLEEP"))
        assertFalse(limitedBasis.has("EARS"))
        assertFalse(limitedBasis.has("WATER"))
    }

    @Test
    fun targetsAreScopedAndMeasurementsNeverAppearInModelInput() {
        val person =
            Profile(
                waterAllowed = true,
                waterGoalMl = 1800,
                foodLimitKcal = 2270,
                measurements = Measurements(1992, 178.5, 68.25, Sex.MALE),
            )
        val model =
            turn(person = person) {
                    it.copy(
                        water = it.water.copy(recorded = 200, unquantified = true),
                        lastDrinkMinute = 1087,
                    )
                }
                .payload
        val facts = model.getJSONArray("facts").objects().associateBy { it.getString("id") }
        val drink = facts.getValue("DRINK").getJSONObject("fields")
        assertEquals(1800, drink.getInt("minimumMl"))
        assertEquals(200, drink.getInt("recordedMl"))
        assertEquals(3, drink.getInt("minutesSinceLastRecord"))
        assertTrue(drink.getInt("paceMl") > 200)
        assertTrue(model.getBoolean("requireWaterCheck"))
        assertEquals(
            2270,
            facts.getValue("FOOD_LIMIT").getJSONObject("fields").getInt("maximumKcal"),
        )
        assertTrue(
            model.getJSONObject("actionUnits").getJSONObject("water").getBoolean("adultConfirmed")
        )
        for (field in
            listOf(
                "1992",
                "178.5",
                "68.25",
                "MALE",
                "birthYear",
                "weightKg",
                "heightCm",
            )) assertFalse(field, model.toString().contains(field))
        val hidden = turn(options.copy(journal = false), person = person).payload
        assertFalse(hidden.toString().contains("minimumMl"))
        assertFalse(hidden.toString().contains("FOOD_LIMIT"))
        assertFalse(hidden.getBoolean("requireWaterCheck"))
        assertFalse(
            turn(person = person) { it.copy(water = it.water.copy(recorded = 1850)) }
                .payload
                .getBoolean("requireWaterCheck")
        )
    }

    @Test
    fun personalFactsAndOnlyTheSelectedScopesLeaveTheDevice() {
        val all = turn().payload.toString()
        assertTrue(all.contains("近半小时用屏 30 分钟，近一小时 50 分钟，近两小时 50 分钟"))
        assertFalse(turn(options.copy(exposure = false)).payload.toString().contains("近半小时用屏"))
        listOf("407", "12345", "422", "饥饿", "有帮助", "EYES", "MEDIA", "未知").forEach {
            assertTrue(it, all.contains(it))
        }
        listOf(
                "保密会议",
                "某健康目标",
                "private.chat",
                "office.chat",
                "privateId",
                "2026-12-27",
                "18:10",
                "latestHrMs",
                event.ms.toString(),
            )
            .forEach { assertFalse(it, all.contains(it)) }
        val limited =
            turn(options.copy(health = false, exposure = false, journal = false)).payload.toString()
        for (k in listOf("407", "12345", "饥饿", "媒体", "EYES", "MEDIA", "有帮助", "THIRST")) assertFalse(
            k,
            limited.contains(k),
        )
        assertTrue(limited.contains("晚餐"))
        assertEquals(turn().token, turn(minutes = 1).token)
        assertNotEquals(turn().token, turn(options.copy(health = false)).token)
    }

    @Test
    fun unsentAndSentTimesAreScopedWithoutSharingNotificationTextOrTriggeringMoreCalls() {
        val actions: (DailyBoard) -> DailyBoard = {
            it.copy(
                pendingActions =
                    listOf(TimedAction(1115, setOf(ActionKind.WATER, ActionKind.SCREEN), "私人行动正文")),
                sentActions = mapOf(ActionKind.WATER to 1068),
            )
        }
        val visible = turn(change = actions)
        assertEquals(2, visible.payload.getJSONArray("rechecks").length())
        assertEquals(
            25,
            visible.payload.getJSONArray("rechecks").getJSONObject(0).getInt("inMinutes"),
        )
        assertTrue(visible.evidence.getValue("SENT").contains("22 分钟"))
        assertFalse(visible.payload.toString().contains("私人行动正文"))
        assertTrue(visible.evidence.getValue("WATER").contains("0 次记录"))
        assertFalse(visible.evidence.getValue("FOOD").contains("没有吃"))
        assertEquals(turn().token, visible.token)
        val hidden = turn(options.copy(journal = false), change = actions)
        assertFalse(hidden.evidence.containsKey("SENT"))
        assertFalse(hidden.evidence.containsKey("WATER"))
        assertEquals(
            "SCREEN",
            hidden.payload.getJSONArray("rechecks").objects().single().getString("kind"),
        )
        val after = turn { it.copy(lastDrinkMinute = 1021) }
        assertTrue(after.evidence.getValue("WATER").contains("已确认喝过"))
        assertNotEquals(visible.token, after.token)
    }

    @Test
    fun oneSystemPromptIsSharedAndBothLegacyOverridesSurvive() {
        val old = AiSettings.decode("""{"UNDERSTAND":"保留体感","ANALYSE":"说重点"}""")
        assertTrue(old.systemPrompt.contains("保留体感"))
        assertTrue(old.systemPrompt.contains("说重点"))
        val saved = AiSettings.decode(old.withPrompt("  用一句话  ").encode())
        for (task in PromptTask.entries) {
            val messages = GoClient().request(saved, task, JSONObject()).getJSONArray("messages")
            assertEquals("用一句话", messages.getJSONObject(0).getString("content"))
            assertTrue(messages.getJSONObject(1).getString("content").contains("format"))
        }
        assertEquals(Prompts.default, saved.withPrompt("").systemPrompt)
        assertFalse(AiSettings.decode(null).enabled)
    }

    @Test
    fun scheduledAdviceUsesOnlyOpenScopesAndCannotMoveMeals() {
        val ctx = turn()
        assertFalse(ctx.movable.containsKey("T1"))
        val mealMove = answer()
        mealMove.getJSONObject("plan").getJSONObject("move").put("target", "T1")
        assertNull(AnalysisResult.parse(mealMove, ctx))
        val future = answer().put("delivery", "notify").put("remindInMinutes", 18)
        future.getJSONObject("action").put("durationSeconds", 60)
        future.getJSONArray("hold").getJSONObject(0).put("kind", "MOVEMENT")
        val result = AnalysisResult.parse(future, ctx)!!
        assertEquals(ActionKind.MOVEMENT, AnalysisResult.decode(result.encode()).hold.single().kind)
        assertEquals(18, result.remindInMinutes)
        assertEquals(18, AnalysisResult.decode(result.encode()).remindInMinutes)
        val restricted = turn(options.copy(health = false, exposure = false, journal = false))
        assertEquals(0, restricted.payload.getJSONArray("rechecks").length())
        assertFalse(restricted.payload.toString().contains("最近饮水"))
    }

    @Test
    fun httpShapeAndCitationValidation() {
        val ctx = turn()
        val model = GoClient { key, body ->
            assertEquals("dummy", key)
            assertTrue(body.has("messages"))
            JSONObject()
                .put(
                    "choices",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("finish_reason", "stop")
                                .put("message", JSONObject().put("content", answer().toString()))
                        ),
                )
        }
        val result =
            model.complete("dummy", model.request(options, PromptTask.ANALYSE, ctx.payload))
        val review = AnalysisResult.parse(result!!, ctx)!!
        assertEquals(ActionKind.SCREEN, review.kind)
        assertEquals("walk", review.intent.moveId)
        assertFalse("T1" in ctx.movable)
        assertEquals("先离屏", AnalysisResult.decode(review.encode()).action.label)
        assertFalse(AnalysisResult.decode(review.encode()).intent.adjusts)
        for (id in listOf("W01", "MISSING", "T2")) {
            val bad = answer()
            bad.getJSONObject("action").put("basis", JSONArray().put(id))
            assertNull(AnalysisResult.parse(bad, ctx))
        }
        val move = answer()
        move.getJSONObject("plan").getJSONObject("move").put("target", "T2")
        assertNull(AnalysisResult.parse(move, ctx))
        assertNull(AnalysisResult.parse(JSONObject(), ctx))
        assertNull(GoClient { _, _ -> JSONObject() }.complete("dummy", JSONObject()))
    }
}
