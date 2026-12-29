package com.codezyu.dayplan

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.codezyu.band.alerts.ConnectionState
import com.codezyu.band.ble.permitted

internal fun reminderRoute(enabled: Boolean, notifications: Boolean, relay: ConnectionState) =
    when {
        !enabled -> "日程与状态提醒已关闭"
        !notifications -> "手机通知未开启"
        !relay.localReminders -> "仅手机提醒"
        relay.noticeError.isNotEmpty() -> "手机提醒 · ${relay.noticeError}"
        !relay.forwarding -> "手机提醒 · 手环待连接"
        !relay.localBody -> "手机和手环 · 手环隐藏内容"
        else -> "手机和手环"
    }

internal data class UpcomingReminder(val at: Int, val title: String, val fromAi: Boolean)

/** Use the same eligible schedule and AI actions as the alarm, without re-running analysis. */
internal fun upcomingReminders(
    d: Dashboard,
    board: DailyBoard?,
    minute: Int,
): List<UpcomingReminder> {
    if (!d.profile.reminders) return emptyList()
    val live = board?.takeIf { it.plan == d.today.plan }
    val ai =
        live
            ?.pendingActions
            .orEmpty()
            .filter { it.at >= minute }
            .map { UpcomingReminder(it.at, it.text, true) }
    val schedule =
        d.today.plan
            .cues(d.profile, d.responses)
            .filter { it.at > minute && it.item?.mealName !in live?.journal?.mealNames.orEmpty() }
            .map { UpcomingReminder(it.at, it.title, false) }
    return (ai + schedule).distinctBy { it.at }.sortedBy { it.at }
}

@Composable
internal fun ReminderSummary(vm: Assistant, d: Dashboard, bodyOnly: Boolean = false) {
    val wrist by vm.app.wrist.state.collectAsStateWithLifecycle()
    val relay by vm.app.wrist.connection.state.collectAsStateWithLifecycle()
    val minute = vm.now.offsetFrom(d.today.plan.date)
    val next = upcomingReminders(d, vm.board, minute).firstOrNull { !bodyOnly || it.fromAi }
    val route = reminderRoute(d.profile.reminders, vm.notifications, relay)
    val needsWrist = wrist.needsControlAccess && wrist.address != null
    val review = vm.board?.reviewAt?.takeIf { it > minute }
    val title =
        when {
            needsWrist && !bodyOnly -> "手环控制受限"
            !d.profile.reminders || !vm.notifications -> route
            next != null -> "${next.at.clock()}  ${next.title}"
            review != null -> "${review.clock()}  自动复查"
            !vm.ai.settings.enabled || !d.hasKey -> "按身体状态安排提醒"
            else -> "暂无新的行动提醒"
        }
    val sub =
        when {
            needsWrist && !bodyOnly -> "检查闹钟、表盘和手环权限"
            !d.profile.reminders || !vm.notifications -> "点此设置手机和手环提醒"
            next != null -> (if (next.fromAi) "AI 行动" else "下次日程") + " · " + route
            review != null -> "复查后再决定是否提醒"
            !vm.ai.settings.enabled || !d.hasKey -> "设置 AI 综合分析"
            else -> route
        }
    Tile {
        Item(
            title,
            sub,
            if (needsWrist && !bodyOnly) DayIcons.Watch else DayIcons.Schedule,
            onClick = {
                vm.show(
                    when {
                        needsWrist && !bodyOnly -> Panel.BAND
                        d.profile.reminders &&
                            vm.notifications &&
                            next == null &&
                            review == null &&
                            (!vm.ai.settings.enabled || !d.hasKey) -> Panel.AI
                        else -> Panel.REMINDERS
                    }
                )
            },
        )
    }
}

