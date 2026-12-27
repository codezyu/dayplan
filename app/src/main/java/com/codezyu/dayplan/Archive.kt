package com.codezyu.dayplan

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun Archive(vm: Assistant, d: Dashboard, activity: MainActivity) {
    val p = d.profile
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("档案", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 26.sp)
            FilledTonalButton(
                onClick = {
                    vm.show(Panel.UPDATE)
                    vm.updates.check()
                },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Icon(
                    androidx.compose.material.icons.Icons.Rounded.Refresh,
                    null,
                    Modifier.size(19.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("检查更新")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            QuickStat(Modifier.weight(1f), Kind.START, "起床", p.wake.clock()) {
                vm.show(Panel.PROFILE)
            }
            QuickStat(Modifier.weight(1f), Kind.SLEEP, "就寝", p.bed.clock()) {
                vm.show(Panel.PROFILE)
            }
        }
        Tile {
            Item(
                "固定作息",
                "${p.office.clock()} – ${p.leave.clock()}  ·  单程 ${p.commute} 分钟",
                DayIcons.Schedule,
                onClick = { vm.show(Panel.PROFILE) },
            )
            Item(
                "休假与加班",
                d.calendarToday.plan.dayLabel + " · 按日期调整",
                DayIcons.EditCalendar,
                onClick = { vm.show(Panel.CALENDAR) },
            )
            Item("生活偏好", "短休、饮水、活动与个人计划", DayIcons.Tune, onClick = { vm.show(Panel.RULES) })
            Item(
                "应用管理",
                "${p.privateApps.size} 个私人应用 · ${p.officeApps.size} 个办公应用",
                DayIcons.GridView,
                onClick = { vm.show(Panel.APPS) },
            )
        }
        SectionTitle("数据与排程")
        Tile {
            Item("Band", d.band.access.label, DayIcons.Watch, onClick = { vm.show(Panel.BAND) })
            Item(
                "OpenCode Go",
                if (d.hasKey) "已配置 · " + d.today.decision else "未配置，使用本地排程",
                DayIcons.AutoAwesome,
                onClick = { vm.show(Panel.AI) },
            )
            Item("近期记录", "最近两周的休息与调整", DayIcons.History, onClick = { vm.show(Panel.HISTORY) })
        }
        SectionTitle("提醒")
        Tile {
            RowSwitch("日程提醒", p.reminders, "仅在需要时通知，不监控屏幕") {
                vm.run(onSaved = { if (it && !vm.notifications) activity.askNotices(true) }) {
                    vm.app.engine.setProfile(p.copy(reminders = it))
                }
            }
            if (p.reminders) {
                Item(
                    "系统通知",
                    end = if (vm.notifications) "已允许" else "未开启",
                    onClick = { activity.askNotices() },
                )
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    Item(
                        "准时提醒",
                        if (vm.precise) "已允许精确闹钟" else "系统省电可能让提醒推迟",
                        end = if (vm.precise) "" else "去开启",
                        onClick = {
                            activity.open(
                                Intent(
                                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    Uri.parse("package:${activity.packageName}"),
                                )
                            )
                        },
                    )
                }
            }
        }
        Label("本地排程会结合你的设置和明确反馈。健康建议只用于生活安排，具体时刻可调整。")
        TextButton(onClick = { vm.show(Panel.CLEAR) }) { Text("清除本机档案和记录", color = palette.error) }
    }
}

@Composable
fun Panels(vm: Assistant, activity: MainActivity, d: Dashboard) {
    when (vm.panel) {
        Panel.PROFILE -> Setup(vm, activity, d.profile)
        Panel.RULES -> Preferences(vm, d)
        Panel.ASK -> ChangeTime(vm, d)
        Panel.APPS,
        Panel.STOP,
        Panel.OPEN -> Apps(vm, activity, d)
        Panel.BAND -> BandScreen(vm, d, activity)
        Panel.AI -> GoScreen(vm, d)
        Panel.HISTORY -> History(vm, d)
        Panel.UPDATE -> UpdateScreen(vm, activity)
        Panel.CALENDAR -> CalendarScreen(vm, d)
        Panel.SOURCES -> SourcesScreen(vm, d, activity)
        Panel.CLEAR ->
            PanelPage("清除本机数据", vm) {
                Text("会删除本机作息、偏好、日程、反馈、饮食记录、音乐时长及已保存的密钥，并解除 Band 授权。Band 和系统健康平台的原始记录不受影响。")
                WideButton("保留数据") { vm.show(null) }
                TextButton(
                    onClick = {
                        vm.run(
                            onSaved = {
                                vm.tab = 0
                                vm.preview = false
                            }
                        ) {
                            vm.app.engine.clear()
                            Outcome()
                        }
                    }
                ) {
                    Text("确认清除", color = palette.error)
                }
            }
        else -> Unit
    }
}

