package com.codezyu.dayplan

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import java.time.Instant
import java.time.ZoneId

@Composable
fun StatusScreen(vm: Assistant, d: Dashboard) {
    val board = vm.board?.takeIf { it.plan == d.calendarToday.plan }
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("今日状态", Modifier.weight(1f), fontSize = 26.sp, fontWeight = FontWeight.Bold)
            if (vm.ai.pending) {
                CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(11.dp))
            }
            TextButton({ vm.show(Panel.TODAY_RECORDS) }) { Text("今日记录") }
            FilledTonalButton(
                onClick = { vm.show(Panel.SOURCES) },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Icon(DayIcons.Tune, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("数据来源")
            }
        }
        if (board == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            return@Column
        }
        AnalysisStatus(vm, board)
        BodyOverview(vm, d, board) { hasDrinkAction -> EntryTile(vm, showDrink = !hasDrinkAction) }
        if (d.profile.reminders && vm.ai.settings.enabled) ReminderSummary(vm, d)
        if (
            board.advice.isNotEmpty() &&
                vm.ai.review == null &&
                !vm.ai.pending &&
                !board.journal.urgent
        ) {
            SectionTitle("接下来做什么")
            Tile {
                board.advice
                    .groupBy { it.id }
                    .values
                    .forEachIndexed { index, tips ->
                        val tip = tips.first()
                        val block = board.plan.blocks.first { it.id == tip.id }
                        if (index > 0)
                            HorizontalDivider(
                                Modifier.padding(horizontal = 16.dp),
                                color = palette.outlineVariant,
                            )
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { vm.detail = block }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.widthIn(min = 50.dp),
                            ) {
                                Text(
                                    if (block.covers(vm.now.offsetFrom(board.plan.date))) "现在"
                                    else tip.at.clock(),
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.primary,
                                )
                                Label(
                                    when (block.kind) {
                                        Kind.PAUSE -> "短休"
                                        Kind.FREE -> "空档"
                                        else -> block.title
                                    },
                                    Modifier.widthIn(max = 70.dp),
                                )
                            }
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                tips.forEachIndexed { i, action ->
                                    if (i > 0) Spacer(Modifier.height(5.dp))
                                    Text(
                                        action.title,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 16.sp,
                                    )
                                    Label(action.reason)
                                }
                            }
                            Icon(
                                DayIcons.ChevronRight,
                                null,
                                Modifier.size(16.dp),
                                tint = palette.onSurfaceVariant,
                            )
                        }
                    }
            }
        }
    }
}

