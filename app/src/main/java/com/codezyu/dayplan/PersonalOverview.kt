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
                    add("近两小时用屏 ${b.screen120.duration()}")
                if (b.similar != null && b.similar.days > 0) add("可对比 ${b.similar.days} 个相似时段")
            }
            .joinToString(" · ")
            .ifBlank { "暂无可比记录" }
    Tile {
        Item(
            "个人参照",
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
                voiced?.let { Label("${it.time()} · ${it.change.label}") }
                if (b.phoneMinutes != null || b.computerMinutes > 0) {
                    Label(
                        "电脑约 ${b.computerMinutes.duration()} · 手机 ${b.phoneMinutes?.duration()?:"未接入"}"
                    )
                    Label("合并用屏 ${b.screenMinutes.duration()} · 本段 ${b.visualMinutes.duration()}")
                }
                HorizontalDivider(color = palette.outlineVariant)
                Text("与平常相比", fontWeight = FontWeight.SemiBold)
                b.stepReference?.let { Label("今天 ${b.steps} 步。$it") }
                for (metric in metrics) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            metric.label +
                                " · " +
                                if (metric.unit == "分钟") metric.value.duration()
                                else "${metric.value} ${metric.unit}",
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
                b.similar
                    ?.takeIf { it.days > 0 }
                    ?.let { similar ->
                        HorizontalDivider(color = palette.outlineVariant)
                        Text("相似时段", fontWeight = FontWeight.SemiBold)
                        Label(similar.summary)
                        similar.actions.forEach { Label(it.summary) }
                    }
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
                h.next?.let { Label("${it.clock()} 提醒喝水") }
                h.conditional?.let { Label(it) }
            }
    }
}