private fun Long.asClock() =
    Instant.ofEpochMilli(this)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("MM/dd HH:mm"))

@Composable
fun BandScreen(vm: Assistant, d: Dashboard, activity: MainActivity) {
    val day = d.insight.today
    PanelPage("Band 健康摘要", vm) {
        Tile {
            Item(
                d.band.access.label,
                day?.lastSync?.let { "上次同步 " + it.asClock() } ?: "仅查询已同步数据",
                DayIcons.Watch,
            )
        }
        if (day != null) {
            SectionTitle("按起床日期归档 · ${day.date}")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                QuickStat(
                    Modifier.weight(1f),
                    Kind.SLEEP,
                    "睡眠时长",
                    day.sleepMinutes?.duration() ?: "暂无分期",
                )
                QuickStat(
                    Modifier.weight(1f),
                    Kind.MOVE,
                    "当日步数",
                    day.steps?.let { "$it 步" } ?: "未记录",
                )
            }
            Tile {
                Item(
                    "睡眠区间",
                    if (day.sleepStart != null && day.sleepEnd != null)
                        day.sleepStart.asClock() + " – " + day.sleepEnd.asClock()
                    else "暂无记录",
                )

                Item("深睡", end = day.deepMinutes?.duration() ?: "未记录")
                Item("浅睡", end = day.lightMinutes?.duration() ?: "未记录")
                Item("快速眼动（REM）", end = day.remMinutes?.duration() ?: "未记录")
                Item("清醒", end = day.awakeMinutes?.duration() ?: "未记录")
                Item("午睡", end = day.napMinutes?.duration() ?: "未记录")
            }
            SectionTitle("心率与活动")
            Tile {
                if (day.timedAccess) {
                    Item(
                        "最近一次心率",
                        day.latestHrMs?.asClock() ?: "暂无采样时间",
                        end = day.latestHr?.let { "$it 次/分" } ?: "未记录",
                    )
                    Item("最近有步数", end = day.lastStepMs?.asClock() ?: "未记录")
                    Item("活动采样", end = day.activitySampleMs?.asClock() ?: "未记录")
                }
                Item("静息心率", end = day.restingHr?.let { "$it 次/分" } ?: "未记录")
                Item("睡眠平均心率", end = day.nightHr?.let { "$it 次/分" } ?: "未记录")
                Item("平均压力", end = day.stress?.toString() ?: "未记录")
                Item("心率变异性（HRV）", end = day.hrv?.let { "$it 毫秒" } ?: "未记录")
                Item("平均血氧", end = day.spo2?.let { "$it%" } ?: "未记录")
                Item("活动时间", end = day.activeMinutes?.duration() ?: "设备未提供")
                Item("活动消耗", end = day.energyKcal?.let { "$it 千卡" } ?: "未记录")
            }
            val info = d.insight
            SectionTitle("自动估计 · ${info.status.title}")
            Label(info.description)
            Label(
                info.baselineMinutes?.let {
                    "此前 7 天有 ${info.baselineCount} 晚有效记录，主睡眠中位数为 ${it.duration()}。"
                } ?: "此前 7 天有效记录不足 3 晚，暂不比较睡眠变化。"
            )
            Label("分项对比过去 7 天，每项至少需 3 天有效记录。睡眠不足或多类数据变化时建议放慢节奏。血氧只展示。估计用于安排时间，不代表医学结论。")
        }
        Label("由 Band 提供已同步的每日摘要，可从任一应用撤销授权。首次使用请将 Band 更新至支持统一摘要的版本。")
        if (d.band.access == BandAccess.CONNECTED || d.band.access == BandAccess.UNAVAILABLE) {
            if (day?.timedAccess == false) {
                Label("当前可读每日摘要。Band 1.0.6 起可再确认一次，读取最近一次心率及其采样时间、最近有步数的时间和活动采样时间。")
                WideButton("授权带时间的摘要") { activity.askBand() }
            }
            WideButton("重新读取") { vm.load() }
            TextButton(
                onClick = {
                    vm.run {
                        vm.app.band.disconnect()
                        vm.app.engine.refresh(forceAI = true)
                        Outcome()
                    }
                }
            ) {
                Text("解除授权")
            }
        } else {
            WideButton(if (d.band.access == BandAccess.MISSING) "重新检测 Band" else "前往 Band 授权") {
                if (d.band.access == BandAccess.MISSING) vm.load() else activity.askBand()
            }
        }
    }
}