@Composable
internal fun TodayRecords(vm: Assistant, d: Dashboard) {
    var entry by rememberSaveable { mutableStateOf<IntakeKind?>(null) }
    PanelPage("今日记录", vm) {
        val board = vm.board?.takeIf { it.plan == d.calendarToday.plan }
        if (board == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            return@PanelPage
        }
        EntryTile(vm)
        if (board.journal.urgent) UrgentHint()
        if (board.journal.today.isNotEmpty() || board.journal.active.isNotEmpty())
            JournalRows(vm, board.journal)
        if (d.profile.activeKcalGoal != null) ActivityGoalCard(vm, d, board)
        PersonalOverview(d, board)
        OutdoorPanel(vm, board)
        var screens by rememberSaveable { mutableStateOf(false) }
        var activityDetails by rememberSaveable { mutableStateOf(false) }
        Tile {
            val music =
                when {
                    board.music.video == VideoPosition.BACK -> "B 站后台播放中"
                    board.musicMinutes != null -> "聆听 ${board.musicMinutes.duration()}"
                    else -> "聆听未记录"
                }
            Item(
                "用屏与聆听",
                "用屏 ${board.screenMinutes.duration()} · $music",
                DayIcons.Music,
                end = if (screens) "收起" else "详情",
                onClick = { screens = !screens },
            )
        }
        if (screens) ScreenTime(vm, board)
        SectionTitle("饮水与能量") {
            TextButton(onClick = { entry = IntakeKind.WATER }) { Text("＋ 补记") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Supply(
                Modifier.weight(1f),
                IntakeKind.WATER,
                board.water,
                board.hydration?.next,
                board.waterProgress(d.profile.waterGoalMl),
            ) {
                entry = IntakeKind.WATER
            }
            Supply(
                Modifier.weight(1f),
                IntakeKind.FOOD,
                board.energy,
                goal = board.energy.foodProgress(d.profile.foodLimitKcal),
            ) {
                entry = IntakeKind.FOOD
            }
        }
        MealBreakdown(board, vm.ai.review?.takeIf { it.day == board.plan.date }?.result)
        Tile {
            Item(
                "活动消耗",
                if (d.insight.today?.energyKcal != null) "手环估算"
                else if (board.platform.activeKcal != null) "健康平台" else "等待同步",
                DayIcons.DirectionsWalk,
                end = board.activeKcal?.let { "$it 千卡" } ?: "未记录",
            )
            Item(
                "总消耗",
                "健康平台估算 · 含静息消耗",
                DayIcons.Vitality,
                end = board.totalKcal?.let { "$it 千卡" } ?: "未记录",
            )
            Item(
                "用餐安排",
                board.journal.mealNames
                    .joinToString("、")
                    .takeIf { it.isNotBlank() }
                    ?.let { "已记 $it" } ?: "已到 ${board.mealsDue} 餐的时间",
                DayIcons.Restaurant,
                end = "已确认 ${board.mealsDone} 餐",
            )
        }
        val allEstimates =
            board.journal.assessedMeals(vm.ai.review?.takeIf { it.day == board.plan.date }?.result)
        val earlierMeals = allEstimates.filter { it.input.previousDay && it.estimate != null }
        if (earlierMeals.isNotEmpty()) {
            var showEarlier by rememberSaveable { mutableStateOf(false) }
            Tile {
                Item(
                    "前一天餐食",
                    "历史参照，不计入今天",
                    end = if (showEarlier) "收起" else "查看",
                    onClick = { showEarlier = !showEarlier },
                )
                if (showEarlier)
                    for (row in earlierMeals) Item(row.line, row.estimate?.basis.orEmpty())
            }
        }
        DrinkDetails(board)
        if (!d.profile.waterAllowed) {
            Tile {
                Item(
                    "饮水提醒未启用",
                    "可在生活偏好确认没有限水要求后开启",
                    DayIcons.Drop,
                    onClick = { vm.show(Panel.RULES) },
                )
            }
        }
        if (board.logs.isNotEmpty()) {
            Tile {
                for (row in board.logs) {
                    val clock =
                        Instant.ofEpochMilli(row.ms)
                            .atZone(ZoneId.systemDefault())
                            .toLocalTime()
                            .minuteOfDay()
                            .clock()
                    Item(row.kind.label + " · " + row.amount + " " + row.kind.unit, clock) {
                        TextButton(onClick = { vm.undoLog(row.id!!) }) { Text("撤销") }
                    }
                }
            }
        }
        Tile {
            Item(
                "身体与活动",
                board.steps?.let { "今天 $it 步" } ?: "步数、睡眠、心率和运动",
                DayIcons.DirectionsWalk,
                end = if (activityDetails) "收起" else "详情",
                onClick = { activityDetails = !activityDetails },
            )
        }
        if (!activityDetails) return@PanelPage
        SectionTitle("手环数据") { TextButton(onClick = { vm.show(Panel.BAND) }) { Text("查看手环") } }
        if (d.profile.activeKcalGoal == null) ActivityGoalCard(vm, d, board)
        val band = d.insight.today
        Tile {
            Item("步数", end = board.steps?.let { "$it 步" } ?: "未记录")
            Item(
                "运动时长",
                if (board.body.workoutMinutes != null) "健康平台运动时段" else "手环活动时长",
                end = (board.body.workoutMinutes ?: band?.activeMinutes)?.duration() ?: "未记录",
            )
            band?.lastSync?.let { Item("手环上次同步", end = it.asClock()) }
            band?.activitySampleMs?.let { Item("最近活动采样", end = it.asClock()) }
            val livePulse =
                listOfNotNull(
                        if (band?.latestHr != null && band.latestHrMs != null)
                            PulseSample(band.latestHrMs, band.latestHr, "Band")
                        else null,
                        board.platform.pulse,
                    )
                    .maxByOrNull { it.ms }
            Item(
                "心率采样",
                livePulse?.let { it.source + " · " + it.ms.asClock() } ?: "尚无带时间的样本",
                DayIcons.Heart,
                livePulse?.let { "${it.bpm} 次/分" }.orEmpty(),
            )
            Item("主睡眠", end = band?.sleepMinutes?.duration() ?: "未记录")
            Item("睡眠中清醒", end = band?.awakeMinutes?.duration() ?: "未记录")
            Item("静息心率", end = band?.restingHr?.let { "$it 次/分" } ?: "未记录")
            Item("心率变异性", end = band?.hrv?.let { "$it 毫秒" } ?: "未记录")
            Item("平均压力", end = band?.stress?.toString() ?: "未记录")
        }
        Label("仅用于调整日程。手环在同步后才会更新，媒体播放不代表实际收听，热量估算不用于计算应补吃或少吃的量。")
    }
    entry?.let { kind ->
        IntakeDialog(kind, { entry = null }) { k, n ->
            vm.log(k, n)
            entry = null
        }
    }
}

@Composable
private fun ScreenTime(vm: Assistant, b: DailyBoard) {
    val now = vm.now.toLocalTime().toSecondOfDay()
    val work = b.computerPeriods
    val phone = b.screen.periods
    val pc = palette.primary
    val mobile = if (isSystemInDarkTheme()) Color(0xFF88CEFF) else Color(0xFF1877BD)
    Tile {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label(if (phone == null) "已知用屏 · 仅电脑" else "合并用屏 · 已去重")
                    Text(b.screenMinutes.duration(), fontSize = 21.sp, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    Label("本段连续用屏")
                    Text(
                        b.boutMinutes.duration(),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 18.sp,
                    )
                }
            }
            Spacer(Modifier.height(3.dp))
            ActivityRail(work, now, pc)
            if (phone != null) ActivityRail(phone, now, mobile)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("00", "06", "12", "18", "24").forEach { Label(it) }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = palette.outlineVariant)
        val computer = b.computerMinutes.duration()
        UseRow("电脑", "按已过去的工作时段估算", DayIcons.Monitor, pc, computer)
        UseRow(
            "手机",
            "亮屏且解锁的时间",
            DayIcons.Phone,
            mobile,
            b.phoneMinutes?.duration() ?: if (b.screen.authorized) "暂不可用" else "去授权",
        ) {
            vm.show(Panel.SOURCES)
        }
        val music = b.music
        val playing = music.playingSeconds
        val source =
            when {
                !music.granted -> "音乐播放时长未授权"
                !music.connected -> "系统媒体会话未连接"
                music.video == VideoPosition.BACK -> "B 站后台播放中"
                music.video == VideoPosition.UNKNOWN -> "检测到 B 站播放，前后台未确认"
                playing != null -> "播放中 · 本段 " + if (playing < 60) "不足 1 分钟" else playing.playTime()
                music.video == VideoPosition.FRONT -> "B 站前台视频不计入后台聆听"
                else -> "音乐与 B 站后台播放，重叠只计一次"
            }
        UseRow(
            "聆听",
            source,
            DayIcons.Music,
            palette.onSurfaceVariant,
            when {
                music.seconds != null && music.seconds > 0 -> music.seconds.playTime()
                playing != null -> "不足 1 分钟"
                !music.granted -> "去授权"
                !music.connected -> "查看权限"
                else -> "未识别到"
            },
        ) {
            vm.show(Panel.SOURCES)
        }
        if (music.backgroundSeconds > 0 || music.video == VideoPosition.BACK)
            Label(
                "其中 B 站后台 · " +
                    if (music.backgroundSeconds < 60) "不足 1 分钟"
                    else music.backgroundSeconds.playTime(),
                Modifier.padding(start = 48.dp, end = 14.dp, bottom = 10.dp),
            )
    }
    Label("手机和电脑重叠时间只计一次。离屏满 5 分钟后重新计一段，短暂停顿不计入时长。")
}

