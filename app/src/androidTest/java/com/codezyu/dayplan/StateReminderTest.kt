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
