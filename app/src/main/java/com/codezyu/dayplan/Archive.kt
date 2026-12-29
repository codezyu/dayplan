package com.codezyu.dayplan

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun Archive(vm: Assistant, d: Dashboard, activity: MainActivity) {
    val p = d.profile
    LaunchedEffect(Unit) {
        vm.notifications = vm.app.alarms.available()
        vm.precise = vm.app.alarms.precise()
    }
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
            Item("生活偏好", "饮水、活动消耗目标与个人计划", DayIcons.Tune, onClick = { vm.show(Panel.RULES) })
            Item(
                "应用管理",
                "${p.privateApps.size} 个私人应用 · ${p.officeApps.size} 个办公应用",
                DayIcons.GridView,
                onClick = { vm.show(Panel.APPS) },
            )
        }
        SectionTitle("数据与排程")
        Tile {
            Item("华为手环", d.band.label, DayIcons.Watch, onClick = { vm.show(Panel.BAND) })
            Item(
                "OpenCode Go",
                if (vm.ai.settings.enabled && d.hasKey) "综合分析 · 系统提示词" else "系统提示词、密钥与分析范围",
                DayIcons.AutoAwesome,
                onClick = { vm.show(Panel.AI) },
            )
            Item("近期记录", "最近两周的休息与调整", DayIcons.History, onClick = { vm.show(Panel.HISTORY) })
        }
        SectionTitle("提醒")
        Tile {
            RowSwitch("日程与状态提醒", p.reminders, "按日程和身体需要提醒，睡眠与午休期间保持安静") {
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
                val wrist by vm.app.wrist.state.collectAsStateWithLifecycle()
                val forwarding by vm.app.wrist.connection.state.collectAsStateWithLifecycle()
                Item(
                    "手环转发",
                    if (wrist.address == null) "连接手环或从旧 Band 迁移"
                    else "日序提醒 · " + forwarding.localStatus,
                    DayIcons.Watch,
                    onClick = { vm.show(Panel.BAND) },
                )
                Item(
                    "发送测试提醒",
                    "只发一条无健康内容的手机通知，不改变日程或饮水计时。",
                    end = "测试",
                    onClick = {
                        vm.notifications = vm.app.alarms.available()
                        if (vm.app.alarms.test())
                            vm.say(
                                if (forwarding.localReminders && forwarding.forwarding)
                                    "已发出测试提醒，请查看手环"
                                else "已发送手机通知，手环提醒未连接"
                            )
                        else vm.say("日序或日程提醒的系统通知未开启")
                    },
                )
            }
        }
        if (p.reminders && android.os.Build.MANUFACTURER.equals("xiaomi", true))
            Label("小米手机请为日序开启自启动、将省电策略设为无限制，并在手机管家锁定任务。强行停止会取消提醒。")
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
        Panel.CHECKIN -> CheckInScreen(vm, d)
        Panel.HISTORY -> History(vm, d)
        Panel.UPDATE -> UpdateScreen(vm, activity)
        Panel.CALENDAR -> CalendarScreen(vm, d)
        Panel.SOURCES -> SourcesScreen(vm, d, activity)
        Panel.CLEAR ->
            PanelPage("清除本机数据", vm) {
                Text("会删除本机作息、偏好、日程、反馈、体感、饮食记录、分析、音乐时长、提示词及已保存的密钥。保留手环配对、健康记录、本地表盘和系统健康平台数据。")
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

internal fun Long.asClock() =
    Instant.ofEpochMilli(this)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("MM/dd HH:mm"))

@Composable
fun BandScreen(vm: Assistant, d: Dashboard, activity: MainActivity) {
    val day = d.insight.today
    val local = d.band.local
    PanelPage("华为手环", vm) {
        WristControls(vm, activity)
        Tile {
            Item(
                d.band.label,
                day?.lastSync?.let { "手环上次同步 " + it.asClock() } ?: "暂无手环同步时间",
                DayIcons.Watch,
            )
        }
        if (local != null) {
            Tile {
                Item(
                    "本机分时记录",
                    local.readAtMs?.let { "更新于 " + it.asClock() } ?: "等待同步",
                    end = "${local.count} 条",
                )
                Item("上次活动检查", end = local.activityCheckMs?.asClock() ?: "暂无时间")
            }
            Label("手环同步后直接使用日序本机记录。实际采样时刻和同步时刻分别显示。")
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
            SectionTitle("睡眠和个人参照")
            vm.ai.review
                ?.takeIf { it.day == day.date }
                ?.result
                ?.finding("SLEEP")
                ?.let { Label(it.label + " · " + it.reason) }
            Label(
                info.baselineMinutes?.let {
                    "此前 ${info.sleepWindowDays} 天有 ${info.baselineCount} 晚有效记录，主睡眠中位数为 ${it.duration()}。"
                } ?: "此前 7 天有效记录不足 3 晚，暂不比较睡眠变化。"
            )
            Label(
                "分项对比前 28 天，满 7 个有效日后建立个人参照。资料不足时，近 7 天满 3 个有效日可初步比较。样本不足仍可使用本次睡眠记录。近期比较由本机计算，作息调整以 AI 综合分析为准。"
            )
        }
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
        ReviewHistory(vm, vm.now.toLocalDate())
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