@Composable
private fun UseRow(
    title: String,
    desc: String,
    icon: ImageVector,
    tint: Color,
    value: String,
    open: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (open != null) Modifier.clickable(onClick = open) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Icon(icon, null, Modifier.size(21.dp), tint = tint)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Label(desc)
        }
        Text(
            value,
            color = if (open == null) palette.onSurface else palette.primary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun ActivityRail(intervals: List<Pair<Int, Int>>, now: Int, color: Color) {
    val track = palette.surfaceVariant
    Canvas(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)) {
        val unit = size.width / 86400f
        drawRect(track)
        intervals.forEach { (start, end) ->
            val right = end.coerceAtMost(now)
            if (right > start)
                drawRect(
                    color,
                    Offset(start * unit, 0f),
                    Size(((right - start) * unit).coerceAtLeast(1f), size.height),
                )
        }
    }
}

@Composable
internal fun MealBreakdown(board: DailyBoard, report: AnalysisResult?) {
    val inputs = board.journal.mealInputs.filterNot { it.previousDay }
    if (inputs.isEmpty()) return
    val assessed = board.journal.assessedMeals(report).associateBy { it.input.key }
    Tile {
        for (meal in inputs) {
            val estimate = assessed[meal.key]?.estimate
            val amount = meal.energy ?: estimate?.amount
            val basis = amount?.basis?.takeIf { it.isNotBlank() } ?: estimate?.basis
            var open by rememberSaveable(meal.priceKey, meal.event.id) { mutableStateOf(false) }
            val food = meal.parts.flatMap { it.items }.joinToString("、")
            Item(
                listOfNotNull(meal.title, amount?.text ?: "未计入合计").joinToString(" · "),
                if (open && basis != null) "$food\n$basis" else food,
                end = if (basis == null) "" else if (open) "收起" else "依据",
                onClick = if (basis == null) null else ({ open = !open }),
            )
        }
    }
}

