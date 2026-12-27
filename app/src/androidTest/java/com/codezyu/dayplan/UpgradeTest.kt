package com.codezyu.dayplan

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Keep this fixture independent of the current serializers and schema. */
@RunWith(AndroidJUnit4::class)
class UpgradeTest {
    @Test
    fun musicSessionsSplitAtMidnightAndDoNotDoubleCount() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "music-${UUID.randomUUID()}.db"
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        val date = LocalDate.parse("2026-12-24")
        val tomorrow = date.plusDays(1)
        val start = tomorrow.atStartOfDay(zone).toInstant().minusSeconds(75)
        try {
            Store(ctx, name).use { store ->
                val clock = MusicClock(store)
                clock.changed(true, true, start, zone)
                clock.changed(true, true, start.plusSeconds(15), zone)
                val snapshot = clock.read(date, start.plusSeconds(60), zone, true)
                assertEquals(60, snapshot.seconds)
                clock.changed(true, false, start.plusSeconds(190), zone)
                assertEquals(75000L, store.musicMillis(date))
                assertEquals(115, clock.read(tomorrow, start.plusSeconds(420), zone, true).seconds)
                assertNull(clock.read(tomorrow, start.plusSeconds(430), zone, true).playingSeconds)
            }
            Store(ctx, name).use { store -> assertEquals(115000L, store.musicMillis(tomorrow)) }
        } finally {
            ctx.deleteDatabase(name)
        }
    }

    private val previousProfile =
        """
        {"wake":400,"office":510,"lunch":710,"resume":820,"leave":1085,"bed":1390,
         "days":[1,2,4,5],"commute":32,"short":true,"net":390,
         "age":"ADULT","water":true,"movement":false,"nap":true,"outdoor":false,
         "coffee":true,"minutes":30,"personal":25,"goal":"练琴",
         "managed":["private.chat"],"officeApps":["office.chat"],"reminders":false}
    """
            .trimIndent()
    private val previousChanges =
        """
        {"energy":"AUTO","extra":45,"noExercise":true,
         "events":[{"start":900,"end":930,"name":"会议","working":true}],
         "skipped":["move"],"deferred":{"break-am-0":575}}
    """
            .trimIndent()
    private val previousPlan =
        """
        {"date":"2026-12-24","pace":"USUAL","ai":true,"issues":[],"notes":["已调整"],
         "items":[{"id":"break-am-0","kind":"PAUSE","start":575,"end":580,
         "title":"离屏休息","note":"起身","why":"短休","ids":["W01"],
         "fixed":false,"work":false,"notify":true}]}
    """
            .trimIndent()

    @Test
    fun upgradeFrom021KeepsProfileDaysFeedbackAndKey() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "upgrade-${UUID.randomUUID()}.db"
        val date = LocalDate.parse("2026-12-24")
        val expected =
            Profile(
                wake = 400,
                office = 510,
                lunch = 710,
                resume = 820,
                leave = 1085,
                bed = 1390,
                workDays = setOf(1, 2, 4, 5),
                commute = 32,
                netMinutes = 390,
                age = Age.ADULT,
                waterAllowed = true,
                movement = false,
                nap = true,
                outdoor = false,
                caffeine = true,
                activityMinutes = 30,
                personalMinutes = 25,
                personalGoal = "练琴",
                managed = setOf("private.chat"),
                officeApps = setOf("office.chat"),
                reminders = false,
                restStart = 765,
            )
        try {
            ctx.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("CREATE TABLE option (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
                db.execSQL(
                    "CREATE TABLE days (day TEXT PRIMARY KEY, changes TEXT NOT NULL, plan TEXT NOT NULL, signature TEXT NOT NULL, decision TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE reactions (day TEXT, item TEXT, action TEXT, PRIMARY KEY (day, item))"
                )
                db.execSQL("INSERT INTO option VALUES ('profile',?)", arrayOf(previousProfile))
                db.execSQL(
                    "INSERT INTO days VALUES (?,?,?,?,?)",
                    arrayOf(date.toString(), previousChanges, previousPlan, "v021", "OpenCode Go"),
                )
                db.execSQL(
                    "INSERT INTO reactions VALUES (?, 'break-am-0','LATER')",
                    arrayOf(date.toString()),
                )
                db.version = 1
            }
            val history =
                Store(ctx, name).use { store ->
                    assertEquals(expected, store.profile())
                    val record = store.read(date)!!
                    assertEquals("v021", record.signature)
                    assertEquals("OpenCode Go", record.decision)
                    assertEquals(45, record.changes.extraWork)
                    assertEquals(Appointment(900, 930, "会议", true), record.changes.events.single())
                    assertEquals(575, record.changes.deferred["break-am-0"])
                    assertEquals(setOf("move"), record.changes.skipped)
                    assertTrue(record.plan.ai)
                    assertEquals(575, record.plan.blocks.single().start)
                    assertEquals(Response.LATER, store.responses(date)["break-am-0"])
                    store.save(expected.copy(restStart = 770))
                    store.saveKey("local-upgrade-fixture")
                    store.logIntake(IntakeKind.WATER, 250, 1000)
                    store.addMusic(date, 60000)
                    store.recordBody(BodyPoint(date, 600, """{"states":{"EYES":"适合远眺"}}"""))
                    record
                }
            Store(ctx, name).use { store ->
                assertEquals(expected.copy(restStart = 770), store.profile())
                assertEquals(history, store.read(date))
                assertEquals(1 to 0, store.history(date.plusDays(1)))
                assertEquals("local-upgrade-fixture", store.key())
                val log = store.intake(0, 2000).single()
                assertEquals(250, log.amount)
                assertEquals(IntakeKind.WATER, log.kind)
                assertEquals(60000L, store.musicMillis(date))
                assertEquals("适合远眺", store.recentBody(date).single().labels["EYES"])
                store.removeIntake(log.id!!)
                assertTrue(store.intake(0, 2000).isEmpty())
                assertEquals(history, store.read(date))
            }
        } finally {
            ctx.deleteDatabase(name)
        }
    }
}
