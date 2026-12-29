package com.codezyu.dayplan

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter

private fun BodyDomain.icon() =
    when (id) {
        "EYES" -> DayIcons.Eyes
        "MIND" -> DayIcons.Mind
        "EARS" -> DayIcons.Ear
        "HEART" -> DayIcons.Heart
        "EXERCISE" -> DayIcons.DirectionsWalk
        "POSTURE" -> DayIcons.Spa
        "SLEEP" -> DayIcons.Bedtime
        "WATER" -> DayIcons.Drop
        "OUTSIDE" -> DayIcons.WbSunny
        else -> DayIcons.Restaurant
    }

internal fun BodyDomain.shortName() =
    when (id) {
        "HEART" -> "心率"
        "EXERCISE" -> "体力"
        "POSTURE" -> "肩颈"
        "SLEEP" -> "睡眠"
        "WATER" -> "水分"
        "FUEL" -> "能量"
        "OUTSIDE" -> "环境"
        else -> name
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BodyOverview(
    vm: Assistant,
    d: Dashboard,
    board: DailyBoard,
    entry: @Composable () -> Unit = {},
) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var showAnalysis by rememberSaveable { mutableStateOf(false) }
    val current = vm.ai.activeReview(board)
    val review = current?.takeIf { it.result.canSchedule }
    val minute = vm.now.offsetFrom(board.plan.date)
    val domains =
        board.body.domains +
            if (board.outside != null)
                listOf(BodyDomain("OUTSIDE", "室外环境", Priority.UNKNOWN, "", "", "", "E01"))
            else emptyList()
    val cards = domains.associate { it.id to vm.ai.display(board, d.insight.today, it) }
    val lines = vm.ai.adviceLines(board, cards.values.toList(), minute)
    if (review != null) {
        val result = review.result
        val action = result.action
        val at = action.plannedAt ?: review.minute + result.remindInMinutes
        val planned = result.delivery == Delivery.NOTIFY && at > minute
        Box(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF3442AF))
                .clickable(onClickLabel = "查看建议依据与反馈") { showAnalysis = true }
        ) {
            Sky(vm.now.hour, Modifier.matchParentSize())
            Column(
                Modifier.fillMaxWidth().padding(19.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(DayIcons.Vitality, null, Modifier.size(18.dp), tint = Color(0xFFFFD397))
                    Text(
                        if (planned) "${at.clock()} 建议" else "优先做这件事",
                        color = Color.White,
                        fontSize = 14.sp,
                    )
                    Spacer(Modifier.weight(1f))
                    Text("依据", color = Color.White, fontSize = 13.sp)
                    Icon(DayIcons.ChevronRight, null, Modifier.size(15.dp), tint = Color.White)
                }
                Text(
                    action.label,
                    Modifier.fillMaxWidth(.84f),
                    fontWeight = FontWeight.Bold,
                    fontSize = 23.sp,
                    lineHeight = 31.sp,
                    color = Color.White,
                )
                Text(
                    "AI 建议 · ${review.minute.clock()}",
                    color = Color.White.copy(.9f),
                    fontSize = 12.sp,
                )
            }
        }
        for (hold in result.hold) Label(
            listOf(hold.label, hold.detail).filter(String::isNotBlank).joinToString(" · ")
        )
        result.question?.let { question ->
            Tile { Item(question, end = "补充", onClick = { vm.show(Panel.CHECKIN, question) }) }
        }
    }
    entry()
    if (lines.isNotEmpty()) {
        val latest = lines.maxOf { it.source.minute }
        SectionTitle(
            when {
                lines.none { it.current } -> "上次建议 · ${latest.clock()}"
                else -> "分项建议"
            }
        )
        Tile {
            for ((i, line) in lines.withIndex()) {
                val part = cards[line.target]?.domain
                val name =
                    if (part != null && line.source.finding.adviceTitle != null)
                        "${part.shortName()} · ${line.title}"
                    else line.title
                if (i > 0)
                    HorizontalDivider(
                        Modifier.padding(start = 61.dp, end = 16.dp),
                        color = palette.outlineVariant.copy(.6f),
                    )
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { selected = line.source.finding.domain }
                        .padding(horizontal = 15.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    Glyph(part?.icon() ?: DayIcons.AutoAwesome, 34)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                name,
                                Modifier.weight(1f),
                                fontWeight = FontWeight.SemiBold,
                                color =
                                    if (line.current) palette.primary else palette.onSurfaceVariant,
                                fontSize = 14.sp,
                            )
                            line.whenText?.let { Label(it) }
                        }
                        Text(
                            line.text,
                            fontSize = 16.sp,
                            lineHeight = 23.sp,
                            color =
                                if (line.current) palette.onSurface else palette.onSurfaceVariant,
                        )
                    }
                    Icon(
                        DayIcons.ChevronRight,
                        null,
                        Modifier.size(17.dp),
                        tint = palette.onSurfaceVariant,
                    )
                }
            }
        }
    }
    val remaining = cards.values.filter { c -> lines.none { it.target == c.domain.id } }
    if (remaining.isNotEmpty()) {
        SectionTitle(if (lines.isEmpty()) "分项详情" else "其他项目")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in remaining.chunked(3)) Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (display in row) {
                    val part = display.domain
                    Row(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(15.dp))
                            .background(palette.surface)
                            .clickable { selected = part.id }
                            .padding(horizontal = 10.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(part.icon(), null, Modifier.size(18.dp), tint = palette.primary)
                        Text(part.shortName(), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    if (lines.isNotEmpty()) Label("点开查看判断依据和变化。建议用于安排日常活动，不能用于诊断。")
    if (showAnalysis && review != null) {
        ModalBottomSheet(
            onDismissRequest = { showAnalysis = false },
            containerColor = palette.background,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                ResultCard(vm, review, onQuestion = { showAnalysis = false })
            }
        }
    }
    val chosen = lines.firstOrNull { it.source.finding.domain == selected }
    val card = cards[chosen?.target ?: selected]
    if (card != null) {
        BodySheet(vm, card, board, chosen) { selected = null }
    } else if (chosen != null) {
        ModalBottomSheet(onDismissRequest = { selected = null }, containerColor = palette.surface) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SectionTitle(chosen.title)
                Text(chosen.text, fontSize = 18.sp, lineHeight = 26.sp)
                Label(chosen.source.finding.reason)
                TextButton({
                    selected = null
                    vm.show(Panel.ADVICE)
                }) {
                    Text("建议配置")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BodySheet(
    vm: Assistant,
    display: BodyDisplay,
    board: DailyBoard,
    line: AdviceLine?,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val part = display.domain
    val judged = display.judged
    val history = remember(board.history, part.id) { board.history.changesFor(part.id) }
    ModalBottomSheet(
        onDismissRequest = close,
        containerColor = palette.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Glyph(part.icon(), 44)
                Column {
                    Text(part.name, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(
                        display.headline,
                        color = palette.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    judged?.let {
                        Label(
                            (if (display.current) "分析于 " else "上次判断 · ") +
                                it.timeText(board.plan.date)
                        )
                    }
                }
            }
            val suggestion = line?.text ?: judged?.finding?.suggestion
            if (!suggestion.isNullOrBlank()) {
                if (!display.current && line?.current != true && judged != null)
                    Label("当时的建议 · ${judged.timeText(board.plan.date)}")
                else line?.whenText?.let { Label("$it 建议") }
                Text(
                    suggestion,
                    Modifier.fillMaxWidth()
                        .background(palette.primaryContainer, RoundedCornerShape(14.dp))
                        .padding(15.dp),
                    color = palette.onPrimaryContainer,
                    lineHeight = 22.sp,
                )
                if (line?.source?.finding?.adviceTitle != null) Label(line.source.finding.reason)
            }
            if (judged != null) {
                val finding = judged.finding
                SectionTitle(if (display.current) "判断依据" else "当时的依据")
                finding.confidence?.let { Label("AI 估计 · ${it.label}") }
                if (finding.reason.isNotBlank())
                    Text(finding.reason, fontSize = 15.sp, lineHeight = 23.sp)
                if (finding.detail.isNotBlank()) Label("仍不确定 · " + finding.detail)
            }
            SectionTitle("今日记录")
            Text(display.reading.detail, fontSize = 15.sp, lineHeight = 23.sp)
            if (part.id == "MIND") {
                val today = vm.data?.calendarToday
                if (today != null) {
                    SectionTitle("修正今日精神状态")
                    Segments(Energy.entries.map { it.label }, today.changes.energy.ordinal) { index
                        ->
                        vm.run(close = false, onSaved = close) {
                            vm.app.engine.change(
                                Edit(
                                    today.plan.date,
                                    today.changes.copy(energy = Energy.entries[index]),
                                    "今日节奏已更新",
                                )
                            )
                        }
                    }
                }
            }
            val settingsDisabled = !vm.ai.settings.enabled || !vm.ai.settings.inScope(part.id)
            if (display.reading.missing || part.id == "HEART" || part.id == "EARS") {
                TextButton({
                    close()
                    vm.show(Panel.SOURCES)
                }) {
                    Text("查看数据来源")
                }
            }
            if (settingsDisabled || vm.ai.message != null) {
                TextButton({
                    close()
                    vm.show(Panel.AI)
                }) {
                    Text(if (settingsDisabled) "设置 AI 分析范围" else "查看连接和重试")
                }
            }
            if (history.isNotEmpty()) {
                SectionTitle("近期状态变化")
                for ((row, label) in history) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        Label(
                            row.date.format(DateTimeFormatter.ofPattern("MM/dd")) +
                                "  " +
                                row.minute.clock()
                        )
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            if (row.date != judged?.day || row.minute != judged.minute)
                                row.measurement(part.id)?.let { Label(it) }
                        }
                    }
                }
                Label("仅列有记录的时间点。未记录时段不代表已经恢复。")
            }
            vm.app.knowledge.cards[part.evidence]?.let { card ->
                SectionTitle("参考依据")
                Label(card.claim + " " + card.limit)
                TextButton(
                    onClick = {
                        runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(card.url))
                                )
                            }
                            .onFailure { vm.say("未找到可以打开链接的应用") }
                    }
                ) {
                    Text(card.source + " ↗")
                }
            }
        }
    }
}
