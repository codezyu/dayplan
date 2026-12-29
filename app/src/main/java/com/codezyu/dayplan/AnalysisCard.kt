package com.codezyu.dayplan

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AnalysisStatus(vm: Assistant, board: DailyBoard) {
    val value = vm.ai
    val review = value.review
    when {
        board.journal.urgent -> UrgentHint()
        value.pending -> Unit
        !value.settings.enabled ->
            Tile {
                Item(
                    "AI 综合分析未开启",
                    "开启后可根据记录分析身体状态、估算餐食并安排提醒。",
                    DayIcons.AutoAwesome,
                    end = "去设置",
                    onClick = { vm.show(Panel.AI) },
                )
            }
        value.message != null ->
            Tile {
                Item(
                    value.message,
                    "查看设置或重试",
                    DayIcons.AutoAwesome,
                    onClick = { vm.show(Panel.AI) },
                )
            }
    }
}

@Composable
private fun FindingRow(item: Finding, result: AnalysisResult, completion: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            listOfNotNull(item.domain?.let { AI_DOMAINS[it] }, item.label).joinToString(" · "),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (item.reason.isNotBlank()) Label(item.reason)
        if (item.suggestion.isNotBlank() && item.actionable) Label(item.suggestion)
        completion?.let { Label(it, color = palette.primary) }
        if (item.detail.isNotBlank()) Label(item.detail)
        for (id in item.ids) result.evidence[id]?.let { Label("· $it") }
    }
}

@Composable
internal fun ResultCard(
    vm: Assistant,
    review: Review,
    history: Boolean = false,
    onQuestion: () -> Unit = {},
) {
    val r = review.result
    var expanded by remember(review.id) { mutableStateOf(!history) }
    Tile {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Glyph(DayIcons.AutoAwesome, 30)
                Text(
                    if (history) "${review.day} · ${review.minute.clock()}"
                    else "AI 综合分析 · ${review.minute.clock()}",
                    modifier = Modifier.weight(1f),
                    color = palette.primary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton({ expanded = !expanded }) { Text(if (expanded) "收起" else "依据") }
            }
            Text(r.action.label, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 27.sp)
            if (!expanded && r.action.detail.isNotBlank()) Label(r.action.detail)
            if (expanded || history) Label(r.applied, color = palette.primary)
            if (history && r.delivery == Delivery.NOTIFY && r.remindInMinutes > 0)
                Label("建议在 ${(review.minute+r.remindInMinutes).clock()} 提醒，到时根据最新状态复核。")
            if (history && r.unpriced.isNotEmpty()) Label("本轮有 ${r.unpriced.size} 条餐食没有估算结果")
            if (history && r.missing.isNotEmpty())
                Label("本轮缺少 · " + r.missing.joinToString("、") { AI_DOMAINS[it].orEmpty() })
            for (h in r.hold) Label(
                listOf(h.label, h.detail).filter { it.isNotEmpty() }.joinToString(" · ")
            )
            r.question?.let {
                if (history) Label(it)
                else
                    TextButton(
                        onClick = {
                            onQuestion()
                            vm.show(Panel.CHECKIN, it)
                        }
                    ) {
                        Text("$it  补充")
                    }
            }
            if (expanded) {
                HorizontalDivider(color = palette.outlineVariant)
                val today = vm.data?.takeIf { it.today.plan.date == review.day }?.responses
                var past by remember(review.day) { mutableStateOf<Map<String, Response>?>(null) }
                if (today == null) {
                    LaunchedEffect(review.day, vm.sourceRevision) {
                        past = withContext(Dispatchers.IO) { vm.app.store.responses(review.day) }
                    }
                }
                val steps = review.steps().associateBy { it.domain }
                fun state(id: String?): String? {
                    val step = steps[id] ?: return null
                    val answers = today ?: past ?: return null
                    return if (answers[step.key] == Response.DONE) "已完成" else "未完成"
                }
                FindingRow(r.action, r, state("MAIN"))
                for (f in r.findings) FindingRow(f, r, state(f.domain))
                for (f in r.hold) FindingRow(f, r)
                for (m in r.mealEstimates) Label(
                    listOfNotNull(m.amount?.text, m.basis).joinToString(" · ")
                )
                if (r.reviewOn.isNotEmpty()) Label("下次留意 · " + r.reviewOn.joinToString("、"))
            }
            if (review.effect != null) Label("已反馈 · ${review.effect.label}")
            else if (!history && expanded) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ActionEffect.entries.forEach { effect ->
                        FilterChip(
                            selected = false,
                            onClick = { vm.rateAnalysis(review, effect) },
                            enabled = !vm.busy,
                            label = { Text(effect.label) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReviewHistory(vm: Assistant, date: LocalDate) {
    var recent by remember { mutableStateOf(emptyList<Review>()) }
    LaunchedEffect(date, vm.ai.review?.id, vm.sourceRevision) {
        recent = withContext(Dispatchers.IO) { vm.app.store.reviews(date) }
    }
    if (recent.isNotEmpty()) {
        SectionTitle("近期 AI 分析")
        var open by remember { mutableStateOf(false) }
        TextButton(onClick = { open = !open }) { Text(if (open) "收起分析记录" else "查看最近 7 天的分析和反馈") }
        if (open) recent.forEach { ResultCard(vm, it, true) }
    }
}
