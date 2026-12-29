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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter

private val parts =
    listOf("EYES", "MIND", "EARS", "HEART", "EXERCISE", "POSTURE", "SLEEP", "WATER", "FUEL")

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
        else -> DayIcons.Restaurant
    }

private fun BodyDomain.shortName() =
    when (id) {
        "HEART" -> "心率"
        "EXERCISE" -> "体力"
        "POSTURE" -> "肩颈"
        "SLEEP" -> "睡眠"
        "WATER" -> "水分"
        "FUEL" -> "能量"
        else -> name
    }

@Composable
internal fun BodyOverview(vm: Assistant, d: Dashboard, board: DailyBoard) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val body = board.body
    val review =
        vm.ai.review?.takeIf {
            it.day == board.plan.date &&
                it.result.canSchedule &&
                !vm.ai.pending &&
                vm.ai.message == null
        }
    val cards = body.domains.associate { it.id to vm.ai.display(board, d.insight.today, it) }
    val last =
        cards.values.mapNotNull { it.judged }.maxWithOrNull(compareBy({ it.day }, { it.minute }))
    val focus =
        cards["MIND"]?.takeIf {
            it.judged != null && it.judged.day == last?.day && it.judged.minute == last.minute
        } ?: cards.values.firstOrNull { it.judged != null && it.judged == last }
    val title =
        review?.result?.action?.label
            ?: if (focus == null) "今日身体记录"
            else if (focus.headline.startsWith(focus.domain.shortName())) focus.headline
            else "${focus.domain.shortName()} · ${focus.headline}"
    val caption =
        when {
            review != null -> "AI 身体分析 · ${review.minute.clock()}"
            last != null -> "最近判断 · ${last.timeText(board.plan.date)}"
            else -> "本机记录 · ${vm.now.toLocalTime().minuteOfDay().clock()}"
        }
    val details =
        review?.result?.action?.detail?.takeIf(String::isNotBlank)
            ?: listOfNotNull(
                    d.insight.today?.sleepMinutes?.let { "主睡眠 ${it.duration()}" },
                    board.steps?.let { "$it 步" },
                    if (board.phoneMinutes != null || board.computerMinutes > 0)
                        "用屏 ${board.screenMinutes.duration()}"
                    else null,
                )
                .joinToString(" · ")
                .ifBlank { "点开下方项目查看记录和来源" }
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF3442AF))
            .clickable { selected = focus?.domain?.id ?: "MIND" }
    ) {
        Sky(vm.now.hour, Modifier.matchParentSize())
        Column(
            Modifier.fillMaxWidth().padding(19.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(DayIcons.Vitality, null, Modifier.size(17.dp), tint = Color(0xFFFFD397))
                Text(caption, fontSize = 13.sp, color = Color.White)
            }
            Text(
                title,
                Modifier.fillMaxWidth(.82f),
                fontWeight = FontWeight.Bold,
                fontSize = 23.sp,
                lineHeight = 31.sp,
                color = Color.White,
            )
            Text(
                details,
                Modifier.fillMaxWidth(.72f),
                fontSize = 14.sp,
                lineHeight = 21.sp,
                color = Color.White,
            )
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        for (row in parts.chunked(3)) {
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (id in row) {
                    val display = cards.getValue(id)
                    val part = display.domain
                    val accent =
                        if (display.judged != null || !display.reading.missing) palette.primary
                        else palette.onSurfaceVariant
                    Column(
                        Modifier.weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(17.dp))
                            .background(
                                lerp(
                                    palette.surface,
                                    accent,
                                    if (part.priority <= Priority.NEXT) .105f else .025f,
                                )
                            )
                            .border(
                                1.dp,
                                if (part.priority <= Priority.NEXT) accent.copy(.22f)
                                else palette.outlineVariant,
                                RoundedCornerShape(17.dp),
                            )
                            .clickable { selected = id }
                            .padding(horizontal = 10.dp, vertical = 11.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(part.icon(), null, Modifier.size(17.dp), tint = accent)
                            Text(
                                part.shortName(),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(display.headline, color = accent, fontSize = 12.sp, lineHeight = 17.sp)
                        display.judged?.let { value ->
                            val sub =
                                when {
                                    !display.current &&
                                        (review != null ||
                                            value.day != last?.day ||
                                            value.minute != last.minute) ->
                                        "上次 " + value.timeText(board.plan.date)
                                    display.reading.missing ||
                                        display.reading.summary == display.headline -> null
                                    else -> display.reading.summary
                                }
                            if (sub != null)
                                Text(
                                    sub,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = palette.onSurfaceVariant,
                                )
                        }
                    }
                }
            }
        }
    }
    Label("点任一项查看依据、恢复建议和近 7 天的变化。状态反映可观察的负担，不能用于诊断。")
    cards[selected]?.let { display -> BodySheet(vm, display, board) { selected = null } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BodySheet(vm: Assistant, display: BodyDisplay, board: DailyBoard, close: () -> Unit) {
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
            SectionTitle("今日记录")
            Text(display.reading.detail, fontSize = 15.sp, lineHeight = 23.sp)
            if (judged != null) {
                val finding = judged.finding
                SectionTitle(if (display.current) "判断依据" else "当时的依据")
                if (finding.reason.isNotBlank())
                    Text(finding.reason, fontSize = 15.sp, lineHeight = 23.sp)
                if (finding.detail.isNotBlank()) Label("仍不确定 · " + finding.detail)
                if (finding.suggestion.isNotBlank()) {
                    if (!display.current) Label("当时的建议 · ${judged.timeText(board.plan.date)}")
                    Text(
                        finding.suggestion,
                        Modifier.fillMaxWidth()
                            .background(palette.primaryContainer, RoundedCornerShape(14.dp))
                            .padding(15.dp),
                        color = palette.onPrimaryContainer,
                        lineHeight = 22.sp,
                    )
                }
            }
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
