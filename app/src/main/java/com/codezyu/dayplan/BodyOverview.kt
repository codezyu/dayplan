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
private fun tone(priority: Priority) =
    when (priority) {
        Priority.NOW -> if (isSystemInDarkTheme()) Color(0xFFFFB79A) else Color(0xFFAD4225)
        Priority.NEXT -> if (isSystemInDarkTheme()) Color(0xFFFFD794) else Color(0xFF905400)
        Priority.WATCH -> if (isSystemInDarkTheme()) Color(0xFFD4B9FF) else Color(0xFF7141A7)
        Priority.RECORDED -> palette.primary
        Priority.UNKNOWN -> palette.onSurfaceVariant
    }

@Composable
internal fun BodyOverview(vm: Assistant, d: Dashboard, board: DailyBoard) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val body = board.body
    val top = body.domains.firstOrNull { it.priority <= Priority.WATCH }
    val firstTip = board.advice.firstOrNull()
    val now = vm.now.toLocalTime().minuteOfDay()
    val title =
        when {
            board.journal.holdActivity -> "先照顾当前感受"
            top == null -> if (d.insight.status == Status.UNKNOWN) "按作息安排" else "按平常节奏"
            top.id == "SLEEP" -> "优先恢复"
            top.id == "MIND" -> "让精神放松"
            top.id == "EYES" -> "让眼睛歇一歇"
            top.id == "EARS" -> "给耳朵一点安静"
            top.id == "WATER" -> "留意水分补给"
            top.id == "POSTURE" -> "活动一下肩颈"
            top.id == "EXERCISE" -> top.state
            else -> top.name + " · " + top.state
        }
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF3442AF))
            .clickable { if (top != null) selected = top.id else vm.show(Panel.SOURCES) }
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
                Icon(
                    top?.icon() ?: DayIcons.Vitality,
                    null,
                    Modifier.size(17.dp),
                    tint = Color(0xFFFFD397),
                )
                Text("身体状态 · ${now.clock()} 估计", fontSize = 13.sp, color = Color.White)
            }
            Text(
                title,
                Modifier.fillMaxWidth(.82f),
                fontWeight = FontWeight.Bold,
                fontSize = 23.sp,
                lineHeight = 31.sp,
                color = Color.White,
            )
            val text =
                when {
                    board.journal.holdActivity -> "已暂缓可选活动。感受发生变化时，可在上方更新。"
                    top != null &&
                        top.id in listOf("MIND", "SLEEP") &&
                        d.insight.signals.isNotEmpty() -> d.insight.description
                    top != null -> top.basis
                    firstTip != null ->
                        "${if(firstTip.at<=now)"现在" else firstTip.at.clock()} · ${firstTip.title}"
                    else -> d.insight.description
                }
            Text(
                text,
                Modifier.fillMaxWidth(.72f),
                fontSize = 14.sp,
                lineHeight = 21.sp,
                color = Color.White,
            )
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        for (row in parts.chunked(3)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (id in row) {
                    val part = body.domains.first { it.id == id }
                    val accent = tone(part.priority)
                    Column(
                        Modifier.weight(1f)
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
                        Text(part.state, color = accent, fontSize = 12.sp, lineHeight = 17.sp)
                    }
                }
            }
        }
    }
    Label("点任一项查看依据、恢复建议和近 7 天的变化。状态反映可观察的负担，不能用于诊断。")
    val part = body.domains.find { it.id == selected }
    if (part != null) BodySheet(vm, part, board) { selected = null }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BodySheet(vm: Assistant, part: BodyDomain, board: DailyBoard, close: () -> Unit) {
    val context = LocalContext.current
    val history =
        remember(board.history, part.id) {
            val points = mutableListOf<Pair<BodyPoint, String>>()
            for (row in board.history.asReversed()) {
                val label = row.labels[part.id] ?: continue
                if (
                    label != points.lastOrNull()?.second ||
                        row.date != points.lastOrNull()?.first?.date
                )
                    points += row to label
            }
            points.asReversed().take(10)
        }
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
                    Text(part.state, color = tone(part.priority), fontWeight = FontWeight.SemiBold)
                }
            }
            SectionTitle("判断依据")
            Text(part.basis, fontSize = 15.sp, lineHeight = 23.sp)
            if (part.id == "EYES" || part.id == "MIND")
                Label(
                    "手机解锁用屏 ${board.phoneMinutes?.duration()?:"未接入"} · 电脑估计 ${board.computerMinutes.duration()}。重叠时段只算一次。"
                )
            if (part.id == "HEART") Label("最近一次心率保留采样时刻。运动时段只根据明确记录识别，静息和睡眠心率分别比较。")
            Text(
                part.action,
                Modifier.fillMaxWidth()
                    .background(palette.primaryContainer, RoundedCornerShape(14.dp))
                    .padding(15.dp),
                color = palette.onPrimaryContainer,
                lineHeight = 22.sp,
            )
            if (part.priority == Priority.UNKNOWN || part.id == "HEART") {
                TextButton({
                    close()
                    vm.show(Panel.SOURCES)
                }) {
                    Text("查看数据来源")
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
                            if (row != board.history.firstOrNull())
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
