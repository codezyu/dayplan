package com.codezyu.dayplan

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssistantScreenTest {
    @get:Rule val screen = createEmptyComposeRule()
    private val app
        get() =
            InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as DayApp

    private fun waitText(label: String) {
        screen.waitUntil(12000) {
            screen.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun press(label: String) {
        waitText(label)
        screen.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun openSettings() {
        waitText("档案")
        screen.onNodeWithText("档案").performClick()
        press("OpenCode Go")
        waitText("系统提示词")
    }

    private fun savePrompt() {
        screen.onNodeWithText("保存提示词").assertIsEnabled().performClick()
        screen.waitUntil(12000) {
            screen.onAllNodesWithTag("system-prompt").fetchSemanticsNodes().isEmpty()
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
                    press(task.title)
                    screen.onNodeWithTag("system-prompt").performTextReplacement(value)
                    savePrompt()
                    assertEquals(value, app.store.aiSettings().prompt(task))
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                openSettings()
                press("理解一句话")
                screen.onNodeWithTag("system-prompt").assertTextContains(first)
                screen.onNodeWithText("恢复默认").performClick()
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
    fun recordMealClearFeelingThenUndoOnlyClear() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            app.engine.setProfile(Profile(reminders = false))
            ActivityScenario.launch(MainActivity::class.java).use {
                press("记一下")
                waitText("确认记录")
                screen.onNodeWithTag("check-in").performTextReplacement("今晚吃了一碗米饭和两个鸡蛋，现在有点恶心")
                waitText("轻微恶心")
                screen.onNodeWithText("确认记录").assertIsEnabled().performClick()
                press("已缓解")
                waitText("恶心已缓解")
                val rows = app.store.checkIns(0, Long.MAX_VALUE)
                assertEquals(2, rows.size)
                assertEquals(398, rows.last().data.energy!!.low)
                screen.onAllNodesWithText("撤销")[0].performScrollTo().performClick()
                waitText("已缓解")
                val original = app.store.checkIns(0, Long.MAX_VALUE).single()
                assertEquals(398, original.data.energy!!.low)
                assertEquals(Feeling.NAUSEA, original.data.feelings.single().kind)
            }
        } finally {
            app.engine.clear()
        }
    }
}
