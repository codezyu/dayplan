package com.codezyu.dayplan

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the app on its real frame clock, including return from I/O and cold UI launches. */
@RunWith(AndroidJUnit4::class)
class AssistantScreenTest {
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val app
        get() = instrumentation.targetContext.applicationContext as DayApp

    private val device by lazy { UiDevice.getInstance(instrumentation) }

    private fun visible(selector: BySelector): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector.pkg(app.packageName)), 15000)) {
            "Not visible: $selector"
        }

    private fun press(label: String) = visible(By.text(label)).click()

    private fun openSettings() {
        press("档案")
        press("OpenCode Go")
        visible(By.text("系统提示词"))
    }

    private fun savePrompt() {
        press("保存提示词")
        assertTrue(device.wait(Until.gone(By.text("保存提示词")), 15000))
        visible(By.text("系统提示词"))
    }

    private fun editor() = visible(By.clazz("android.widget.EditText"))

    private fun openPrompt(task: PromptTask, expected: String): UiObject2 {
        press(task.title)
        // The API key field on the settings page is also an EditText. Wait for the
        // dialog and locate its actual contents before editing or reading a prompt.
        visible(By.text("保存提示词"))
        return visible(By.clazz("android.widget.EditText").textStartsWith(expected.take(8)))
    }

    @Test
    fun fixedRoutineHasThreeIndependentTimePickers() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            val p =
                Profile(
                    wake = 480,
                    office = 630,
                    lunch = 780,
                    restStart = 810,
                    resume = 840,
                    leave = 1260,
                    bed = 1410,
                    reminders = false,
                )
            assertNull(app.engine.setProfile(p).error)
            ActivityScenario.launch(MainActivity::class.java).use {
                press("档案")
                press("固定作息")
                for ((name, time) in listOf("早餐" to "08:30", "午餐" to "13:00", "晚餐" to "18:30")) {
                    visible(By.text(time))
                    press(name)
                    visible(By.text(name + "时间"))
                    press("确定")
                    visible(By.text("保存作息"))
                }
                press("保存作息")
                visible(By.text("固定作息"))
                assertEquals(p, app.store.profile())
            }
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun editBothPromptsReopenAndResetOnlyOne() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            app.engine.setProfile(Profile(reminders = false))
            val first = "保留当下的意愿和身体感受。"
            val second = "不要重复提醒，先给我一件事。"
            ActivityScenario.launch(MainActivity::class.java).use {
                openSettings()
                for ((task, value) in
                    listOf(PromptTask.UNDERSTAND to first, PromptTask.ANALYSE to second)) {
                    openPrompt(task, task.defaults).text = value
                    visible(By.text(value))
                    savePrompt()
                    assertEquals(value, app.store.aiSettings().prompt(task))
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                openSettings()
                assertEquals(first, openPrompt(PromptTask.UNDERSTAND, first).text)
                press("恢复默认")
                visible(By.textStartsWith("你为日序"))
                savePrompt()
                assertEquals(PromptTask.UNDERSTAND.defaults, app.store.aiSettings().understand)
                assertEquals(second, app.store.aiSettings().analyse)
                assertFalse(app.store.aiSettings().enabled)
            }
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun drinkCorrectionUpdatesTheOriginalEntryAndCanBeUndone() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            assertNull(app.engine.setProfile(Profile(reminders = false)).error)
            ActivityScenario.launch(MainActivity::class.java).use {
                press("记一下")
                visible(By.text("确认记录"))
                editor().text = "刚喝过水"
                visible(By.text("只更新时间，不增加毫升数"))
                press("确认记录")
                visible(By.text("已喝水 · 量未知"))
                val first = app.store.checkIns(0, Long.MAX_VALUE).single()
                assertTrue(first.data.drinkUnknown)
                press("记一下")
                visible(By.text("确认记录"))
                editor().text = "那杯是300毫升"
                visible(By.text("补上一次饮水量"))
                press("确认记录")
                visible(By.text("补充水量 · 饮水 300 毫升"))
                val events = app.store.checkIns(0, Long.MAX_VALUE)
                assertEquals(2, events.size)
                val zone = java.time.ZoneId.systemDefault()
                val day = java.time.Instant.ofEpochMilli(first.ms).atZone(zone).toLocalDate()
                val drink = Journal(events, day, zone).intake.single()
                assertEquals(300, drink.amount)
                assertEquals(first.ms, drink.ms)
                val undo = device.findObjects(By.text("撤销").pkg(app.packageName))
                assertEquals(2, undo.size)
                undo.minBy { it.visibleBounds.top }.click()
                visible(By.text("已喝水 · 量未知"))
                assertEquals(first, app.store.checkIns(0, Long.MAX_VALUE).single())
            }
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun recordMealClearFeelingThenUndoOnlyClear() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            app.engine.setProfile(Profile(reminders = false))
            ActivityScenario.launch(MainActivity::class.java).use {
                press("记一下")
                visible(By.text("确认记录"))
                editor().text = "今晚吃了一碗米饭和两个鸡蛋，现在有点恶心"
                visible(By.text("轻微恶心"))
                press("确认记录")
                press("已缓解")
                visible(By.text("恶心已缓解"))
                val rows = app.store.checkIns(0, Long.MAX_VALUE)
                assertEquals(2, rows.size)
                assertEquals(350, rows.last().data.energy!!.low)
                val undo = device.findObjects(By.text("撤销").pkg(app.packageName))
                assertEquals(2, undo.size)
                undo.minBy { it.visibleBounds.top }.click()
                visible(By.text("已缓解"))
                val original = app.store.checkIns(0, Long.MAX_VALUE).single()
                assertEquals(350, original.data.energy!!.low)
                assertEquals(440, original.data.energy!!.high)
                assertEquals(Feeling.NAUSEA, original.data.feelings.single().kind)
            }
        } finally {
            app.engine.clear()
        }
    }
}
