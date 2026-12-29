package com.codezyu.dayplan

import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BodyDisplayTest {
    private val day = LocalDate.of(2025, 9, 9)
    private val options = AiSettings(enabled = true)

    private fun eye(label: String) =
        Finding(label, "", listOf("EYES"), domain = "EYES", reason = "已知用屏", suggestion = "离屏看看远处")

    private fun point(minute: Int, label: String) =
        BodyPoint(
            day,
            minute,
            JSONObject()
                .put("states", JSONObject().put("EYES", label))
                .put("details", JSONObject().put("EYES", "用屏记录"))
                .toString(),
        )

    @Test
    fun expiredActionsAndCachedSuggestionsAreNotCurrentAtAnotherMealOrDuringRefresh() {
        val plan =
            Plan(
                day,
                listOf(Block("meal", Kind.DINNER, 1110, 1145), Block("off", Kind.FREE, 1145, 1360)),
                Pace.USUAL,
            )
        val report =
            AnalysisResult(
                listOf(eye("用眼时间偏长")),
                Finding("先吃晚饭", "", listOf("DAY")),
                ActionKind.MEAL,
                emptyList(),
                Delivery.IN_APP,
                null,
                emptyList(),
                emptyMap(),
            )
        val view = AnalysisView(options, Review(1, day, 1143, "fixture", report))
        assertNotNull(view.activeReview(plan, 1144))
        assertNull(view.activeReview(plan, 1145))
        assertNull(view.activeReview(plan, 1255))
        assertNull(view.copy(pending = true).activeReview(plan, 1144))
        assertNull(view.copy(message = "网络中断").activeReview(plan, 1144))
        assertNull(view.activeReview(plan.copy(date = day.plusDays(1)), 1144))
    }

    @Test
    fun loadingRowsDisappearWithoutRemovingMeasurements() {
        val rows =
            listOf(
                point(740, "待 AI 分析"),
                point(739, "无新增记录"),
                point(735, "正在分析"),
                point(734, "无新增记录"),
                point(730, "待分析"),
                point(728, "有用屏记录"),
            )
        assertTrue(rows.first().labels.isEmpty())
        val clean = rows.changesFor("EYES")
        assertEquals(listOf(739, 728), clean.map { it.first.minute })
        assertEquals("用屏记录", clean.first().first.measurement("EYES"))
        val partial = BodyPoint(day, 739, """{"states":{"EARS":"有播放记录"},"screen":93}""")
        val merged = partial.retaining(rows[1])
        assertEquals("无新增记录", merged.labels["EYES"])
        assertEquals("有播放记录", merged.labels["EARS"])
        assertEquals(93, JSONObject(merged.state).getInt("screen"))
        assertEquals("用屏记录", merged.measurement("EYES"))
        assertNull(partial.retaining(rows[3]).labels["EYES"])
    }

    @Test
    fun historyIsTimestampedAndUnrelatedPartialAnswersDoNotOverwriteIt() {
        val previous =
            AnalysisView(settings = options)
                .rememberFindings(listOf(eye("按需离屏")), day.minusDays(1), 1373)
        val partial =
            previous
                .copy(pending = true)
                .rememberFindings(
                    listOf(eye("待 AI 分析"), Finding("无不适记录", "", listOf("MEDIA"), domain = "EARS")),
                    day,
                    720,
                )
        assertEquals("按需离屏", partial.latest["EYES"]!!.finding.label)
        assertEquals("昨天 22:53", partial.latest["EYES"]!!.timeText(day))
        assertEquals("12:00", partial.latest["EARS"]!!.timeText(day))
        val never =
            AnalysisView(options.copy(exposure = false))
                .rememberFindings(listOf(eye("示例")), day, 721)
        assertTrue(never.latest.isEmpty())
    }

    @Test
    fun playbackEvidenceIsPreciseAtStartAndAppNamesStayLocal() {
        val missing = MusicTime(false, false, null, null)
        assertTrue(missing.playbackText().missing)
        assertFalse(missing.exposureFact().contains("0 分钟"))
        val empty = MusicTime(true, true, 0, null)
        assertTrue(empty.playbackText().summary.contains("未识别"))
        val live = MusicTime(true, true, 12, 12, 12, VideoPosition.BACK)
        assertTrue(live.playbackText().summary.contains("B 站"))
        assertTrue(live.exposureFact().contains("不足 1 分钟"))
        assertFalse(live.exposureFact().contains("B 站"))
        assertFalse(live.exposureFact().contains("bili"))
        val combined = MusicTime(true, true, 600, 255, 240, VideoPosition.BACK)
        assertTrue(combined.exposureFact().contains("10 分钟"))
        assertTrue(combined.exposureFact().contains("其中后台媒体 4 分钟"))
    }
}
