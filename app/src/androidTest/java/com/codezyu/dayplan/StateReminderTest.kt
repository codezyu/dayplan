package com.codezyu.dayplan

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StateReminderTest {
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val app
        get() = instrumentation.targetContext.applicationContext as DayApp

    private val sunday = LocalDate.of(2026, 12, 27)
    private val profile =
        Profile(
            wake = 480,
            office = 630,
            lunch = 780,
            restStart = 810,
            resume = 840,
            leave = 1260,
            bed = 1410,
            movement = false,
            age = Age.ADULT,
            waterAllowed = true,
            reminders = true,
            shortBreaks = false,
        )

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun aListeningDecisionPostsAnActionEvenWhenTheMainActionStaysInApp() {
        assumeTrue(app.store.profile() == null)
        try {
            instrumentation.uiAutomation.grantRuntimePermission(
                app.packageName,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val at = sunday.atMinute(590)
            assertNull(app.engine.setProfile(profile.copy(reminders = false), at).error)
            val board = app.engine.refresh(at, false)!!
            val turn =
                AnalysisContext(
                    org.json.JSONObject(
                        """{"requireFollowUp":true,"requiredDomains":{"EARS":"耳朵"},"actionUnits":{"durationUnit":"seconds"}}"""
                    ),
                    mapOf("MEDIA" to "后台播放"),
                    setOf("MEDIA"),
                    emptyMap(),
                    "test",
                    at,
                )
            val reply =
                org.json.JSONObject(
                    """{"assessments":[{"id":"EARS","state":"持续播放","reason":"仍在播放","suggestion":"暂停一会","basis":["MEDIA"],"followUp":{"mode":"NOTIFY","kind":"QUIET","text":"暂停播放，安静休息","durationSeconds":300,"inMinutes":0,"reviewInMinutes":25}}],"action":{"kind":"ROUTINE","text":"查看日程","basis":["MEDIA"]},"delivery":"IN_APP","reminders":[]}"""
                )
            val report = AnalysisResult.parse(reply, turn)!!
            ActionOutput(app).update(profile, board, 590, null, report)
            val manager = app.getSystemService(NotificationManager::class.java)
            val cutoff = SystemClock.elapsedRealtime() + 5000
            while (
                manager.activeNotifications.none { it.id == 1 } &&
                    SystemClock.elapsedRealtime() < cutoff
            ) SystemClock.sleep(50)
            val notification = manager.activeNotifications.single { it.id == 1 }.notification
            assertTrue(
                notification.extras.getString(Notification.EXTRA_TITLE)!!.contains("暂停播放，安静休息 5 分钟")
            )
            assertEquals(615, app.store.notificationState(sunday).reviewAt)
            assertEquals(590, app.store.notificationState(sunday).sent[ActionKind.QUIET])
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun acknowledgingWaterInOneCombinedNotificationDoesNotCompleteTheScreenBreak() {
        assumeTrue(app.store.profile() == null)
        try {
            val now = sunday.atMinute(600)
            assertNull(app.engine.setProfile(profile.copy(reminders = false), now).error)
            val state = NoticeState(sunday)
            state.queue =
                listOf(
                    ModelNotice(ActionKind.WATER, 590, 600, "喝水", stepKey = "step-10-WATER"),
                    ModelNotice(ActionKind.SCREEN, 590, 600, "离屏", stepKey = "step-10-EYES"),
                )
            val id =
                state.delivered(
                    TimedAction(600, setOf(ActionKind.WATER, ActionKind.SCREEN), "喝水 离屏"),
                    600,
                )
            app.store.saveNotificationState(state)
            val engine = app.engine
            assertNull(engine.respond(sunday, id, Response.DONE, now, waterMl = 50).error)
            assertNotNull(engine.respond(sunday, id, Response.DONE, now, waterMl = 50).error)
            val responses = app.store.responses(sunday)
            assertEquals(Response.DONE, responses["step-10-WATER"])
            assertNull(responses["step-10-EYES"])
            assertEquals(50, app.store.checkIns(0, Long.MAX_VALUE).single().data.waterMl)
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun quickDrinkAcknowledgesOnlyTheCurrentDueActionWithTheActualCupSize() {
        assumeTrue(app.store.profile() == null)
        val now = sunday.atMinute(600)
        val engine = app.engine
        try {
            assertNull(
                engine.setProfile(profile.copy(reminders = false, quickWaterMl = 50), now).error
            )
            val report =
                AnalysisResult(
                    emptyList(),
                    Finding("建议饮水约 150 毫升", "", listOf("DRINK")),
                    ActionKind.WATER,
                    emptyList(),
                    Delivery.IN_APP,
                    null,
                    emptyList(),
                    emptyMap(),
                )
            val review = app.store.saveReview(sunday, 600, "one", report)
            engine.analysis.state.value = AnalysisView(AiSettings(enabled = true), review)
            assertNull(engine.quickWater(50, now = now).error)
            assertEquals(Response.DONE, app.store.responses(sunday)[review.steps().single().key])
            assertEquals(50, app.store.checkIns(0, Long.MAX_VALUE).single().data.waterMl)
        } finally {
            engine.clear()
        }
    }

    @Test
    fun firstReminderDrinkSavesTheUsersAmountOnceAndKeepsTheOriginalTime() {
        assumeTrue(app.store.profile() == null)
        try {
            val now = sunday.atMinute(600)
            val engine = app.engine
            val settings = profile.copy(reminders = false)
            assertNull(engine.setProfile(settings, now).error)
            val state = app.store.notificationState(sunday)
            val id = state.delivered(TimedAction(600, setOf(ActionKind.WATER), "喝水约 150 毫升"), 600)
            app.store.saveNotificationState(state)
            assertNull(app.store.profile()!!.quickWaterMl)
            assertNotNull(engine.quickWater(0, DrinkPrompt(sunday, id), now).error)
            assertTrue(app.store.checkIns(0, Long.MAX_VALUE).isEmpty())
            assertNull(engine.quickWater(210, DrinkPrompt(sunday, id), now).error)
            assertEquals(210, app.store.profile()!!.quickWaterMl)
            assertNotNull(engine.quickWater(210, DrinkPrompt(sunday, id), now).error)
            assertNull(engine.quickWater(210, null, now.plusMinutes(2)).error)
            val records = app.store.checkIns(0, Long.MAX_VALUE).sortedBy { it.ms }
            assertEquals(listOf(210, 210), records.map { it.data.waterMl })
            assertEquals(listOf(true, false), records.map { it.data.fromReminder })
            assertTrue(records.none { it.data.drinkUnknown })
            assertEquals(420, engine.refresh(now.plusMinutes(3), false)!!.water.recorded)
            assertNull(
                engine.setProfile(settings.copy(quickWaterMl = 125), now.plusMinutes(4)).error
            )
            assertEquals(125, app.store.profile()!!.quickWaterMl)
            assertNull(engine.setProfile(settings, now.plusMinutes(5)).error)
            assertNull(app.store.profile()!!.quickWaterMl)
            assertEquals(
                listOf(210, 210),
                app.store.checkIns(0, Long.MAX_VALUE).map { it.data.waterMl },
            )
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun notificationTapTargetsOnlyTheSelectedPrivateApps() {
        val profile =
            profile.copy(managed = setOf("android", "office"), officeApps = setOf("office"))
        val close = app.reminderIntent("stop", profile)
        assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, close.action)
        assertEquals("package:android", close.dataString)
        val multiple = profile.copy(managed = profile.managed + "second")
        assertEquals("open", app.reminderIntent("open", multiple).getStringExtra("apps"))
        assertEquals("stop", app.reminderIntent("stop", multiple).getStringExtra("apps"))
        assertNull(app.reminderIntent("stop", profile.copy(officeApps = profile.managed)).data)
    }

    @Test
    fun oneConfirmationCommitsTheCalendarAndReportTogetherOrNeither() {
        assumeTrue(app.store.profile() == null)
        try {
            val at = sunday.plusDays(1).atMinute(750)
            val p = profile.copy(reminders = false)
            assertNull(app.engine.setProfile(p, at).error)
            val date = at.toLocalDate()
            val input = DailyInput.parse("刚喝过水，明天休假，上午九点到十点开会", date, p, { Changes() })
            assertEquals(2, input.edits.size)
            val before = app.store.read(date.plusDays(1))!!.changes
            assertNotNull(app.engine.saveInput(input.edits, input.local, at).error)
            assertEquals(before, app.store.read(date.plusDays(1))!!.changes)
            assertTrue(app.store.checkIns(0, Long.MAX_VALUE).isEmpty())
            assertNull(app.engine.saveInput(input.edits.take(1), input.local, at).error)
            assertEquals(false, app.store.read(date.plusDays(1))!!.changes.workday)
            assertTrue(app.store.checkIns(0, Long.MAX_VALUE).single().data.drinkUnknown)
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun reportedScheduleSurvivesDatabaseRoundTrip() {
        assumeTrue(app.store.profile() == null)
        try {
            val p = profile.copy(breakfast = 505, dinner = 1125, reminders = false)
            assertNull(app.engine.setProfile(p, sunday.atMinute(500)).error)
            val view = app.engine.snapshot(sunday.atMinute(500))!!
            assertEquals(p, app.store.profile())
            for (plan in listOf(view.today.plan, view.tomorrow.plan)) {
                assertEquals(505, plan.blocks.single { it.kind == Kind.BREAKFAST }.start)
                assertEquals(780, plan.blocks.single { it.kind == Kind.LUNCH }.start)
                assertEquals(810, plan.blocks.single { it.kind == Kind.QUIET }.start)
                assertEquals(1125, plan.blocks.single { it.kind == Kind.DINNER }.start)
                for (at in listOf(505, 780, 1125)) {
                    assertTrue(plan.cues(p, emptyMap()).any { it.at == at })
                }
            }
            assertEquals(0, view.today.plan.workMinutes)
            assertEquals(535, view.tomorrow.plan.workMinutes)
            assertEquals(Kind.WORK, view.tomorrow.plan.current(1160)?.kind)
        } finally {
            app.engine.clear()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun drinkingAtTheLunchCueCanBeConfirmedWithoutMarkingLunchDone() {
        assumeTrue(app.store.profile() == null)
        try {
            instrumentation.uiAutomation.grantRuntimePermission(
                app.packageName,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val manager = app.getSystemService(NotificationManager::class.java)
            val earlier = sunday.atMinute(775)
            assertNull(app.engine.setProfile(profile.copy(reminders = false), earlier).error)
            val board = app.engine.refresh(earlier, false)!!
            val lunch = board.plan.blocks.single { it.kind == Kind.LUNCH }
            val ai =
                AnalysisResult(
                    emptyList(),
                    Finding("喝几口水", "", listOf("DRINK")),
                    ActionKind.WATER,
                    emptyList(),
                    Delivery.NOTIFY,
                    null,
                    emptyList(),
                    emptyMap(),
                    remindInMinutes = 2,
                )
            val output = ActionOutput(app)
            assertEquals(lunch.start, output.update(profile, board, 775, null, ai)!!.at)
            val cue = board.plan.cues(profile, emptyMap()).single { it.id == lunch.id }
            assertNull(output.update(profile, board, lunch.start, cue))
            val cutoff = SystemClock.elapsedRealtime() + 5000
            while (
                manager.activeNotifications.none { it.id == 1 } &&
                    SystemClock.elapsedRealtime() < cutoff
            ) SystemClock.sleep(50)
            val notification = manager.activeNotifications.single { it.id == 1 }.notification
            assertTrue(notification.extras.getString(Notification.EXTRA_TITLE)!!.contains("午餐"))
            assertTrue(notification.extras.getString(Notification.EXTRA_TEXT)!!.contains("喝几口水"))
            assertEquals("已喝水", notification.actions.first().title.toString())
            val care = app.store.notificationState(sunday).lastId!!
            assertNull(app.engine.respond(sunday, care, Response.DONE, sunday.atMinute(781)).error)
            assertEquals(781, app.engine.refresh(sunday.atMinute(782), false)!!.lastDrinkMinute)
            assertNull(app.store.responses(sunday)[lunch.id])
        } finally {
            app.engine.clear()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun freeTimePostsARealNotificationAndAcknowledgementDoesNotGuessMillilitres() {
        assumeTrue(app.store.profile() == null)
        // Keep alarms off the wall clock. Drive the same output at deterministic virtual minutes.
        try {
            instrumentation.uiAutomation.grantRuntimePermission(
                app.packageName,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val manager = app.getSystemService(NotificationManager::class.java)
            val engine = app.engine
            val p = profile.copy(reminders = false)
            assertNull(engine.setProfile(p, sunday.atMinute(590)).error)
            val runner = ActionOutput(app)
            fun at(minute: Int): DailyBoard = engine.refresh(sunday.atMinute(minute), false)!!
            val early = at(598)
            assertEquals(Kind.FREE, early.plan.current(600)?.kind)
            val ai =
                AnalysisResult(
                    emptyList(),
                    Finding("喝水后再继续", "", listOf("DAY")),
                    ActionKind.WATER,
                    emptyList(),
                    Delivery.NOTIFY,
                    null,
                    emptyList(),
                    emptyMap(),
                    remindInMinutes = 2,
                    reminders =
                        listOf(PlannedNotice(ActionKind.SCREEN, 122, "离屏看远", listOf("EYES"))),
                )
            val actual = profile.copy(age = Age.UNKNOWN)
            assertEquals(600, runner.update(actual, early, 598, null, ai)!!.at)
            engine.changeFacts {
                recordCheckIn(
                    CheckInParser.parse("早餐吃了两片面包"),
                    sunday.atMinute(598).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                )
            }
            assertEquals(listOf(600, 720), app.store.notificationState(sunday).queue.map { it.due })
            val invalidPlan =
                ai.copy(canSchedule = false, delivery = Delivery.SILENT, reminders = emptyList())
            assertEquals(600, runner.update(actual, early, 599, null, invalidPlan)!!.at)
            assertEquals(720, runner.update(actual, early, 600, null)!!.at)
            val cutoff = SystemClock.elapsedRealtime() + 5000
            while (
                manager.activeNotifications.none { it.id == 1 } &&
                    SystemClock.elapsedRealtime() < cutoff
            ) SystemClock.sleep(50)
            val notice = manager.activeNotifications.single { it.id == 1 }.notification
            assertTrue(notice.extras.getString(Notification.EXTRA_TITLE)!!.contains("喝水"))
            assertEquals(listOf("已喝水", "10 分钟后", "跳过"), notice.actions.map { it.title.toString() })
            val first = app.store.notificationState(sunday).lastId!!
            val postponed = app.store.notificationState(sunday)
            assertTrue(postponed.answer(first, Response.LATER, 601))
            app.store.saveNotificationState(postponed)
            assertEquals(611, runner.update(actual, early, 610, null)!!.at)
            runner.update(actual, early, 611, null)
            val later = app.store.notificationState(sunday).lastId!!
            assertNotEquals(first, later)
            assertNull(engine.respond(sunday, later, Response.DONE, sunday.atMinute(612)).error)
            val saved = at(613)
            assertEquals(612, saved.lastDrinkMinute)
            assertNull(saved.water.recorded)
            assertNull(runner.update(profile, saved, 613, null))
            val zone = ZoneId.systemDefault()
            engine.changeFacts {
                logIntake(
                    IntakeKind.WATER,
                    200,
                    sunday.atMinute(727).atZone(zone).toInstant().toEpochMilli(),
                )
            }
            val updated = at(732)
            assertEquals(200, updated.water.recorded)
            assertNull(runner.update(profile, updated, 732, null))
            assertNull(runner.update(profile.copy(reminders = false), updated, 732, null))
            assertNull(app.store.notificationState(sunday).next)
        } finally {
            app.engine.clear()
        }
    }
}
