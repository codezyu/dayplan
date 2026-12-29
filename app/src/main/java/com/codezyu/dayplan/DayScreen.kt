package com.codezyu.dayplan

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

private val shortDay = DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.SIMPLIFIED_CHINESE)

@Composable
fun DayScreen(vm: Assistant, activity: MainActivity) {
    val d = vm.data
    LaunchedEffect(d, vm.sourceRevision, vm.now, vm.outdoorRevision, vm.ai.review?.id) {
        if (d != null) vm.measure(d, vm.sourceRevision) else vm.board = null
    }
    val snacks = remember { SnackbarHostState() }
    LaunchedEffect(vm.toast) {
        val message = vm.toast ?: return@LaunchedEffect
        snacks.showSnackbar(message)
        vm.toast = null
    }
    BackHandler(vm.panel != null || vm.tab != 0) {
        if (vm.panel != null) vm.show(null) else vm.tab = 0
    }
    Scaffold(
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(snacks) },
        bottomBar = {
            if (d != null && vm.panel == null) {
                NavigationBar(
                    containerColor = palette.surface,
                    tonalElevation = 0.dp,
                    modifier = Modifier.navigationBarsPadding().height(68.dp),
                    windowInsets = WindowInsets(0, 0, 0, 0),
                ) {
                    val tabs =
                        listOf(
                            "此刻" to DayIcons.WbTwilight,
                            "日程" to DayIcons.ViewTimeline,
                            "状态" to DayIcons.Vitality,
                            "档案" to DayIcons.PersonOutline,
                        )
                    tabs.forEachIndexed { i, pair ->
                        NavigationBarItem(
                            selected = vm.tab == i,
                            onClick = {
                                vm.tab = i
                                vm.preview = false
                                if (i == 2) vm.refreshSources()
                            },
                            label = { Text(pair.first) },
                            icon = { Icon(pair.second, null) },
                            colors =
                                NavigationBarItemDefaults.colors(
                                    indicatorColor = palette.primaryContainer,
                                    selectedIconColor = palette.primary,
                                    unselectedIconColor = palette.onSurfaceVariant,
                                    unselectedTextColor = palette.onSurfaceVariant,
                                    selectedTextColor = palette.primary,
                                ),
                        )
                    }
                }
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 620.dp).fillMaxSize()) {
                when {
                    !vm.ready ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Logo() }
                    d == null -> Setup(vm, activity, null)
                    vm.panel != null -> key(vm.panel) { Panels(vm, activity, d) }
                    vm.tab == 0 -> Home(vm, d)
                    vm.tab == 1 -> Timeline(vm, d)
                    vm.tab == 2 -> StatusScreen(vm, d)
                    else -> Archive(vm, d, activity)
                }
            }
        }
    }
    vm.detail?.let { Detail(it, vm, activity) }
}