@Composable
internal fun ReminderScreen(vm: Assistant, d: Dashboard, activity: MainActivity) {
    val p = d.profile
    val band = vm.app.wrist
    val wrist by band.state.collectAsStateWithLifecycle()
    val relay by band.connection.state.collectAsStateWithLifecycle()
    val paired = wrist.address != null
    val board = vm.board?.takeIf { it.plan == d.today.plan }
    val upcoming = upcomingReminders(d, board, vm.now.offsetFrom(d.today.plan.date))
    var showAll by rememberSaveable { mutableStateOf(false) }
    PanelPage("提醒设置", vm) {
        Tile {
            RowSwitch("日程与状态提醒", p.reminders, "按作息和 AI 安排提醒，午休和睡眠时保持安静") {
                vm.run(
                    close = false,
                    onSaved = { if (it && !vm.notifications) activity.askNotices(true) },
                ) {
                    vm.app.engine.setProfile(p.copy(reminders = it))
                }
            }
            if (p.reminders) {
                Item(
                    "手机通知",
                    end = if (vm.notifications) "已允许" else "去开启",
                    onClick = { activity.askNotices() },
                )
                if (paired) {
                    RowSwitch(
                        "日序提醒发到手环",
                        relay.localReminders,
                        if (relay.localReminders) relay.localStatus else "蓝牙直发，无需读取其他应用的通知",
                    ) {
                        band.connection.setLocalReminders(it)
                        if (it && !activity.permitted(false)) activity.connectWrist(true)
                    }
                    if (relay.localReminders) {
                        RowSwitch(
                            "显示行动内容",
                            relay.localBody,
                            "关闭后手环只显示应用名",
                            band.connection::setLocalBody,
                        )
                        if (wrist.needsControlAccess || !relay.forwarding)
                            Item(
                                "检查手环连接",
                                if (wrist.needsControlAccess) "控制受限，检查权限" else relay.localStatus,
                                DayIcons.Watch,
                                onClick = { vm.show(Panel.BAND) },
                            )
                    }
                } else
                    Item(
                        "连接华为手环",
                        "可选，连接后可在手腕上看提醒",
                        DayIcons.Watch,
                        onClick = { vm.show(Panel.BAND) },
                    )
            }
        }
        if (!p.reminders) return@PanelPage
        OutlinedButton(
            onClick = {
                vm.notifications = vm.app.alarms.available()
                if (!vm.notifications) activity.askNotices()
                else
                    vm.say(
                        when {
                            !vm.app.alarms.test() -> "未能发送，请检查手机通知权限"
                            !relay.localReminders || !paired -> "已发送手机测试通知"
                            !relay.forwarding -> "已发送手机通知，等待手环连接"
                            else -> "已发送手机通知，请查看手环回执"
                        }
                    )
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (vm.notifications) "发送测试提醒" else "开启手机通知")
        }
        if (relay.localReminders && relay.delivery.isNotBlank())
            Label("最近一次 · ${relay.delivery}", color = palette.primary)
        SectionTitle("接下来的提醒") {
            if (upcoming.size > 3)
                TextButton({ showAll = !showAll }) {
                    Text(if (showAll) "收起" else "查看全部 ${upcoming.size} 条")
                }
        }
        Tile {
            if (upcoming.isEmpty()) Item("今天暂无待发提醒")
            for (item in if (showAll) upcoming else upcoming.take(3)) Item(
                item.title,
                if (item.fromAi) "AI 行动" else "日程",
                end = item.at.clock(),
            )
            board?.reviewAt?.let { Item("下次 AI 复查", "复查后再决定是否提醒", end = it.clock()) }
        }
        SectionTitle("提醒偏好")
        Tile {
            Item(
                "AI 综合分析",
                if (vm.ai.settings.enabled && d.hasKey) "已开启 · 调整分析范围和提示词" else "开启后可按身体状态安排提醒",
                DayIcons.AutoAwesome,
                onClick = { vm.show(Panel.AI) },
            )
            Item(
                "饮水与活动",
                if (p.waterAllowed) "已允许饮水提醒" else "在生活偏好设置饮水与运动目标",
                DayIcons.Drop,
                onClick = { vm.show(Panel.RULES) },
            )
            if (Build.VERSION.SDK_INT >= 31)
                Item(
                    "准时提醒",
                    if (vm.precise) "已允许精确闹钟" else "系统省电可能让提醒推迟",
                    DayIcons.Schedule,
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
        if (Build.MANUFACTURER.equals("xiaomi", true))
            Label("小米手机可为日序开启自启动、选择省电无限制并锁定后台任务。强行停止会取消提醒。")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickHelp(vm: Assistant) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton({ open = true }) { Text("怎么用") }
    if (!open) return
    fun go(target: Panel) {
        open = false
        vm.show(target)
    }
    ModalBottomSheet(
        onDismissRequest = { open = false },
        containerColor = palette.background,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("日常只看「此刻」", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Label("看顶部就知道现在做什么。「已喝水」点一次只记时间。点「日程」看全天，点「状态」看依据或撤销记录。")
            Tile {
                Item(
                    "记一下",
                    "一句话可同时记录饮食、感受和日程变化",
                    DayIcons.Vitality,
                    onClick = { go(Panel.CHECKIN) },
                )
                Item(
                    "调整日程",
                    "修改或撤销临时安排，设置休假与加班",
                    DayIcons.EditCalendar,
                    onClick = { go(Panel.ASK) },
                )
            }
            SectionTitle("按需设置一次")
            Tile {
                Item("固定作息", "工作日、上下班和三餐", DayIcons.Schedule, onClick = { go(Panel.PROFILE) })
                Item("华为手环", "连接手环，自动同步睡眠和活动", DayIcons.Watch, onClick = { go(Panel.BAND) })
                Item(
                    "AI 综合分析",
                    "用 OpenCode Go 分析记录、安排下一步",
                    DayIcons.AutoAwesome,
                    onClick = { go(Panel.AI) },
                )
                Item("提醒设置", "选择接收设备，发一条测试提醒", DayIcons.Forum, onClick = { go(Panel.REMINDERS) })
            }
        }
    }
}
