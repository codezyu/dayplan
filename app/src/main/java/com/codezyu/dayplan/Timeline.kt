package com.codezyu.dayplan

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun Timeline(vm: Assistant, d: Dashboard) {
    val record = if (vm.preview) d.calendarTomorrow else d.calendarToday
    val plan = record.plan
    val now = vm.now.offsetFrom(plan.date)
    val current = plan.blocks.indexOfFirst { it.covers(now) }
    val list =
        key(plan.date) {
            rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, current - 1))
        }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("日程", Modifier.weight(1f), fontSize = 26.sp, fontWeight = FontWeight.Bold)
            FilledTonalButton(
                { vm.show(Panel.ASK) },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Icon(DayIcons.EditCalendar, null, Modifier.size(19.dp))
                Spacer(Modifier.width(6.dp))
                Text("临时调整")
            }
        }
        Segments(listOf("今天", "明天"), if (vm.preview) 1 else 0) { vm.preview = it == 1 }
        val summary = if (plan.workMinutes == 0) "没有工作安排" else "净工作 ${plan.workMinutes.duration()}"
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    plan.date.format(DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA)),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
                Label(
                    summary +
                        if (plan.restMinutes > 0) "  ·  短休 ${plan.restMinutes.duration()}" else ""
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = { vm.show(Panel.CALENDAR) }) {
                    Text(plan.dayLabel.ifBlank { "休假与加班" })
                }
                Label(record.decision, modifier = Modifier.widthIn(max = 120.dp))
            }
        }
        val awake = plan.blocks.filter { it.kind != Kind.SLEEP }
        Row(
            Modifier.fillMaxWidth().height(7.dp).clip(CircleShape).semantics {
                contentDescription = "当天各时段的时间占比"
            },
            horizontalArrangement = Arrangement.spacedBy(.8.dp),
        ) {
            for (slice in awake) {
                val color =
                    if (slice.kind == Kind.FREE) palette.outlineVariant else slice.kind.accent()
                Box(
                    Modifier.weight(slice.length.toFloat())
                        .fillMaxHeight()
                        .background(color.copy(alpha = if (slice.covers(now)) 1f else .62f))
                )
            }
        }
        if ((plan.observations + plan.conflicts).isNotEmpty())
            Label((plan.conflicts + plan.observations).joinToString("\n"))
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 18.dp),
        ) {
            itemsIndexed(plan.blocks) { i, item ->
                val active = current == i
                val past = now >= item.end
                val fg =
                    if (active) palette.onPrimary
                    else if (past) palette.onSurfaceVariant else palette.onSurface
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min).clickable {
                        vm.detail = item
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        item.start.clock(),
                        Modifier.width(55.dp),
                        fontSize = 14.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        color = if (active) palette.primary else fg,
                    )
                    Box(
                        Modifier.width(16.dp).fillMaxHeight(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.width(2.dp).fillMaxHeight().background(palette.outlineVariant))
                        Box(
                            Modifier.size(if (active) 14.dp else 10.dp)
                                .background(
                                    if (active) palette.primary else palette.outlineVariant,
                                    CircleShape,
                                )
                                .border(2.dp, palette.background, CircleShape)
                        )
                    }
                    Row(
                        Modifier.weight(1f)
                            .padding(start = 8.dp, top = 4.dp, bottom = 4.dp)
                            .background(
                                if (active) palette.primary
                                else if (past) Color.Transparent else palette.surface,
                                RoundedCornerShape(16.dp),
                            )
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            item.kind.icon(),
                            null,
                            Modifier.size(21.dp),
                            tint = if (past || active) fg else item.kind.accent(),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.title,
                                color = fg,
                                fontSize = 16.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Label(
                                if (active) "进行中 · 还剩 " + (item.end - now).duration()
                                else item.length.duration(),
                                color = if (active) fg else palette.onSurfaceVariant,
                            )
                            vm.board
                                ?.takeIf { it.plan == plan }
                                ?.actions(item)
                                ?.forEach { advice ->
                                    Label(advice.title, color = if (active) fg else palette.primary)
                                }
                        }
                        if (plan.date == d.today.plan.date && d.responses[item.id] == Response.DONE)
                            Icon(Icons.Rounded.CheckCircle, "已完成", tint = palette.primary)
                        else if (item.fixed)
                            Icon(
                                DayIcons.LockClock,
                                "固定",
                                Modifier.size(16.dp),
                                tint = if (active) fg.copy(.75f) else palette.onSurfaceVariant,
                            )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Detail(block: Block, vm: Assistant, activity: MainActivity) {
    ModalBottomSheet(
        onDismissRequest = { vm.detail = null },
        containerColor = palette.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KindGlyph(block.kind)
                Column {
                    Text(block.title, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    Label("${block.range} · ${block.length.duration()}")
                }
            }
            Text(block.note, lineHeight = 24.sp)
            val advice =
                vm.board
                    ?.takeIf { b -> b.plan.blocks.any { it === block } }
                    ?.actions(block)
                    .orEmpty()
            advice.forEach { tip ->
                Text(tip.title, color = palette.primary, fontWeight = FontWeight.SemiBold)
                Label(tip.reason)
            }
            if (block.kind == Kind.INBOX) {
                WideButton("查看消息应用") {
                    vm.detail = null
                    activity.privateAction(Panel.OPEN)
                }
            }
            HorizontalDivider(color = palette.outlineVariant)
            SectionTitle("为什么这样安排")
            Text(block.why, lineHeight = 23.sp, fontSize = 15.sp)
            val d = vm.data
            if (block.kind == Kind.PAUSE || block.kind == Kind.MOVE) {
                if (d != null && d.today.plan.blocks.any { it === block }) {
                    val context =
                        when {
                            d.today.changes.energy != Energy.AUTO ->
                                "今天的手动修正为“${d.today.changes.energy.label}”。"
                            d.insight.signals.isNotEmpty() -> d.insight.description + "。"
                            d.insight.laterBreaks >= 3 ->
                                "过去两周，你有 ${d.insight.laterBreaks} 次短休延后记录。"
                            else -> "参考了你设置的可用时段。"
                        }
                    Label(context + "间隔和具体时刻属于排程选择。")
                }
            }
            (block.evidence + advice.map { it.evidence })
                .distinct()
                .mapNotNull { vm.app.knowledge.cards[it] }
                .forEach { card ->
                    Column(
                        Modifier.fillMaxWidth()
                            .background(palette.background, RoundedCornerShape(17.dp))
                            .padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(card.claim, fontSize = 15.sp, lineHeight = 22.sp)
                        Label(card.limit)
                        TextButton(
                            onClick = {
                                activity.open(Intent(Intent.ACTION_VIEW, Uri.parse(card.url)))
                            },
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text(
                                card.source + " · " + card.section,
                                modifier = Modifier.weight(1f, false),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                DayIcons.OpenInNew,
                                null,
                                Modifier.padding(start = 5.dp).size(16.dp),
                            )
                        }
                    }
                }
            WideButton("知道了") { vm.detail = null }
        }
    }
}