@Composable
private fun NowPanel(vm: Assistant, d: Dashboard, block: Block, next: Block, minute: Int) {
    val remaining = (block.end - minute).coerceAtLeast(1)
    val fraction = ((minute - block.start).toFloat() / block.length).coerceIn(0f, 1f)
    val hasAction = !block.fixed && block.kind != Kind.FREE
    val shape = RoundedCornerShape(26.dp)
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(palette.surface)
            .border(1.dp, palette.outlineVariant.copy(.5f), shape)
    ) {
        Box(
            Modifier.fillMaxWidth()
                .clip(shape)
                .background(Color(0xFF3442AF))
                .clickable(onClickLabel = "查看安排依据") { vm.detail = block }
                .testTag("current-card")
        ) {
            Sky(vm.now.hour, Modifier.matchParentSize())
            Column(
                Modifier.fillMaxWidth()
                    .padding(start = 21.dp, end = 21.dp, top = 19.dp, bottom = 21.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.background(Color.White.copy(.15f), CircleShape)
                            .padding(horizontal = 11.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(6.dp).background(Color(0xFFFFD28C), CircleShape))
                        Spacer(Modifier.width(7.dp))
                        Text(
                            "现在  ${minute.clock()}",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Icon(
                        Icons.Rounded.Info,
                        "查看安排依据",
                        tint = Color.White,
                        modifier = Modifier.size(21.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    block.title,
                    Modifier.fillMaxWidth(.68f),
                    color = Color.White,
                    fontSize = 32.sp,
                    lineHeight = 40.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val hint =
                    when (block.kind) {
                        Kind.WORK ->
                            if (next.kind == Kind.PAUSE) "这段结束后，休息 ${next.length.duration()}。"
                            else "按计划推进手头的工作。"
                        Kind.FREE -> "留一段时间给自己。"
                        Kind.SLEEP -> "休息时间，消息提醒已暂停。"
                        else -> block.note
                    }
                Text(
                    vm.ai.review
                        ?.takeIf {
                            it.day == d.today.plan.date &&
                                minute >= it.minute + it.result.remindInMinutes
                        }
                        ?.result
                        ?.action
                        ?.label
                        ?: vm.board
                            ?.takeIf { it.plan == d.today.plan }
                            ?.actions(block)
                            ?.joinToString("，") { it.title }
                            ?.takeIf { it.isNotBlank() }
                        ?: hint,
                    Modifier.fillMaxWidth(.67f).padding(top = 5.dp),
                    fontSize = 14.sp,
                    lineHeight = 22.sp,
                    color = Color.White.copy(.94f),
                )
                Spacer(Modifier.height(32.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "还剩 ${remaining.duration()}",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${block.end.clock()} 结束", fontSize = 13.sp, color = Color.White.copy(.9f))
                }
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.fillMaxWidth()
                        .height(5.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(.22f))
                ) {
                    Box(
                        Modifier.fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .background(Color(0xFFFFD491), CircleShape)
                    )
                }
            }
        }
        if (hasAction) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                fun act(response: Response) {
                    vm.run { vm.app.engine.respond(d.today.plan.date, block.id, response) }
                }
                Button(
                    { act(Response.DONE) },
                    Modifier.weight(1f),
                    enabled = !vm.busy,
                    shape = RoundedCornerShape(13.dp),
                    contentPadding = PaddingValues(9.dp),
                ) {
                    Text("完成")
                }
                FilledTonalButton(
                    { act(Response.LATER) },
                    Modifier.weight(1.45f),
                    enabled = !vm.busy,
                    shape = RoundedCornerShape(13.dp),
                    contentPadding = PaddingValues(9.dp),
                ) {
                    Text("延后 10 分钟")
                }
                TextButton({ act(Response.SKIP) }, Modifier.weight(.85f), enabled = !vm.busy) {
                    Text("跳过")
                }
            }
        }
        if (block.kind == Kind.INBOX)
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                WideButton("打开消息应用") { vm.show(Panel.OPEN) }
            }
        Row(
            Modifier.fillMaxWidth()
                .clickable {
                    vm.tab = 1
                    vm.preview = next === d.calendarTomorrow.plan.blocks.first()
                }
                .padding(horizontal = 17.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            KindGlyph(next.kind)
            Column(Modifier.weight(1f)) {
                Label("接下来")
                Text(
                    next.title,
                    fontSize = 17.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(next.start.clock(), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Label(next.length.duration())
            }
            Icon(
                DayIcons.ChevronRight,
                null,
                tint = palette.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
fun Home(vm: Assistant, d: Dashboard) {
    val plan = d.today.plan
    val offset = vm.now.offsetFrom(plan.date)
    val block = plan.current(offset) ?: plan.blocks.first()
    val next = plan.next(offset) ?: d.tomorrow.plan.blocks.first()
    val calendar = d.calendarToday
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 15.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Logo()
            Spacer(Modifier.weight(1f))
            Text(
                vm.now.format(shortDay),
                color = palette.onSurfaceVariant,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        NowPanel(vm, d, block, next, offset)
        val measured = vm.board?.takeIf { it.plan == plan }
        val upcoming =
            measured
                ?.nextAction
                ?.takeIf { it.at >= offset }
                ?.let { Advice("", it.at, it.text, "", "") }
                ?: measured?.advice?.firstOrNull()?.takeIf {
                    it.id != block.id && it.at >= offset && vm.ai.review == null && !vm.ai.pending
                }
        upcoming?.let { tip ->
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surface)
                    .clickable { vm.tab = 2 }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(DayIcons.Vitality, null, Modifier.size(19.dp), tint = palette.primary)
                Text(
                    tip.at.clock(),
                    fontSize = 14.sp,
                    color = palette.primary,
                    fontWeight = FontWeight.Bold,
                )
                Text(tip.title, Modifier.weight(1f), fontSize = 14.sp)
                Icon(
                    DayIcons.ChevronRight,
                    null,
                    Modifier.size(15.dp),
                    tint = palette.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { vm.show(Panel.CHECKIN) },
                modifier = Modifier.weight(1f).heightIn(min = 54.dp),
                shape = RoundedCornerShape(17.dp),
            ) {
                Icon(DayIcons.Vitality, null, Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
                Text("记一下", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            FilledTonalButton(
                onClick = { vm.show(Panel.ASK) },
                modifier = Modifier.weight(1f).heightIn(min = 54.dp),
                shape = RoundedCornerShape(17.dp),
            ) {
                Icon(DayIcons.EditCalendar, null, Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
                Text("临时调整", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (vm.board?.journal?.urgent == true) UrgentHint()
        if (vm.ai.pending) LinearProgressIndicator(Modifier.fillMaxWidth())
        vm.ai.message?.let { Label(it) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("今日状态") { Label(calendar.plan.pace.label + "节奏 · " + calendar.decision) }
            Tile {
                StateSummary(vm, d)
                if (d.profile.activeKcalGoal != null && measured != null) {
                    val advice = vm.ai.review?.takeIf { it.day == calendar.plan.date }?.result
                    val workout = advice?.afterWork
                    val message =
                        if (workout != null)
                            workout.description?.let { "${workout.start?.clock()} $it" }
                                ?: advice.finding("EXERCISE")?.suggestion
                        else null
                    Item(
                        "活动消耗",
                        message
                            ?: ActivityProgress(d.profile.activeKcalGoal, measured.activeKcal)
                                .summary,
                        DayIcons.DirectionsWalk,
                        "查看",
                        onClick = { vm.tab = 2 },
                    )
                }
                val day = d.insight.today
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { vm.show(Panel.BAND) }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    if (day == null) {
                        Icon(DayIcons.Watch, null, Modifier.size(21.dp), tint = palette.primary)
                        Text("华为手环", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        Label("连接或迁移记录")
                    } else {
                        Icon(DayIcons.Bedtime, null, Modifier.size(20.dp), tint = palette.primary)
                        Text(
                            day.sleepMinutes?.let { it.duration() } ?: "暂无时长",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1.2f),
                        )
                        Icon(
                            DayIcons.DirectionsWalk,
                            null,
                            Modifier.size(20.dp),
                            tint = palette.primary,
                        )
                        Text(
                            day.steps?.let { "$it 步" } ?: "暂无步数",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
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
        (plan.conflicts + plan.observations).forEach { Label(it) }
        if (d.profile.privateApps.isNotEmpty()) {
            Tile {
                Item("管理私人应用", icon = DayIcons.DoNotDisturbOn, onClick = { vm.show(Panel.STOP) })
            }
        }
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun StateSummary(vm: Assistant, d: Dashboard) {
    val record = d.calendarToday
    val energy = record.changes.energy
    val auto = energy == Energy.AUTO
    val analysis = vm.ai.review?.takeIf { it.day == record.plan.date }?.result
    val mind = analysis?.finding("MIND")
    val previousMind =
        vm.ai.latest["MIND"]?.takeIf { it.day == record.plan.date && vm.ai.settings.enabled }
    val sleep = d.insight.today?.sleepMinutes?.let { "主睡眠 ${it.duration()}" }
    var adjusting by remember(record.plan.date) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                when {
                    vm.board?.journal?.urgent == true -> "请优先留意当前不适"
                    !auto -> "今日修正 · ${energy.label}"
                    mind != null -> "精神 · ${mind.label}"
                    previousMind != null -> "精神 · ${previousMind.finding.label}"
                    else -> vm.board?.journal?.alertness()?.change?.label ?: "今日记录"
                },
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.primary,
            )
            Label(
                if (mind == null && previousMind != null)
                    listOfNotNull(sleep, "上次判断 ${previousMind.minute.clock()}").joinToString(" · ")
                else if (analysis != null)
                    listOfNotNull(
                            sleep,
                            mind?.suggestion?.ifBlank { null } ?: analysis.action.label,
                        )
                        .joinToString(" · ")
                else
                    listOfNotNull(
                            sleep,
                            vm.ai.message
                                ?: if (!vm.ai.settings.enabled) "档案 → OpenCode Go 可开启分析和提醒"
                                else vm.board?.steps?.let { "今日 $it 步" } ?: "点开状态查看今天的记录",
                        )
                        .joinToString(" · ")
            )
        }
        TextButton(onClick = { adjusting = !adjusting }) { Text(if (adjusting) "收起" else "修正") }
    }
    if (adjusting) {
        Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Segments(Energy.entries.map { it.label }, energy.ordinal) {
                val selected = Energy.entries[it]
                vm.run(onSaved = { adjusting = false }) {
                    vm.app.engine.change(
                        Edit(record.plan.date, record.changes.copy(energy = selected), "今日节奏已更新")
                    )
                }
            }
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = palette.outlineVariant)
}
