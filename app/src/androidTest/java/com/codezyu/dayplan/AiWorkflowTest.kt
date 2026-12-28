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

    private fun response() =
        JSONObject(
                """{"action":{"text":"暂时离屏","kind":"SCREEN","basis":["DAY"]},"hold":[],"delivery":"in_app","reviewOn":["本人反馈"]}"""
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
                            .put("basis", org.json.JSONArray().put("DAY"))
                    }
                ),
            )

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
            envelope(response())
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
            val reply = response()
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
                GoClient { _, _ ->
                    when (calls.incrementAndGet()) {
                        1 -> envelope(response())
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
    fun aLateResultCannotUndoANewerReportOrReenableSharing() {
        val app = ctx.applicationContext as DayApp
        org.junit.Assume.assumeTrue(app.store.profile() == null && !app.store.hasKey())
        val started = CountDownLatch(1)
        val reply = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val engine =
            Engine(
                app,
                GoClient { _, _ ->
                    started.countDown()
                    reply.await(10, TimeUnit.SECONDS)
                    returned.countDown()
                    envelope(response())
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