@Composable
private fun Supply(
    modifier: Modifier,
    kind: IntakeKind,
    value: Amount,
    nextDrink: Int? = null,
    goal: String? = null,
    open: () -> Unit,
) {
    val water = kind == IntakeKind.WATER
    val ink =
        if (water) palette.primary
        else if (isSystemInDarkTheme()) Color(0xFFFFCA97) else Color(0xFFA15218)
    Column(
        modifier
            .clip(RoundedCornerShape(19.dp))
            .background(lerp(palette.surface, ink, .08f))
            .clickable(onClick = open)
            .padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(
                if (water) DayIcons.Drop else DayIcons.Restaurant,
                null,
                Modifier.size(18.dp),
                tint = ink,
            )
            Text(kind.label, color = ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
        Text(
            value.display?.let { "$it ${kind.unit}" }
                ?: when {
                    water && value.unquantified -> "已记时间"
                    water -> "未记饮水"
                    value.unquantified -> "已记食物"
                    else -> "未记餐食"
                },
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
        )
        Label(
            if (water && value.display == null && !value.unquantified) "0 次饮水记录" else value.source
        )
        goal?.let { Label(it, color = ink) }
        if (water && nextDrink != null) Label("${nextDrink.clock()} 提醒喝水", color = ink)
        if (value.typical != null) Label("${value.samples} 天同期中位数 ${value.typical} ${kind.unit}")
    }
}

@Composable
private fun IntakeDialog(
    initial: IntakeKind,
    dismiss: () -> Unit,
    confirm: (IntakeKind, Int) -> Unit,
) {
    var kind by rememberSaveable { mutableStateOf(initial) }
    var input by rememberSaveable { mutableStateOf("") }
    val amount = input.toIntOrNull()?.takeIf { it > 0 }
    AlertDialog(
        onDismissRequest = dismiss,
        containerColor = palette.surface,
        title = { Text("补记刚才的摄入") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Segments(IntakeKind.entries.map { it.label }, kind.ordinal) {
                    kind = IntakeKind.entries[it]
                    input = ""
                }
                OutlinedTextField(
                    input,
                    { v -> input = v.filter(Char::isDigit) },
                    label = { Text("数量（${kind.unit}）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                if (kind == IntakeKind.WATER)
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        listOf(150, 250, 350).forEach { ml ->
                            OutlinedButton(
                                { input = ml.toString() },
                                Modifier.weight(1f),
                                contentPadding = PaddingValues(4.dp),
                            ) {
                                Text("$ml")
                            }
                        }
                    }
                Label(
                    if (kind == IntakeKind.WATER) "按实际饮水量补记，已同步的饮水不用重复记录。"
                    else "按食物标签和实际份量补记，不确定时可以留空。"
                )
            }
        },
        confirmButton = {
            Button({ amount?.let { confirm(kind, it) } }, enabled = amount != null) { Text("记下") }
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
    )
}
