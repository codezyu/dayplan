package com.codezyu.dayplan

import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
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

    /**
     * The journal loses the active-feeling section and inserts a new row in the same frame. Wait
     * for both independent undo controls to be laid out before choosing the latest one.
     */
    private fun undoLatestOfTwo() {
        val end = android.os.SystemClock.elapsedRealtime() + 12000
        val selector = By.text("撤销").pkg(app.packageName)
        var controls = device.findObjects(selector)
        while (controls.size != 2 && android.os.SystemClock.elapsedRealtime() < end) {
            device.waitForIdle(250)
            android.os.SystemClock.sleep(80)
            controls = device.findObjects(selector)
        }
        assertEquals(2, controls.size)
        controls.minBy { it.visibleBounds.top }.click()
    }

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

    private fun openPrompt(expected: String): UiObject2 {
        press("统一分析提示词")
        // The API key field on the settings page is also an EditText. Wait for the
        // dialog and locate its actual contents before editing or reading a prompt.
        visible(By.text("保存提示词"))
        return visible(By.clazz("android.widget.EditText").textStartsWith(expected.take(8)))
    }

    @Test
    fun pendingRefreshShowsLiveReadingsWithOldAdviceOnlyInDetails() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            assertNull(app.engine.setProfile(Profile(reminders = false)).error)
            val view = app.engine.snapshot()!!
            val board = app.engine.refresh(readBand = false)!!
            val date = board.plan.date
            val previous =
                AnalysisView(AiSettings(enabled = true), date = date, pending = true)
                    .rememberFindings(
                        listOf(
                            Finding(
                                "眼睛已有判断",
                                "",
                                listOf("EYES"),
                                domain = "EYES",
                                reason = "保留上次依据",
                                suggestion = "保留当时建议",
                            )
                        ),
                        date,
                        640,
                    )
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                visible(By.text("记一下"))
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[Assistant::class.java]
                    activity.setContent {
                        DayTheme {
                            androidx.compose.foundation.layout.Column {
                                BodyOverview(vm, view, board)
                            }
                        }
                    }
                }
                visible(By.text("精神"))
                app.engine.analysis.state.value = previous
                visible(By.text("眼睛"))
                assertFalse(device.hasObject(By.textContains("上次建议")))
                assertFalse(device.hasObject(By.text("保留当时建议")))
                assertFalse(device.hasObject(By.text("待 AI 分析")))
                press("眼睛")
                visible(By.text("当时的建议 · 10:40"))
                visible(By.text("保留上次依据"))
                assertFalse(device.hasObject(By.textContains("暂无本轮 AI 结果")))
                app.engine.analysis.state.value =
                    previous.copy(pending = false, message = "连接暂时不可用")
                visible(By.text("保留上次依据"))
                val replacement =
                    previous
                        .copy(pending = false)
                        .rememberFindings(
                            listOf(
                                Finding(
                                    "刚更新的判断",
                                    "",
                                    emptyList(),
                                    domain = "EYES",
                                    reason = "本次依据",
                                    suggestion = "本次建议",
                                )
                            ),
                            date,
                            646,
                        )
                app.engine.analysis.state.value = replacement
                visible(By.text("本次依据"))
                assertFalse(device.hasObject(By.text("保留上次依据")))
            }
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun aCurrentStateAndItsOwnActionShareOneCard() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            assertNull(app.engine.setProfile(Profile(reminders = false)).error)
            val view = app.engine.snapshot()!!
            val board = app.engine.refresh(readBand = false)!!
            val day = board.plan.date
            val report =
                AnalysisResult(
                    listOf(
                        Finding(
                            "恢复信号尚可",
                            "未直接报告清醒感",
                            listOf("SLEEP"),
                            domain = "MIND",
                            reason = "依据主睡眠和近期用屏",
                            suggestion = "下一段先处理一件短任务",
                            confidence = Confidence.MEDIUM,
                        ),
                        Finding(
                            "已记午餐",
                            "",
                            listOf("FOOD"),
                            domain = "FUEL",
                            reason = "午餐已记录",
                            suggestion = "查看下一餐",
                        ),
                        Finding(
                            "下一餐怎么吃",
                            "",
                            listOf("MEALS"),
                            domain = "Q0",
                            reason = "晚餐临近",
                            suggestion = "晚餐可以点番茄鸡蛋和青菜",
                            adviceTitle = "下一餐怎么吃",
                            target = "FUEL",
                        ),
                    ),
                    Finding("下一次短休去窗边远眺", "", listOf("EYES")),
                    ActionKind.SCREEN,
                    emptyList(),
                    Delivery.IN_APP,
                    null,
                    emptyList(),
                    emptyMap(),
                )
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                visible(By.text("记一下"))
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[Assistant::class.java]
                    activity.setContent {
                        DayTheme {
                            androidx.compose.foundation.layout.Column {
                                BodyOverview(vm, view, board)
                            }
                        }
                    }
                }
                visible(By.text("精神"))
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[Assistant::class.java].now = day.atMinute(620)
                }
                app.engine.analysis.state.value =
                    AnalysisView(
                        AiSettings(enabled = true),
                        Review(1, day, 620, "test", report),
                        date = day,
                    )
                visible(By.text("恢复信号尚可"))
                visible(By.text("下一段先处理一件短任务"))
                visible(By.text("晚餐可以点番茄鸡蛋和青菜"))
                visible(By.text("已记午餐"))
                assertFalse(device.hasObject(By.text("依据主睡眠和近期用屏")))
                assertFalse(device.hasObject(By.text("查看下一餐")))
                press("精神")
                visible(By.text("恢复信号尚可"))
                visible(By.text("AI 估计 · 有一定把握"))
                visible(By.text("依据主睡眠和近期用屏"))
                assertTrue(app.store.checkIns(0, Long.MAX_VALUE).isEmpty())
            }
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun adviceConfigurationCanBeEditedWithoutActivatingTheModel() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            assertNull(app.engine.setProfile(Profile(reminders = false)).error)
            ActivityScenario.launch(MainActivity::class.java).use {
                press("档案")
                press("建议配置")
                visible(By.text("新增建议"))
                press("下一餐怎么吃")
                visible(By.text("编辑建议"))
                press("跟随日程")
                press("日程类型")
                press("早餐")
                visible(By.text("早餐"))
                press("保存建议")
                visible(By.textStartsWith("早餐期间"))
                assertEquals(Kind.BREAKFAST, app.store.aiSettings().adviceRules.single().block)
                assertFalse(app.store.aiSettings().enabled)
                press("新增建议")
                visible(By.text("保存建议"))
                press("每天时段")
                visible(By.text("开始"))
                visible(By.text("结束"))
                visible(By.desc("返回")).click()
                visible(By.text("下一餐怎么吃"))
                assertEquals(1, app.store.aiSettings().adviceRules.size)
            }
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun compactHomeAndStatusUseOneQuickDrinkPreference() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            assertNull(
                app.engine
                    .setProfile(Profile(reminders = false, managed = setOf("private.fixture")))
                    .error
            )
            ActivityScenario.launch(MainActivity::class.java).use {
                visible(By.text("今日状态"))
                assertFalse(device.hasObject(By.text("管理私人应用")))
                assertFalse(device.hasObject(By.text("活动消耗")))
                press("已喝水")
                visible(By.text("设置一次饮水量"))
                press("取消")
                assertNull(app.store.profile()!!.quickWaterMl)
                assertTrue(app.store.checkIns(0, Long.MAX_VALUE).isEmpty())
                press("已喝水")
                editor().text = "0"
                visible(By.text("请用大于 0 的整数填写毫升数。"))
                assertNull(app.store.profile()!!.quickWaterMl)
                editor().text = "230"
                press("记录并设为默认")
                visible(By.text("已喝 230 ml"))
                assertEquals(230, app.store.profile()!!.quickWaterMl)
                assertEquals(230, app.store.checkIns(0, Long.MAX_VALUE).single().data.waterMl)
                press("今日状态")
                visible(By.text("数据来源"))
                press("已喝 230 ml")
                val stop = android.os.SystemClock.elapsedRealtime() + 10000
                while (
                    app.store.checkIns(0, Long.MAX_VALUE).size < 2 &&
                        android.os.SystemClock.elapsedRealtime() < stop
                ) android.os.SystemClock.sleep(50)
                assertFalse(device.hasObject(By.text("饮水 230 毫升")))
                press("今日记录")
                visible(By.text("饮水 230 毫升"))
                assertEquals(2, app.store.checkIns(0, Long.MAX_VALUE).size)
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                visible(By.text("已喝 230 ml"))
                press("档案")
                press("应用管理")
                visible(By.text("保存名单"))
            }
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun commonActionsHaveOneEntryAndNestedSettingsReturnToTheReminderScreen() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            assertNull(app.engine.setProfile(Profile(reminders = true)).error)
            ActivityScenario.launch(MainActivity::class.java).use {
                press("怎么用")
                visible(By.text("日常只看「此刻」"))
                press("提醒设置")
                visible(By.text("日程与状态提醒"))
                press("连接华为手环")
                visible(By.text("连接华为手环 8"))
                visible(By.desc("返回")).click()
                visible(By.text("手机通知"))
                visible(By.desc("返回")).click()
                press("档案")
                visible(By.text("提醒设置"))
                visible(By.text("华为手环"))
                visible(By.text("固定作息"))
                assertFalse(device.hasObject(By.text("清除本机档案和记录")))
            }
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun allLegacyRefusalsLeadToOneReadOnlyCheckAndOwnerEntryRequiresConsent() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        val example = "12345678901234567"
        try {
            assertNull(app.engine.setProfile(Profile(reminders = false)).error)
            val encrypted = app.protectBandOwner(example)
            assertFalse(encrypted.contains(example))
            assertEquals(example, app.readBandOwner(encrypted))
            val failed =
                com.codezyu.band.BandState(
                    address = "00:00:00:00:00:01",
                    edits =
                        com.codezyu.band.DeviceEdits(
                            failures =
                                mapOf(
                                    "读取表盘" to "手环拒绝读取已安装的表盘（27/02 · 186A4）",
                                    "安装表盘" to "手环拒绝开始安装（28/02 · 100004）",
                                    "读取闹钟" to "手环拒绝指令（08/03 · 186A4）",
                                )
                        ),
                )
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                visible(By.text("记一下"))
                scenario.onActivity { activity ->
                    activity.setContent {
                        DayTheme {
                            androidx.compose.foundation.layout.Column {
                                com.codezyu.band.ui.Status(failed, com.codezyu.band.ui.Page.FACES)
                                com.codezyu.band.ui.ControlAccess(app.wrist, failed)
                            }
                        }
                    }
                }
                visible(By.text("检查控制权限"))
                assertFalse(device.hasObject(By.textContains("186A4")))
                assertFalse(device.hasObject(By.textContains("100004")))
                press("核对原账号")
                visible(By.textContains("直接用现有配对检查控制权限"))
                editor().text = example
                visible(By.textContains("可能触发手环重置"))
                // The label has its own enabled semantics. Tapping it without consent must
                // leave the form on screen and must never initiate a Bluetooth transaction.
                press("连接并检查")
                visible(By.text("核对原华为账号"))
                press("取消")
                visible(By.text("检查控制权限"))
                assertFalse(app.wrist.state.value.ownerSaved)
            }
        } finally {
            app.engine.clear()
        }
    }

    @Test
    fun aSingleEntryShowsACombinedPreviewAndCanKeepOnlyTheObservation() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            assertNull(app.engine.setProfile(Profile(reminders = false)).error)
            ActivityScenario.launch(MainActivity::class.java).use {
                press("记一下")
                editor().text = "中午吃了碗面，有点恶心，明天休假"
                visible(By.text("确认记录并调整日程"))
                visible(By.text("按休息日安排"))
                visible(By.text("轻微恶心"))
                val buttons = device.findObjects(By.text("移除").pkg(app.packageName))
                buttons.minBy { it.visibleBounds.top }.click()
                press("确认记录")
                press("今日记录")
                visible(By.text("已缓解"))
                val data = app.store.checkIns(0, Long.MAX_VALUE).single().data
                assertEquals("午餐", data.meal)
                assertEquals(Feeling.NAUSEA, data.feelings.single().kind)
                assertNull(app.engine.snapshot()!!.calendarTomorrow.changes.workday)
            }
        } finally {
            app.engine.clear()
        }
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
    fun editReopenAndResetUnifiedPrompt() {
        assumeTrue(app.store.profile() == null && !app.store.hasKey())
        try {
            app.engine.setProfile(Profile(reminders = false))
            val first = "说清依据，给我一个行动。"
            ActivityScenario.launch(MainActivity::class.java).use {
                openSettings()
                openPrompt(Prompts.default).text = first
                visible(By.text(first))
                savePrompt()
                assertEquals(first, app.store.aiSettings().systemPrompt)
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                openSettings()
                assertEquals(first, openPrompt(first).text)
                press("恢复默认")
                visible(By.textStartsWith("你是日序"))
                savePrompt()
                assertEquals(Prompts.default, app.store.aiSettings().systemPrompt)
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
                press("今日记录")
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
                undoLatestOfTwo()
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
                press("今日记录")
                press("已缓解")
                visible(By.text("恶心已缓解"))
                val rows = app.store.checkIns(0, Long.MAX_VALUE)
                assertEquals(2, rows.size)
                assertNull(rows.last().data.energy)
                undoLatestOfTwo()
                visible(By.text("已缓解"))
                val original = app.store.checkIns(0, Long.MAX_VALUE).single()
                assertNull(original.data.energy)
                assertEquals(2, original.data.foods.size)
                assertEquals(Feeling.NAUSEA, original.data.feelings.single().kind)
            }
        } finally {
            app.engine.clear()
        }
    }
}
