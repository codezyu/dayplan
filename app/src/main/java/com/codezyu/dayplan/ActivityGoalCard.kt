package com.codezyu.dayplan

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ActivityGoalCard(vm: Assistant, d: Dashboard, board: DailyBoard) {
    val target = d.profile.activeKcalGoal
    if (target == null) {
        Tile {
            Item(
                "活动消耗目标",
                "设置后，AI 可在下班后给出运动建议",
                DayIcons.DirectionsWalk,
                "设置",
                onClick = { vm.show(Panel.RULES) },
            )
        }
        return
    }
    val progress = ActivityProgress(target, board.activeKcal)
    val ai = vm.ai
    val result = ai.review?.takeIf { it.day == board.plan.date }?.result
    val exercise = result?.finding("EXERCISE")
    val session = result?.afterWork
    val evening = board.afterWork
    val at = evening?.reviewAt
    val now = vm.now.offsetFrom(board.plan.date)
    val reason =
        when {
            !board.allowActivity || d.profile.activityMinutes == 0 -> "今日运动安排已暂停"
            !ai.settings.enabled -> "开启 AI 综合分析后，可根据目标给出运动建议。"
            !ai.settings.health -> "启用「手环与运动」分析后，可获得目标建议。"
            evening == null -> "今天没有排定工作。"
            at == null -> "下班后没有合适的空档。"
            at > now ->
                if (d.profile.reminders) "预计 ${at.clock()} 评估下班后的运动安排"
                else "已关闭定时提醒，${at.clock()} 后可在这里查看建议。"
            ai.pending -> "正在结合今天的活动和恢复情况分析…"
            session != null -> null
            evening.request(now) == null -> "今天的活动时段已结束。"
            else -> ai.message ?: "等待下班后的运动分析"
        }
    Tile {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(DayIcons.DirectionsWalk, null, Modifier.size(21.dp), tint = palette.primary)
                Spacer(Modifier.width(8.dp))
                Text(
                    "今日活动消耗",
                    Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                )
                TextButton({ vm.show(Panel.RULES) }) { Text("修改目标") }
            }
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    progress.recorded?.toString() ?: "待同步",
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    color = palette.primary,
                )
                Label("/ $target 千卡", Modifier.padding(bottom = 2.dp))
                Spacer(Modifier.weight(1f))
                progress.remaining?.let { Label(if (it == 0) "已达目标" else "还差 $it 千卡") }
            }
            progress.recorded?.let { kcal ->
                LinearProgressIndicator(
                    progress = { (kcal.toFloat() / target).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(7.dp),
                )
            }
            val sampled = d.insight.today?.takeIf { it.energyKcal != null }?.activitySampleMs
            Label(
                when {
                    progress.recorded == null -> "没有活动消耗记录，暂不能计算差额。"
                    sampled != null -> "手环估算 · 活动采样 ${sampled.asClock()}"
                    d.insight.today?.energyKcal != null -> "手环估算 · 暂无采样时刻"
                    else -> "健康平台估算 · 不含静息消耗"
                }
            )
            HorizontalDivider(color = palette.outlineVariant)
            if (reason != null) Label(reason, color = palette.primary)
            if (session != null && reason == null) {
                val heading =
                    when (session.decision) {
                        WorkoutDecision.MOVE -> "${session.start?.clock()}  ${session.description}"
                        WorkoutDecision.REST -> "下班后先休息"
                        WorkoutDecision.WAIT -> "暂缓运动，稍后再看"
                        WorkoutDecision.DONE -> "今天无需加练"
                    }
                Text(heading, fontWeight = FontWeight.SemiBold, color = palette.primary)
            }
            if (exercise != null && board.allowActivity && d.profile.activityMinutes > 0) {
                Text(exercise.suggestion, fontSize = 15.sp)
                Label(exercise.reason)
            }
        }
    }
}
