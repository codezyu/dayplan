package com.codezyu.dayplan

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActionTimerDeviceTest {
    private val ins
        get() = InstrumentationRegistry.getInstrumentation()

    private val app
        get() = ins.targetContext.applicationContext as DayApp

    private val notices
        get() = app.getSystemService(NotificationManager::class.java)

    private val today
        get() = LocalDate.now()

    private fun save(seconds: Int): Review {
        val action = Finding("望向窗外", "", listOf("EYES"), durationSeconds = seconds)
        val result =
            AnalysisResult(
                emptyList(),
                action,
                ActionKind.SCREEN,
                emptyList(),
                Delivery.IN_APP,
                null,
                emptyList(),
                emptyMap(),
            )
        return app.store.saveReview(today, 610, "timer-fixture", result)
    }

    private fun waitFor(check: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 12_000
        while (!check() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(60)
        assertTrue(check())
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun oneTapFromNotificationEndsOnceAndOnlyAnExplicitReplyCompletesIt() {
        assumeTrue(app.store.profile() == null)
        try {
            ins.uiAutomation.grantRuntimePermission(
                app.packageName,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val p = Profile(wake = 0, bed = 1439, reminders = false)
            assertNull(app.engine.setProfile(p).error)
            app.store.save(p.copy(reminders = true))
            val step = save(3).steps().single()
            val state = NoticeState(today)
            state.queue =
                listOf(
                    ModelNotice(
                        ActionKind.SCREEN,
                        610,
                        610,
                        step.text,
                        stepKey = step.key,
                        durationSeconds = 3,
                    )
                )
            val id = state.delivered(TimedAction(610, setOf(ActionKind.SCREEN), step.text), 610)
            app.store.saveNotificationState(state)
            assertTrue(app.alarms.post(today, Cue(610, id, step.text, "测试", timerStep = step.key)))
            waitFor { notices.activeNotifications.any { it.id == 1 } }
            val initial = notices.activeNotifications.single { it.id == 1 }.notification
            initial.actions.first { it.title.toString() == "开始计时" }.actionIntent.send()
            waitFor { app.timers.state.value.isNotEmpty() }
            val active = app.timers.state.value.single()
            assertEquals(step.key, active.key)
            assertEquals(active, app.store.savedTimers().single())
            assertFalse(app.timers.start(today, step))
            assertNull(app.store.responses(today)[step.key])
            val newer = save(60).steps().single()
            app.alarms.post(today, Cue(611, "other", "另一条日程", "日程保留"))
            waitFor { notices.activeNotifications.any { it.id == active.slot } }
            val n = notices.activeNotifications.single { it.id == active.slot }.notification
            assertTrue(n.extras.getString(Notification.EXTRA_TITLE)!!.contains("时间到"))
            assertTrue(notices.activeNotifications.any { it.id == 1 })
            assertTrue(app.store.savedTimers().single().ended)
            assertNull(app.store.responses(today)[step.key])
            app.timers.restore()
            assertEquals(
                n.`when`,
                notices.activeNotifications.single { it.id == active.slot }.notification.`when`,
            )
            n.actions.first { it.title.toString() == "已完成" }.actionIntent.send()
            waitFor { app.store.responses(today)[step.key] == Response.DONE }
            assertTrue(app.store.savedTimers().isEmpty())
            assertNull(app.store.responses(today)[newer.key])
            assertTrue(notices.activeNotifications.any { it.id == 1 })
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun startAndStopFromCardDoNotAcknowledgeAnUnfinishedAction() {
        assumeTrue(app.store.profile() == null)
        val device = UiDevice.getInstance(ins)
        fun find(label: String) =
            checkNotNull(device.wait(Until.findObject(By.text(label)), 12000)) { label }
        try {
            assertNull(app.engine.setProfile(Profile(reminders = false)).error)
            val d = app.engine.snapshot()!!
            val step = save(120).steps().single()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                find("记一下")
                scenario.onActivity { a ->
                    val vm = ViewModelProvider(a)[Assistant::class.java]
                    a.setContent {
                        DayTheme {
                            Column(Modifier.systemBarsPadding()) {
                                StepButton(vm, d, step)
                                TimerBar(vm, d)
                            }
                        }
                    }
                }
                find("开始计时").click()
                find("停止")
                assertEquals(120, app.store.savedTimers().single().seconds)
                find("停止").click()
                waitFor { app.store.savedTimers().isEmpty() }
                assertNotEquals(Response.DONE, app.store.responses(today)[step.key])
                find("开始计时")
            }
        } finally {
            app.engine.clear()
        }
    }
}
