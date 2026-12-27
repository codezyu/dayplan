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
    private val settings = AiSettings(enabled = true, analyse = "回答简短", understand = "理解已发生的事情")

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
            """{"assessments":[{"state":"有点饿","basis":["R0"]}],"action":{"text":"可以提前吃晚餐","kind":"MEAL","basis":["R0","DAY"]},"hold":[],"delivery":"in_app","reviewOn":["本人反馈"]}"""
        )

    @Test
    fun aSingleFeasiblePlanStillGetsAnalysisAndAValidatedDinnerChange() {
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
            envelope(
                response()
                    .put(
                        "plan",
                        JSONObject()
                            .put(
                                "move",
                                JSONObject()
                                    .put("target", dinner.getString("id"))
                                    .put("startInMinutes", 0),
                            )
                            .put("basis", JSONArray().put("R0")),
                    )
            )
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
            assertEquals(1090, moved.blocks.single { it.kind == Kind.DINNER }.start)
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
