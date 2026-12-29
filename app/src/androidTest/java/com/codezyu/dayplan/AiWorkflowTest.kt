package com.codezyu.dayplan

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AiWorkflowTest {
    private val ctx
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val now = LocalDateTime.of(2026, 12, 27, 18, 10)
    private val date = now.toLocalDate()
    private val stamp = now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val settings = AiSettings(enabled = true, systemPrompt = "回答简短")

    @Test
    fun previousDatabaseAddsJournalWithoutResettingSecrets() {
        val name = "dayplan-040-${UUID.randomUUID()}.db"
        try {
            ctx.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("CREATE TABLE option (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
                db.execSQL(
                    "CREATE TABLE intake (id INTEGER PRIMARY KEY, at_ms INTEGER NOT NULL, kind TEXT NOT NULL, amount INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE body_history(day TEXT NOT NULL, minute INTEGER NOT NULL, state TEXT NOT NULL, PRIMARY KEY(day,minute))"
                )
                db.execSQL("INSERT INTO intake VALUES (1,2000,'WATER',350)")
                db.execSQL(
                    """INSERT INTO body_history VALUES ('2026-12-27',500,'{"states":{"MIND":"状态样例"}}')"""
                )
                val staging = "key-${UUID.randomUUID()}.db"
                try {
                    Store(ctx, staging).use { source ->
                        source.saveKey("fixture-040")
                        source.readableDatabase
                            .rawQuery("SELECT value FROM option WHERE name='api_key'", null)
                            .use { row ->
                                assertTrue(row.moveToFirst())
                                db.execSQL(
                                    "INSERT INTO option VALUES('api_key',?)",
                                    arrayOf(row.getString(0)),
                                )
                            }
                    }
                } finally {
                    ctx.deleteDatabase(staging)
                }
                db.version = 3
            }
            Store(ctx, name).use {
                assertEquals("fixture-040", it.key())
                assertFalse(it.aiSettings().enabled)
                assertEquals(350, it.intake(0, 9999).single().amount)
                assertEquals("状态样例", it.recentBody(date).single().labels["MIND"])
                it.saveAiSettings(settings)
                it.recordCheckIn(CheckInParser.parse("喝了 250ml 水，现在有点恶心"), stamp)
            }
            Store(ctx, name).use {
                assertEquals(settings, it.aiSettings())
                val data = it.checkIns(stamp - 1, stamp).single()
                assertEquals(250, data.data.waterMl)
                assertEquals(Feeling.NAUSEA, data.data.feelings.single().kind)
                it.removeCheckIn(data.id)
                assertTrue(it.checkIns(0, stamp).isEmpty())
                assertEquals("fixture-040", it.key())
            }
        } finally {
            ctx.deleteDatabase(name)
        }
    }

    private fun envelope(json: JSONObject) =
        JSONObject()
            .put(
                "choices",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("message", JSONObject().put("content", json.toString()))
                            .put("finish_reason", "stop")
                    ),
            )

    private fun response(body: JSONObject): JSONObject {
        val data =
            JSONObject(body.getJSONArray("messages").getJSONObject(1).getString("content"))
                .getJSONObject("data")
        val groups = data.getJSONObject("domainBasis")
        return JSONObject(
                """{"action":{"text":"暂时离屏","kind":"SCREEN","durationSeconds":60,"basis":["DAY"]},"hold":[],"delivery":"in_app","reviewOn":["本人反馈"]}"""
            )
            .put(
                "assessments",
                org.json.JSONArray(
                    AI_DOMAINS.keys.map { k ->
                        JSONObject()
                            .put("id", k)
                            .put("state", "已分析")
                            .put("reason", "基于日程")
                            .put("suggestion", "观察")
                            .put("actionable", false)
                            .put("followUp", JSONObject().put("mode", "NONE"))
                            .put(
                                "basis",
                                org.json
                                    .JSONArray()
                                    .put(groups.optJSONArray(k)?.optString(0) ?: "DAY"),
                            )
                    } +
                        data.optJSONArray("adviceRequests").validRows().map {
                            JSONObject()
                                .put("id", it.getString("id"))
                                .put("skip", true)
                                .put("followUp", JSONObject().put("mode", "NONE"))
                        }
                ),
            )
    }

    @Test
    fun amountAndPreviousActionsFollowTheirOriginalRowsThroughMissingAndCorrectedMeals() {
        val app = ctx.applicationContext as DayApp
        org.junit.Assume.assumeTrue(app.store.profile() == null && !app.store.hasKey())
        var clock = now
        val observed = mutableListOf<JSONObject>()
        var feedPrices = true
        val engine =
            Engine(
                app,
                GoClient { _, body ->
                    val data =
                        JSONObject(
                                body.getJSONArray("messages").getJSONObject(1).getString("content")
                            )
                            .getJSONObject("data")
                    observed.add(data)
                    val answer = response(body)
                    val rows = answer.getJSONArray("assessments").objects()
                    for (row in rows) {
                        val id = row.getString("id")
                        row.put("suggestion", "行动$id")
                            .put("actionable", id == "EYES" || id == "MIND")
                            .put(
                                "step",
                                JSONObject()
                                    .put("kind", "SCREEN")
                                    .put("durationSeconds", 60)
                                    .put("inMinutes", 0),
                            )
                    }
                    if (feedPrices)
                        answer.put(
                            "mealEstimates",
                            JSONArray().put(EstimateMeal("M0", 600, 800, "常见份量").json()),
                        )
                    envelope(answer)
                },
            ) {
                clock
            }
        fun settle() =
            runBlocking {
                    withTimeout(15_000) {
                        engine.analysis.state.first { !it.pending && it.review != null }
                    }
                }
                .review!!
        try {
            assertNull(engine.setProfile(Profile(reminders = false), clock).error)
            engine.configure(settings, "test-only")
            engine.changeFacts { recordCheckIn(CheckInParser.parse("午餐小炒黄牛肉"), stamp) }
            engine.refresh(clock, false)
            val first = settle()
            val action = first.steps().single { it.domain == "EYES" }
            assertNull(engine.respond(date, action.key, Response.DONE, clock).error)
            assertEquals(Response.DONE, app.store.responses(date)[action.key])
            assertNull(app.store.responses(date)[first.steps().single { it.domain == "MIND" }.key])
            feedPrices = false
            clock = now.plusMinutes(1)
            engine.changeFacts { recordCheckIn(CheckInParser.parse("晚餐汤面"), stamp + 60_000) }
            val during = engine.refresh(clock, false)!!
            assertEquals(600..800, during.energy.estimates)
            assertTrue(during.energy.unquantified)
            val pending = settle()
            assertEquals(listOf("M0"), pending.result.unpriced)
            val progress = observed.last().getJSONArray("previousActions").objects()
            assertTrue(progress.single { it.getString("domain") == "EYES" }.getBoolean("completed"))
            assertFalse(
                progress.single { it.getString("domain") == "MIND" }.getBoolean("completed")
            )
            assertFalse(observed.last().toString().contains(action.key))
            assertEquals(600..800, engine.refresh(clock, false)!!.energy.estimates)
            assertEquals(
                600,
                app.store.checkIns(0, stamp + 60_000).last().data.savedMeals.values.single().low,
            )
        } finally {
            engine.clear()
        }
    }

    @Test
    fun waterBehindPaceIsRepairedAndRecheckedWithoutInventingAPush() {
        val app = ctx.applicationContext as DayApp
        org.junit.Assume.assumeTrue(app.store.profile() == null && !app.store.hasKey())
        var clock = now
        val inputs = mutableListOf<JSONObject>()
        var phase = 0
        val engine =
            Engine(
                app,
                GoClient { _, body ->
                    val data =
                        JSONObject(
                                body.getJSONArray("messages").getJSONObject(1).getString("content")
                            )
                            .getJSONObject("data")
                    inputs.add(data)
                    if (phase == 0) throw java.io.IOException("offline")
                    val answer = response(body).put("reminders", JSONArray())
                    val water =
                        answer.getJSONArray("assessments").objects().first {
                            it.getString("id") == "WATER"
                        }
                    if (phase == 1 && data.optBoolean("repair"))
                        water.put(
                            "followUp",
                            JSONObject().put("mode", "REVIEW").put("reviewInMinutes", 12),
                        )
                    if (phase >= 2)
                        water.put(
                            "followUp",
                            JSONObject()
                                .put("mode", "NOTIFY")
                                .put("kind", "WATER")
                                .put("text", "小口喝水")
                                .put("amountMl", 150)
                                .put("inMinutes", 6),
                        )
                    envelope(answer)
                },
            ) {
                clock
            }
        fun settle() = runBlocking {
            withTimeout(15_000) { engine.analysis.state.first { !it.pending } }
        }
        try {
            val profile =
                Profile(
                    reminders = true,
                    waterAllowed = true,
                    waterGoalMl = 1700,
                    quickWaterMl = 50,
                    dinner = 1200,
                    workDays = emptySet(),
                )
            assertNull(engine.setProfile(profile, clock).error)
            engine.configure(settings.copy(adviceRules = emptyList()), "test-only")
            engine.changeFacts {
                recordCheckIn(CheckIn(waterMl = 200), stamp - 3 * 60_000)
                repeat(3) {
                    recordCheckIn(CheckIn(drinkUnknown = true), stamp - (it + 1) * 60 * 60_000L)
                }
            }
            engine.refresh(clock, false)
            assertNotNull(settle().message)
            val state = app.store.notificationState(date)
            assertTrue(state.queue.isEmpty())
            assertEquals(1100, state.reviewAt)
            assertEquals(1, inputs.size)
            val original = inputs.first()
            val facts = original.getJSONArray("facts").objects().associateBy { it.getString("id") }
            assertEquals(200, facts.getValue("DRINK").getJSONObject("fields").getInt("recordedMl"))
            assertEquals(
                3,
                facts.getValue("DRINK").getJSONObject("fields").getInt("unknownAmounts"),
            )
            assertTrue(original.getBoolean("requireWaterCheck"))
            phase = 1
            clock = now.plusMinutes(10)
            engine.refresh(clock, false)
            val checked = settle().review!!
            assertTrue(checked.result.canSchedule)
            assertEquals(12, checked.result.nextReview)
            assertEquals(listOf("WATER"), inputs.last().getJSONArray("missingDecisions").strings())
            assertTrue(app.store.notificationState(date).queue.isEmpty())
            assertEquals(1112, app.store.notificationState(date).reviewAt)
            phase = 2
            clock = now.plusMinutes(22)
            engine.refresh(clock, false)
            val approved = settle().review!!
            val queued =
                app.store.notificationState(date).queue.single { it.kind == ActionKind.WATER }
            assertEquals(1118, queued.due)
            assertTrue(queued.text.contains("150 毫升"))
            assertEquals(approved.steps().first { it.domain == "WATER" }.key, queued.stepKey)
            clock = now.plusMinutes(23)
            assertNull(
                engine.respond(date, queued.stepKey!!, Response.DONE, clock, waterMl = 50).error
            )
            settle()
            val water =
                app.store.checkIns(0, stamp + 23 * 60_000).filter { it.data.waterMl != null }
            assertEquals(listOf(50, 200), water.map { it.data.waterMl })
            assertEquals(Response.DONE, app.store.responses(date)[queued.stepKey])
        } finally {
            engine.clear()
        }
    }

    @Test
    fun aSingleFeasiblePlanStillGetsAnalysisAndKeepsDinner() {
        val app = ctx.applicationContext as DayApp
        org.junit.Assume.assumeTrue(app.store.profile() == null && !app.store.hasKey())
        val calls = AtomicInteger()
        var sent: JSONObject? = null
        val fake = GoClient { _, body ->
            calls.incrementAndGet()
            sent = body
            val payload =
                JSONObject(body.getJSONArray("messages").getJSONObject(1).getString("content"))
                    .getJSONObject("data")
            val dinner =
                payload.getJSONArray("schedule").objects().single { it.getString("kind") == "晚餐" }
            assertFalse(dinner.getBoolean("movable"))
            val reply = response(body)
            val request = payload.getJSONArray("adviceRequests").objects().single()
            assertEquals("FUEL", request.getString("target"))
            val suggestion =
                reply.getJSONArray("assessments").objects().single {
                    it.getString("id") == request.getString("id")
                }
            suggestion.remove("skip")
            suggestion
                .put("reason", "接下来是晚餐，你说现在有点饿")
                .put("basis", JSONArray().put("MEALS").put("R0"))
                .put("suggestion", "晚餐可以点番茄鸡蛋、炒青菜和一小碗米饭")
                .put(
                    "step",
                    JSONObject().put("kind", "MEAL").put("portion", "一小碗米饭").put("inMinutes", 0),
                )
            envelope(reply)
        }
        val engine = Engine(app, fake) { now }
        try {
            val p =
                Profile(
                    leave = 1110,
                    workDays = emptySet(),
                    movement = false,
                    shortBreaks = false,
                    reminders = false,
                )
            assertNull(engine.setProfile(p, now).error)
            engine.configure(settings, "test-only")
            engine.changeFacts { recordCheckIn(CheckInParser.parse("我现在很饿"), stamp) }
            engine.refresh(now, false)
            val done = runBlocking {
                withTimeout(15000) {
                    engine.analysis.state.first { it.review != null || it.message != null }
                }
            }
            assertNotNull(done.message, done.review)
            assertTrue(done.review!!.result.finding("Q0")!!.suggestion.contains("番茄鸡蛋"))
            assertEquals(
                "回答简短",
                sent!!.getJSONArray("messages").getJSONObject(0).getString("content"),
            )
            val moved = engine.snapshot(now)!!.today.plan
            assertTrue(moved.ai)
            assertEquals(1110, moved.blocks.single { it.kind == Kind.DINNER }.start)
            assertEquals(0, moved.workMinutes)
            engine.refresh(now, false)
            assertEquals(1, calls.get())
            assertEquals(moved, engine.snapshot(now)!!.today.plan)
            val afterRestart = Engine(app, fake) { now }
            afterRestart.refresh(now, false)
            assertEquals(done.review!!.id, afterRestart.analysis.state.value.review!!.id)
            assertEquals(1, calls.get())
            app.store.rate(done.review!!.id, ActionEffect.HELPED)
            assertTrue(app.store.experience(date).single().contains("有帮助"))
        } finally {
            engine.clear()
        }
    }

    @Test
    fun mealAndBodyRepairKeepBothMealsAndSeparateYesterdayAfterRestart() {
        val app = ctx.applicationContext as DayApp
        org.junit.Assume.assumeTrue(app.store.profile() == null && !app.store.hasKey())
        val inputs = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        val fake = GoClient { _, body ->
            val data =
                JSONObject(body.getJSONArray("messages").getJSONObject(1).getString("content"))
                    .getJSONObject("data")
            inputs += data
            fun meal(id: String, low: Int) = EstimateMeal(id, low, low + 20, "根据食物份量估算").json()
            val reply = response(body)
            val rows = reply.getJSONArray("assessments").objects()
            val repair = data.optBoolean("repair")
            reply
                .put(
                    "assessments",
                    JSONArray(rows.filter { (it.getString("id") == "MIND") == repair }),
                )
                .put(
                    "mealEstimates",
                    if (repair) JSONArray().put(meal("M1", 330))
                    else JSONArray().put(meal("M0", 180)).put(meal("M2", 490)),
                )
            envelope(reply)
        }
        val engine = Engine(app, fake) { now }
        try {
            assertNull(engine.setProfile(Profile(reminders = false), now).error)
            engine.configure(settings, "test-only")
            val initial = app.store.localFacts(0, stamp)
            assertSame(initial, app.store.localFacts(0, stamp))
            engine.changeFacts {
                recordCheckIn(CheckInParser.parse("晚饭一份咖喱饭"), stamp - 86400000)
                recordCheckIn(CheckInParser.parse("早餐一杯牛奶午餐两个包子"), stamp)
            }
            assertNotSame(initial, app.store.localFacts(0, stamp))
            engine.refresh(now, false)
            val done = runBlocking {
                withTimeout(15000) {
                    engine.analysis.state.first { it.review != null || it.message != null }
                }
            }
            assertNotNull(done.message, done.review)
            assertEquals(2, inputs.size)
            assertEquals(listOf("M0", "M1", "M2"), inputs[0].getJSONArray("mealIds").strings())
            assertTrue(inputs[1].getBoolean("repair"))
            assertEquals(
                listOf("MIND"),
                inputs[1].getJSONObject("requiredDomains").keys().asSequence().toList(),
            )
            assertEquals(listOf("M1"), inputs[1].getJSONArray("mealIds").strings())
            val report = done.review!!.result
            assertTrue(report.missing.isEmpty())
            assertTrue(report.unpriced.isEmpty())
            val restored = Engine(app, fake) { now }
            val latest = restored.refresh(now, false)!!
            assertEquals(2, inputs.size)
            assertEquals(510..550, latest.energy.estimates)
            assertNull(latest.energy.recorded)
            assertFalse(latest.energy.unquantified)
            assertEquals(
                490,
                latest.journal
                    .assessedMeals(restored.analysis.state.value.review!!.result)
                    .single { it.input.previousDay }
                    .amount!!
                    .low,
            )
            assertEquals("已分析", latest.body.domains.single { it.id == "MIND" }.state)
            assertNull(latest.water.recorded)
        } finally {
            engine.clear()
        }
    }

    @Test
    fun failedRefreshKeepsTheReviewAndRetriesTransportOnlyOnceWithoutPolling() {
        val app = ctx.applicationContext as DayApp
        org.junit.Assume.assumeTrue(app.store.profile() == null && !app.store.hasKey())
        var time = now
        val calls = AtomicInteger()
        val engine =
            Engine(
                app,
                GoClient { _, body ->
                    when (calls.incrementAndGet()) {
                        1 -> envelope(response(body))
                        2 -> throw java.io.IOException()
                        3 -> throw GoFailure(503)
                        else -> throw GoFailure(401)
                    }
                },
            ) {
                time
            }
        fun settled() = runBlocking {
            withTimeout(15000) { engine.analysis.state.first { !it.pending } }
        }
        try {
            assertNull(
                engine.setProfile(Profile(reminders = false, workDays = emptySet()), time).error
            )
            engine.configure(settings, "test-only")
            engine.refresh(time, false)
            val original = settled().review!!.id
            engine.refresh(time, false, forceAI = true)
            val offline = settled()
            assertEquals(original, offline.review!!.id)
            assertTrue(offline.message!!.contains("重试"))
            engine.refresh(time, false)
            assertEquals(2, calls.get())
            time = now.plusMinutes(2)
            engine.refresh(time, false)
            assertEquals(original, settled().review!!.id)
            assertEquals(3, calls.get())
            time = now.plusMinutes(4)
            engine.refresh(time, false)
            assertFalse(settled().message!!.contains("自动重试"))
            assertEquals(3, calls.get())
            engine.refresh(time, false, forceAI = true)
            assertTrue(settled().message!!.contains("未授权"))
            time = now.plusMinutes(6)
            engine.refresh(time, false)
            assertEquals(original, settled().review!!.id)
            assertEquals(4, calls.get())
            assertEquals(1, app.store.reviews(date).size)
        } finally {
            engine.clear()
        }
    }

    @Test
    fun actualEveningWindowUsesActivityOnlyAndRepairsAnUnscheduledExercise() {
        val app = ctx.applicationContext as DayApp
        org.junit.Assume.assumeTrue(app.store.profile() == null && !app.store.hasKey())
        val evening = LocalDateTime.of(2025, 5, 13, 21, 30)
        val requests = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        val engine =
            Engine(
                app,
                GoClient { _, body ->
                    val payload =
                        JSONObject(
                                body.getJSONArray("messages").getJSONObject(1).getString("content")
                            )
                            .getJSONObject("data")
                    requests += payload
                    val reply = response(body)
                    if (payload.optBoolean("repair")) {
                        val exercise =
                            reply
                                .getJSONArray("assessments")
                                .objects()
                                .single { it.getString("id") == "EXERCISE" }
                                .put("basis", JSONArray().put("ACTIVE_GOAL").put("OFF_WORK"))
                                .put(
                                    "afterWork",
                                    JSONObject(
                                        """{"decision":"MOVE","activity":"室内走动","intensity":"轻松","minutes":8,"startInMinutes":0,"notify":false}"""
                                    ),
                                )
                        reply.put("assessments", JSONArray().put(exercise))
                    }
                    envelope(reply)
                },
            ) {
                evening
            }
        try {
            val p =
                Profile(
                    wake = 480,
                    office = 630,
                    lunch = 780,
                    restStart = 810,
                    resume = 840,
                    leave = 1260,
                    dinner = 1110,
                    bed = 1410,
                    commute = 30,
                    reminders = false,
                    activeKcalGoal = 360,
                    workDays = (1..7).toSet(),
                )
            assertNull(engine.setProfile(p, evening).error)
            engine.configure(AiSettings(enabled = true), "test-only")
            val source =
                app.body.collect(
                    evening,
                    PlatformTotals(available = true, activeKcal = 185, totalKcal = 1710),
                )
            engine.refresh(evening, false, observations = source)
            val result = runBlocking {
                withTimeout(15000) { engine.analysis.state.first { !it.pending } }
            }
            assertNotNull(result.message, result.review)
            assertEquals(2, requests.size)
            val facts = requests.first().getJSONArray("facts").objects()
            val progress = facts.single { it.getString("id") == "ACTIVE_GOAL" }.getString("value")
            assertTrue(progress.contains("目标 360 千卡"))
            assertTrue(progress.contains("距目标 175 千卡"))
            assertFalse(progress.contains("1710"))
            assertEquals(
                listOf("EXERCISE"),
                requests.last().getJSONObject("requiredDomains").keys().asSequence().toList(),
            )
            val advice = result.review!!.result.afterWork!!
            assertEquals(1290, advice.start)
            assertEquals("室内走动", advice.activity)
            assertEquals(advice, app.store.reviews(evening.toLocalDate()).first().result.afterWork)
            val restricted = engine.analysis.preview(AiSettings(enabled = true, health = false))!!
            val data =
                JSONObject(
                        JSONObject(restricted)
                            .getJSONArray("messages")
                            .getJSONObject(1)
                            .getString("content")
                    )
                    .getJSONObject("data")
            assertFalse(data.has("afterWork"))
            assertFalse(data.getJSONObject("requiredDomains").has("EXERCISE"))
            assertTrue(
                data.getJSONArray("facts").objects().none {
                    it.getString("id") in setOf("ACTIVE_GOAL", "BURN", "OFF_WORK")
                }
            )
        } finally {
            engine.clear()
        }
    }

    @Test
    fun refreshRepairAndNetworkFailureNeverReplaceAnEarlierJudgementWithProgress() {
        val app = ctx.applicationContext as DayApp
        org.junit.Assume.assumeTrue(app.store.profile() == null && !app.store.hasKey())
        val start = date.atTime(10, 20)
        var time = start
        val calls = AtomicInteger()
        val sent = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val repairing = CountDownLatch(1)
        val finishRepair = CountDownLatch(1)
        val fake = GoClient { _, body ->
            when (calls.incrementAndGet()) {
                1 -> envelope(response(body))
                2 -> {
                    sent.countDown()
                    answer.await(12, TimeUnit.SECONDS)
                    val next = response(body)
                    next.getJSONArray("assessments").objects().forEach {
                        it.put("state", if (it.getString("id") == "EARS") "待 AI 分析" else "下一轮结论")
                    }
                    envelope(next)
                }
                3 -> {
                    repairing.countDown()
                    finishRepair.await(12, TimeUnit.SECONDS)
                    envelope(JSONObject().put("assessments", JSONArray()))
                }
                else -> throw GoFailure(429)
            }
        }
        val engine = Engine(app, fake) { time }
        fun settled(e: Engine) = runBlocking {
            withTimeout(15000) { e.analysis.state.first { !it.pending } }
        }
        fun update(e: Engine, offset: Int): DailyBoard {
            val src =
                app.body
                    .collect(time)
                    .copy(
                        screen =
                            ScreenUse(
                                true,
                                listOf((32400 + offset) to time.toLocalTime().toSecondOfDay()),
                            )
                    )
            return e.refresh(time, false, observations = src)!!
        }
        try {
            assertNull(
                engine
                    .setProfile(
                        Profile(reminders = false, workDays = emptySet(), movement = false),
                        time,
                    )
                    .error
            )
            engine.configure(settings, "local-test")
            update(engine, 0)
            val first = settled(engine)
            assertEquals("已分析", first.latest.getValue("EARS").finding.label)
            time = start.plusMinutes(20)
            val current = update(engine, 2)
            assertTrue(sent.await(10, TimeUnit.SECONDS))
            val view = engine.analysis.state.value
            assertTrue(view.pending)
            assertNull(view.review)
            for (part in current.body.domains) {
                val item = view.display(current, null, part)
                assertEquals("已分析", item.headline)
                assertEquals("10:20", item.judged!!.timeText(date))
                assertFalse(item.current)
            }
            val history = app.store.recentBody(date)
            assertTrue(history.first().labels.isEmpty())
            assertEquals(1, history.changesFor("EARS").size)
            answer.countDown()
            assertTrue(repairing.await(10, TimeUnit.SECONDS))
            assertEquals("下一轮结论", engine.analysis.state.value.latest.getValue("EYES").finding.label)
            assertEquals("已分析", engine.analysis.state.value.latest.getValue("EARS").finding.label)
            finishRepair.countDown()
            val complete = settled(engine)
            assertEquals(listOf("EARS"), complete.review!!.result.missing)
            assertEquals(620, complete.latest.getValue("EARS").minute)
            assertEquals(640, complete.latest.getValue("EYES").minute)
            val cold = Engine(app, fake) { time }
            time = start.plusMinutes(22)
            val after = update(cold, 5)
            val failed = settled(cold)
            assertTrue(failed.message!!.contains("限流"))
            assertEquals(620, failed.latest.getValue("EARS").minute)
            assertEquals("下一轮结论", failed.latest.getValue("EYES").finding.label)
            assertEquals(1, after.history.changesFor("EARS").size)
            assertEquals(2, after.history.changesFor("EYES").size)
            assertTrue(after.history.none { "待 AI 分析" in it.state })
            assertTrue(app.store.notificationState(date).queue.isEmpty())
            cold.configure(settings.copy(enabled = false))
            update(cold, 6)
            assertTrue(cold.analysis.state.value.latest.isEmpty())
            assertEquals(4, calls.get())
        } finally {
            answer.countDown()
            finishRepair.countDown()
            engine.clear()
        }
    }

    @Test
    fun burstOfPlaybackUpdatesKeepsOneLatestFollowUpAndDropsStaleCommands() {
        val app = ctx.applicationContext as DayApp
        org.junit.Assume.assumeTrue(app.store.profile() == null && !app.store.hasKey())
        val begun = CountDownLatch(1)
        val release = CountDownLatch(1)
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        val engine =
            Engine(
                app,
                GoClient { _, body ->
                    val facts =
                        JSONObject(
                                body.getJSONArray("messages").getJSONObject(1).getString("content")
                            )
                            .getJSONObject("data")
                            .getJSONArray("facts")
                    seen +=
                        facts.objects().single { it.getString("id") == "MEDIA" }.getString("value")
                    if (seen.size == 1) {
                        begun.countDown()
                        release.await(12, TimeUnit.SECONDS)
                        envelope(response(body).put("delivery", "NOTIFY").put("remindInMinutes", 0))
                    } else envelope(response(body))
                },
            ) {
                now
            }
        try {
            assertNull(
                engine
                    .setProfile(
                        Profile(workDays = emptySet(), reminders = false, movement = false),
                        now,
                    )
                    .error
            )
            engine.configure(settings, "local-test")
            val src = app.body.collect(now)
            fun sample(n: Int) =
                engine.refresh(
                    now,
                    false,
                    observations =
                        src.copy(
                            screen = ScreenUse(true, listOf((35000 + n) to 36400)),
                            music =
                                MusicTime(
                                    true,
                                    true,
                                    n * 60,
                                    if (n > 0) n * 60 else null,
                                    n * 60,
                                    if (n > 0) VideoPosition.BACK else VideoPosition.OFF,
                                ),
                        ),
                )
            sample(0)
            assertTrue(begun.await(10, TimeUnit.SECONDS))
            for (n in 1..4) sample(n)
            assertEquals(1, seen.size)
            release.countDown()
            runBlocking { withTimeout(15000) { engine.analysis.state.first { !it.pending } } }
            assertEquals(2, seen.size)
            assertTrue(seen.last().contains("后台媒体 4 分钟"))
            assertFalse(seen.last().contains("B 站"))
            assertEquals(Delivery.IN_APP, app.store.reviews(date).single().result.delivery)
        } finally {
            release.countDown()
            engine.clear()
        }
    }

    @Test
    fun aLateResultCannotUndoANewerReportOrReenableSharing() {
        val app = ctx.applicationContext as DayApp
        org.junit.Assume.assumeTrue(app.store.profile() == null && !app.store.hasKey())
        val started = CountDownLatch(1)
        val reply = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val engine =
            Engine(
                app,
                GoClient { _, body ->
                    started.countDown()
                    reply.await(10, TimeUnit.SECONDS)
                    returned.countDown()
                    envelope(response(body))
                },
            ) {
                now
            }
        try {
            engine.setProfile(Profile(reminders = false), now)
            engine.configure(settings, "test-only")
            engine.changeFacts { recordCheckIn(CheckInParser.parse("我感觉有点恶心"), stamp - 5) }
            engine.refresh(now, false)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            engine.changeFacts {
                recordCheckIn(CheckInParser.parse("不恶心了", setOf(Feeling.NAUSEA)), stamp)
            }
            engine.configure(settings.copy(enabled = false))
            val board = engine.refresh(now, false)!!
            assertTrue(board.journal.active.isEmpty())
            reply.countDown()
            assertTrue(returned.await(5, TimeUnit.SECONDS))
            assertNull(engine.analysis.state.value.review)
            assertTrue(app.store.reviews(date).isEmpty())
        } finally {
            reply.countDown()
            engine.clear()
        }
    }
}