@Composable
fun GoScreen(vm: Assistant, d: Dashboard) {
    var key by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf(false) }
    fun update(value: String) {
        vm.run(onSaved = { key = "" }) {
            vm.app.store.saveKey(value)
            vm.app.engine.refresh(forceAI = true)
            Outcome(summary = if (value.isEmpty()) "已切回本地排程" else "已保存，正在选择计划")
        }
    }
    PanelPage("OpenCode Go", vm) {
        Tile { Item(d.today.decision, "Decision · ${GoDecision.MODEL}", DayIcons.AutoAwesome) }
        Text("开启后，日序会在可行计划中请 AI 选择节奏。固定时间和明确要求仍由本机保留。", lineHeight = 24.sp)
        Label("仅发送候选时间、状态标签、睡眠相对变化、反馈次数和相关知识。原话、应用名单和原始健康记录留在本机。模型服务的留存规则由服务商决定。")
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            label = { Text(if (d.hasKey) "更换 API Key" else "OpenCode Go API Key") },
        )
        WideButton("保存并启用", enabled = key.isNotBlank() && !vm.busy) { update(key) }
        if (d.hasKey) {
            OutlinedButton(
                onClick = {
                    vm.run(close = false) {
                        vm.app.engine.refresh(forceAI = true)
                        Outcome()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("重新选择今天的节奏")
            }
        }
        Tile {
            Item("查看当前请求预览", end = if (preview) "收起" else "展开", onClick = { preview = !preview })
        }
        if (preview) Label(d.prompt ?: "当前没有多套不同方案，不会发起请求。")
        if (d.hasKey)
            TextButton(onClick = { update("") }) { Text("删除密钥，改用本地排程", color = palette.error) }
    }
}

@Composable
fun History(vm: Assistant, d: Dashboard) {
    val date = d.today.plan.date
    var history by
        remember(date) { mutableStateOf(emptyList<Pair<LocalDate, Map<String, Response>>>()) }
    LaunchedEffect(date, d.responses) {
        history =
            withContext(Dispatchers.IO) {
                (0L..14L)
                    .map { date.minusDays(it) }
                    .map { it to vm.app.store.responses(it) }
                    .filter { it.second.isNotEmpty() }
            }
    }
    PanelPage("近期记录", vm) {
        SectionTitle("过去 14 天的短休习惯")
        Tile {
            Item("主动延后", end = "${d.insight.laterBreaks} 次")
            Item("确认完成", end = "${d.insight.completedBreaks} 次")
        }
        Label("无反馈的安排记为未知。近期多次主动延后短休时，会优先尝试更长的工作段。")
        if (history.isNotEmpty()) SectionTitle("每日反馈")
        history.forEach { (day, items) ->
            val values = items.values
            Tile {
                Item(
                    day.toString(),
                    "完成 ${values.count {it==Response.DONE}}  ·  延后 ${values.count {it==Response.LATER}}  ·  跳过 ${values.count {it==Response.SKIP}}",
                )
            }
        }
    }
}

@Composable
private fun QuickStat(
    modifier: Modifier,
    kind: Kind,
    label: String,
    value: String,
    click: (() -> Unit)? = null,
) {
    val tint = if (kind == Kind.START) Kind.BREAKFAST.accent() else kind.accent()
    Column(
        modifier
            .clip(RoundedCornerShape(19.dp))
            .background(lerp(palette.surface, tint, .085f))
            .then(if (click == null) Modifier else Modifier.clickable(onClick = click))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(kind.icon(), null, Modifier.size(18.dp), tint = tint)
            Label(label, color = tint)
        }
        Text(
            value,
            fontSize = if (value.length > 7) 17.sp else 23.sp,
            fontWeight = FontWeight.Bold,
            color = palette.onSurface,
        )
    }
}
