package com.codezyu.dayplan

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId

internal fun PersonalMetric.description(): String = buildString {
    append("$label $value $unit")
    if (median == null || delta == null) {
        append("，可比记录不足")
        return@buildString
    }
    append("，前 $windowDays 天有 $samples 天可比，中位数 $median $unit")
    if (delta != 0) append(if (delta > 0) "，高 $delta $unit" else "，低 ${-delta} $unit")
    else append("，与中位数相同")
    mad?.let { append("，通常波动 $it $unit") }
    if (trend.isNotEmpty()) append("。$trend")
}

private fun PersonalMetric.compareText(): String =
    when {
        delta == null -> "积累中"
        delta == 0 -> "与平时相同"
        delta > 0 -> "高 $delta $unit"
        else -> "低 ${-delta} $unit"
    }

private fun ActiveFeeling.time() =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime().minuteOfDay().clock()

@Composable
internal fun PersonalOverview(d: Dashboard, b: DailyBoard) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val metrics = d.insight.metrics
    val voiced = b.journal.alertness()
    val sleep = metrics.firstOrNull { it.key == "SLEEP" }
    val summary =
        buildList {
                voiced?.let { add("${it.time()} 本人报告 · ${it.change.label}") }
                if (sleep?.delta != null) add("主睡眠${sleep.compareText()}")
                if (b.phoneMinutes != null || b.computerMinutes > 0)
                    add("近两小时用屏约 ${b.screen120} 分钟")
                if (b.similar != null && b.similar.days > 0) add("可对比 ${b.similar.days} 个相似时段")
            }
            .joinToString(" · ")
            .ifBlank { "记录不足的项目保留未知" }
    Tile {
        Item(
            "我的个人参照",
            summary,
            DayIcons.Mind,
            end = if (expanded) "收起" else "展开",
            onClick = { expanded = !expanded },
        )
        if (expanded) {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("本人感受与当前负担", fontWeight = FontWeight.SemiBold)
                Label(
                    voiced?.let { "${it.time()} 记录${it.change.label}，只代表报告当时的感受。" }
                        ?: "尚未明确报告困倦或清醒，不能单凭睡眠或用屏断定现在有多累。"
                )
                if (b.journal.earlier.isNotEmpty())
                    Label(
                        "昨天报告 · " +
                            b.journal.earlier.joinToString("、") { it.change.label } +
                            "。今天的情况未确认。"
                    )
                if (b.phoneMinutes != null || b.computerMinutes > 0) {
                    Label(
                        "电脑推算 ${b.computerMinutes} 分钟 · 手机 ${b.phoneMinutes?.let{"$it 分钟"}?:"未接入"}" +
                            (b.overlapMinutes?.let { " · 重叠 $it 分钟" }.orEmpty()) +
                            "。今天合并约 ${b.screenMinutes} 分钟。"
                    )
                    Label(
                        "近半小时用屏约 ${b.screen30} 分钟，近一小时 ${b.screen60} 分钟，近两小时 ${b.screen120} 分钟。只统计今天可见的时段。" +
                            "当前连续用屏 ${b.visualMinutes} 分钟，持续专注参考段 ${b.boutMinutes} 分钟。"
                    )
                }
                if (b.journal.today.any { it.data.offlineMinutes != null })
                    Label("已按本人说明扣除没有用电脑的时段，工作安排和手机记录不变。")
                HorizontalDivider(color = palette.outlineVariant)
                Text("与平常相比", fontWeight = FontWeight.SemiBold)
                b.stepReference?.let { Label("今天 ${b.steps} 步。$it") }
                for (metric in metrics) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "${metric.label} · ${metric.value} ${metric.unit}",
                            modifier = Modifier.weight(1f),
                            fontSize = 14.sp,
                        )
                        Text(
                            metric.compareText(),
                            fontSize = 14.sp,
                            color = palette.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (metric.median != null) {
                        Label(
                            "前 ${metric.windowDays} 天 · ${metric.samples} 个有效日 · 中位数 ${metric.median} ${metric.unit} · 通常波动 ${metric.mad} ${metric.unit}" +
                                if (metric.trend.isBlank()) "" else "\n${metric.trend}"
                        )
                    }
                }
                Label(
                    "每项单独统计。前 28 天满 7 个有效日后使用个人参照，资料较少时用前 7 天至少 3 个有效日初步对比。通常波动为各天与中位数之差的绝对值再取中位数。"
                )
                HorizontalDivider(color = palette.outlineVariant)
                Text("相似时段与反馈", fontWeight = FontWeight.SemiBold)
                Label(b.similar?.summary ?: "还在积累可比时段。按工作状态、当前任务和起床后经过的时间匹配，每天最多选一次。")
                b.similar?.actions.orEmpty().forEach { Label(it.summary) }
                Label("只看前 28 天最相近的至多 12 天。反馈反映以往经历，未回应保持未知。")
            }
        }
    }
}

@Composable
internal fun DrinkDetails(board: DailyBoard) {
    val h = board.hydration ?: return
    var expanded by rememberSaveable { mutableStateOf(false) }
    Tile {
        val known = board.water.recorded?.let { "已记 $it 毫升" } ?: "未记录饮水量"
        val unknown = if (h.unknownCount > 0) " · 另有 ${h.unknownCount} 次量未知" else ""
        val last = board.lastDrinkMinute?.let { " · 上次 ${it.clock()}" }.orEmpty()
        Item(
            "饮水节奏",
            known + unknown + last,
            DayIcons.Drop,
            end = if (expanded) "收起" else "依据",
            onClick = { expanded = !expanded },
        )
        if (expanded)
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Label(h.reference)
                if (h.reason.isNotBlank()) Label(h.reason)
                h.next?.let { Label("预计 ${it.clock()} 提醒喝水。实际通知会避开会议和休息。") }
                h.conditional?.let { Label(it) }
                Label("提醒时间由 AI 安排，不能换算成身体缺水量。说“刚喝过水”只更新时间，之后可以补充那杯的量。")
            }
    }
}
