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
        if (vm.panel != null) vm.closePanel() else vm.tab = 0
    }
    Scaffold(
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(snacks) },
        bottomBar = {
            if (d != null && vm.panel == null) {
                Column {
                    TimerBar(vm, d)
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
                                onClick = { vm.selectTab(i) },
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
                    vm.tab == 0 -> Home(vm, d, activity)
                    vm.tab == 1 -> Timeline(vm, d)
                    vm.tab == 2 -> StatusScreen(vm, d)
                    else -> Archive(vm, d, activity)
                }
            }
        }
    }
    vm.detail?.let { Detail(it, vm, activity) }
    if (d != null) vm.drinkPrompt?.let { FirstDrinkDialog(vm, it) }
}

@Composable
private fun NowPanel(
    vm: Assistant,
    d: Dashboard,
    block: Block,
    next: Block,
    minute: Int,
    activity: MainActivity,
) {
    val remaining = (block.end - minute).coerceAtLeast(1)
    val fraction = ((minute - block.start).toFloat() / block.length).coerceIn(0f, 1f)
    val hasAction = !block.fixed && block.kind != Kind.FREE
    val primaryStep =
        vm.board
            ?.takeIf { it.plan == d.today.plan }
            ?.let { vm.ai.activeReview(it, minute) }
            ?.steps()
            ?.firstOrNull {
                it.domain == "MAIN" && it.at <= minute && d.responses[it.key] != Response.DONE
            }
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
                    primaryStep?.text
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
        if (primaryStep != null && primaryStep.kind != ActionKind.WATER)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Label("当前建议", Modifier.weight(1f))
                StepButton(vm, d, primaryStep)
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
        if (block.kind == Kind.INBOX && d.profile.privateApps.isNotEmpty())
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                WideButton("打开消息应用") { activity.privateAction(Panel.OPEN) }
            }
        val action =
            vm.board
                ?.takeIf { it.plan == d.today.plan }
                ?.nextAction
                ?.takeIf { it.at in (minute + 1) until next.start }
        Row(
            Modifier.fillMaxWidth()
                .clickable {
                    if (action != null) vm.selectTab(2)
                    else {
                        vm.selectTab(1)
                        vm.preview = next === d.calendarTomorrow.plan.blocks.first()
                    }
                }
                .padding(horizontal = 17.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (action == null) KindGlyph(next.kind) else Glyph(DayIcons.Vitality)
            Column(Modifier.weight(1f)) {
                Label(if (action == null) "接下来" else "下一条提醒")
                Text(
                    action?.text ?: next.title,
                    fontSize = 17.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    (action?.at ?: next.start).clock(),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (action == null) Label(next.length.duration())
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
fun Home(vm: Assistant, d: Dashboard, activity: MainActivity) {
    val plan = d.today.plan
    val offset = vm.now.offsetFrom(plan.date)
    val block = plan.current(offset) ?: plan.blocks.first()
    val next = plan.next(offset) ?: d.tomorrow.plan.blocks.first()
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
            QuickHelp(vm)
            Text(
                vm.now.format(shortDay),
                color = palette.onSurfaceVariant,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        NowPanel(vm, d, block, next, offset, activity)
        EntryTile(vm)
        if (vm.board?.journal?.urgent == true) UrgentHint()
        TodaySummary(vm, d)
        plan.conflicts.firstOrNull()?.let { Label(it) }
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun TodaySummary(vm: Assistant, d: Dashboard) {
    val day = d.calendarToday.plan.date
    val correction = d.calendarToday.changes.energy
    val mind =
        vm.board
            ?.takeIf { it.plan.date == day }
            ?.let { vm.ai.activeReview(it, vm.now.offsetFrom(day)) }
            ?.result
            ?.finding("MIND")
    val summary =
        when {
            correction != Energy.AUTO -> correction.label
            mind != null -> mind.label
            else ->
                vm.board?.journal?.alertness()?.change?.label
                    ?: vm.board?.steps?.let { "$it 步" }
                    ?: d.insight.today?.sleepMinutes?.let { "睡眠 ${it.duration()}" }
                    ?: "查看详情"
        }
    Tile {
        Row(
            Modifier.fillMaxWidth()
                .clickable { vm.selectTab(2) }
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Glyph(DayIcons.Vitality)
            Text("今日状态", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(
                summary,
                Modifier.weight(1f),
                color = palette.onSurfaceVariant,
                fontSize = 14.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(DayIcons.ChevronRight, null, Modifier.size(18.dp), tint = palette.onSurfaceVariant)
        }
    }
}
