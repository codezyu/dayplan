package com.codezyu.dayplan

import android.view.ViewGroup
import android.widget.NumberPicker
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView

@Composable
private fun TimeWheel(label: String, last: Int, selected: Int, change: (Int) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Label(label, color = palette.primary)
        AndroidView(
            modifier = Modifier.width(90.dp).height(150.dp),
            factory = { context ->
                NumberPicker(context).apply {
                    contentDescription = label
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    minValue = 0
                    maxValue = last
                    displayedValues = Array(last + 1) { it.toString().padStart(2, '0') }
                    wrapSelectorWheel = true
                    value = selected
                    setOnValueChangedListener { _, _, next -> change(next) }
                }
            },
        )
    }
}

@Composable
private fun ChooseTime(name: String, value: Int, dismiss: () -> Unit, select: (Int) -> Unit) {
    var hour by rememberSaveable { mutableIntStateOf(value / 60) }
    var minute by rememberSaveable { mutableIntStateOf(value % 60) }
    AlertDialog(
        onDismissRequest = dismiss,
        containerColor = palette.surface,
        title = { Text("${name}时间", fontSize = 21.sp, fontWeight = FontWeight.Bold) },
        text = {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                TimeWheel("时", 23, hour) { hour = it }
                Text(":", Modifier.padding(top = 20.dp), fontSize = 25.sp, color = palette.primary)
                TimeWheel("分", 59, minute) { minute = it }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    select(hour * 60 + minute)
                    dismiss()
                }
            ) {
                Text("确定")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
internal fun TimeBox(name: String, value: Int, modifier: Modifier, select: (Int) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    if (editing) ChooseTime(name, value, { editing = false }, select)
    Row(
        modifier
            .clip(RoundedCornerShape(13.dp))
            .background(palette.surfaceVariant)
            .clickable { editing = true }
            .padding(horizontal = 10.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name,
            modifier = Modifier.weight(1f),
            fontSize = 13.sp,
            color = palette.onSurfaceVariant,
        )
        Text(
            value.clock(),
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.primary,
            maxLines = 1,
        )
    }
}

@Composable
fun NumberChoice(name: String, value: Int, options: List<Int>, change: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    fun label(n: Int) = if (n == 0) "不安排" else n.duration()
    Box {
        Item(name, end = label(value), onClick = { expanded = true })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { n ->
                DropdownMenuItem(
                    text = { Text(label(n)) },
                    onClick = {
                        change(n)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
fun Setup(vm: Assistant, activity: MainActivity, original: Profile?) {
    var p by remember { mutableStateOf(original ?: Profile()) }
    val first = original == null
    val save: @Composable () -> Unit = {
        WideButton(if (first) "生成我的日程" else "保存作息", !vm.busy) {
            vm.run(onSaved = { if (first && p.reminders) activity.askNotices(true) }) {
                vm.app.engine.setProfile(p)
            }
        }
    }
    val fields: @Composable ColumnScope.() -> Unit = {
        if (first) {
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Logo()
            }
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(21.dp)).background(palette.primary)
            ) {
                Sky(9, Modifier.matchParentSize())
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "你的日常节奏",
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        "先确认作息，日序会排好今天。\n临时有变化，点首页「记一下」。",
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        color = Color.White.copy(.93f),
                    )
                }
            }
        }
        SectionTitle("工作日")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            "一二三四五六日"
                .forEachIndexed { i, text ->
                    val day = i + 1
                    val selected = day in p.workDays
                    Box(
                        Modifier.weight(1f)
                            .heightIn(min = 42.dp, max = 48.dp)
                            .clip(CircleShape)
                            .background(if (selected) palette.primary else palette.surface)
                            .clickable {
                                p =
                                    p.copy(
                                        workDays =
                                            if (selected) p.workDays - day else p.workDays + day
                                    )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text.toString(),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (selected) palette.onPrimary else palette.onSurfaceVariant,
                        )
                    }
                }
        }
        SectionTitle("固定时间") { Label("点时间修改") }
        Tile {
            Column(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TimeBox("起床", p.wake, Modifier.weight(1f)) { p = p.copy(wake = it) }
                    TimeBox("就寝", p.bed, Modifier.weight(1f)) { p = p.copy(bed = it) }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TimeBox("上班", p.office, Modifier.weight(1f)) { p = p.copy(office = it) }
                    TimeBox("下班", p.leave, Modifier.weight(1f)) { p = p.copy(leave = it) }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TimeBox("早餐", p.breakfast, Modifier.weight(1f)) { p = p.copy(breakfast = it) }
                    TimeBox("午餐", p.lunch, Modifier.weight(1f)) { p = p.copy(lunch = it) }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TimeBox("午休", p.restStart, Modifier.weight(1f)) { p = p.copy(restStart = it) }
                    TimeBox("下午复工", p.resume, Modifier.weight(1f)) { p = p.copy(resume = it) }
                }
                TimeBox("晚餐", p.dinner, Modifier.fillMaxWidth()) { p = p.copy(dinner = it) }
                Label("工作日和休息日共用三餐时间。用餐和午休不计工时，晚餐后可继续工作。")
            }
        }
        Tile {
            NumberChoice("单程通勤", p.commute, (0..120 step 5).toList()) { p = p.copy(commute = it) }
            RowSwitch("允许安排短休", p.shortBreaks, "在工作时段安排离屏和活动") { p = p.copy(shortBreaks = it) }
            RowSwitch("指定净工作时长", p.netMinutes != null, "默认工时包含短休") {
                p = p.copy(netMinutes = if (it) (p.totalWindow - 30).coerceAtLeast(15) else null)
            }
            if (p.netMinutes != null) {
                NumberChoice("每天至少", p.netMinutes!!, (15..p.totalWindow step 15).toList()) {
                    p = p.copy(netMinutes = it)
                }
            }
        }
        if (first) {
            Label("生成日程后，点首页「怎么用」连接手环、设置 AI 和提醒。")
        }
        p.issue()?.let { Label(it, color = palette.error) }
    }
    if (first) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp),
                content = fields,
            )
            vm.error?.let { Label(it, Modifier.padding(vertical = 6.dp), color = palette.error) }
            Box(Modifier.padding(vertical = 12.dp)) { save() }
        }
    } else PanelPage("固定作息", vm, save, fields)
}

@Composable
private fun GoalField(
    name: String,
    unit: String,
    value: String,
    modifier: Modifier = Modifier,
    decimal: Boolean = false,
    valid: Boolean = true,
    onValue: (String) -> Unit,
) {
    OutlinedTextField(
        value,
        { input ->
            val text = input.replace(',', '.')
            if (text.all { it.isDigit() || decimal && it == '.' } && text.count { it == '.' } <= 1)
                onValue(text)
        },
        modifier = modifier.fillMaxWidth(),
        label = { Text(name) },
        suffix = { if (unit.isNotBlank()) Text(unit) },
        keyboardOptions =
            KeyboardOptions(
                keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number
            ),
        singleLine = true,
        isError = !valid,
        shape = RoundedCornerShape(14.dp),
    )
}

@Composable
private fun ReferenceGoal(label: String, use: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Label(label, Modifier.weight(1f))
        TextButton(use) { Text("采用") }
    }
}

@Composable
fun Preferences(vm: Assistant, d: Dashboard) {
    var p by remember { mutableStateOf(d.profile) }
    var target by rememberSaveable { mutableStateOf(p.activeKcalGoal?.toString().orEmpty()) }
    var water by rememberSaveable { mutableStateOf(p.quickWaterMl?.toString().orEmpty()) }
    var minWater by rememberSaveable { mutableStateOf(p.waterGoalMl?.toString().orEmpty()) }
    var maxFood by rememberSaveable { mutableStateOf(p.foodLimitKcal?.toString().orEmpty()) }
    var birth by rememberSaveable { mutableStateOf(p.measurements.birthYear?.toString().orEmpty()) }
    var height by rememberSaveable {
        mutableStateOf(p.measurements.heightCm?.toString()?.removeSuffix(".0").orEmpty())
    }
    var weight by rememberSaveable {
        mutableStateOf(p.measurements.weightKg?.toString()?.removeSuffix(".0").orEmpty())
    }
    val year = vm.now.year
    val body =
        p.measurements.copy(
            birthYear = birth.toIntOrNull(),
            heightCm = height.toDoubleOrNull(),
            weightKg = weight.toDoubleOrNull(),
        )
    fun positive(v: String) = v.isBlank() || (v.toIntOrNull() ?: 0) > 0
    fun measure(v: String) =
        v.isBlank() || v.toDoubleOrNull()?.let { it.isFinite() && it > 0 } == true
    val birthValid = birth.isBlank() || (birth.length == 4 && birth.toIntOrNull() in 1..year)
    val targetValid = positive(target)
    val waterMl = drinkMillilitres(water)
    val waterValid = water.isBlank() || waterMl != null
    val goalsValid =
        positive(minWater) && positive(maxFood) && birthValid && measure(height) && measure(weight)
    PanelPage(
        "生活偏好",
        vm,
        {
            WideButton("保存偏好", !vm.busy && targetValid && waterValid && goalsValid) {
                vm.run {
                    vm.app.engine.setProfile(
                        p.copy(
                            activeKcalGoal = target.toIntOrNull(),
                            quickWaterMl = waterMl,
                            waterGoalMl = minWater.toIntOrNull(),
                            foodLimitKcal = maxFood.toIntOrNull(),
                            measurements = body,
                        )
                    )
                }
            }
        },
    ) {
        SectionTitle("身体资料")
        Tile {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                var sexMenu by remember { mutableStateOf(false) }
                var levelMenu by remember { mutableStateOf(false) }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GoalField("出生年份", "", birth, Modifier.weight(1f), valid = birthValid) {
                        birth = it
                    }
                    Box(Modifier.weight(1f)) {
                        OutlinedTextField(
                            body.sex?.label.orEmpty(),
                            {},
                            label = { Text("性别") },
                            readOnly = true,
                            singleLine = true,
                            trailingIcon = {
                                Icon(DayIcons.ChevronRight, null, Modifier.size(16.dp))
                            },
                            shape = RoundedCornerShape(14.dp),
                        )
                        Box(
                            Modifier.matchParentSize().clickable(onClickLabel = "选择性别") {
                                sexMenu = true
                            }
                        )
                        DropdownMenu(sexMenu, { sexMenu = false }) {
                            for (sex in listOf(null) + Sex.entries) DropdownMenuItem(
                                text = { Text(sex?.label ?: "未设置") },
                                onClick = {
                                    p = p.copy(measurements = body.copy(sex = sex))
                                    sexMenu = false
                                },
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GoalField("身高", "cm", height, Modifier.weight(1f), true, measure(height)) {
                        height = it
                    }
                    GoalField("体重", "kg", weight, Modifier.weight(1f), true, measure(weight)) {
                        weight = it
                    }
                }
                Box {
                    Item("日常活动量", end = body.activity.label, onClick = { levelMenu = true })
                    DropdownMenu(levelMenu, { levelMenu = false }) {
                        UsualActivity.entries.forEach { level ->
                            DropdownMenuItem(
                                text = { Text(level.label) },
                                onClick = {
                                    p = p.copy(measurements = body.copy(activity = level))
                                    levelMenu = false
                                },
                            )
                        }
                    }
                }
                Label("仅在本机计算参考值。")
            }
        }
        SectionTitle("每日目标")
        Tile {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GoalField("饮水不少于", "毫升", minWater, valid = positive(minWater)) { minWater = it }
                if (birthValid)
                    body.waterReference(year)?.let { ml ->
                        ReferenceGoal("温和天气、轻活动参考 $ml 毫升") { minWater = ml.toString() }
                    }
                GoalField("能量摄入不高于", "千卡", maxFood, valid = positive(maxFood)) { maxFood = it }
                if (birthValid)
                    body.maintenance(year)?.let { kcal ->
                        ReferenceGoal("维持体重约 $kcal 千卡") { maxFood = kcal.toString() }
                    }
                GoalField("每日活动消耗目标", "千卡", target, valid = targetValid) { target = it }
            }
        }
        SectionTitle("健康建议")
        Tile {
            WaterAmountField(water, false, Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                water = it
            }

            RowSwitch("饮水提醒", p.waterAllowed, "确认没有限水要求后开启。AI 会结合记录和感受，建议这次喝多少、何时喝。") {
                p = p.copy(waterAllowed = it)
            }
            RowSwitch("午睡", p.nap, "午休有空时留出最多 20 分钟") { p = p.copy(nap = it) }
            RowSwitch("留意咖啡因", p.caffeine, "并入午餐提示") { p = p.copy(caffeine = it) }
        }
        if (!p.reminders) Label("日程与状态提醒已关闭，可在「提醒设置」开启。")
        SectionTitle("身体活动")
        Tile {
            RowSwitch("可以起身活动", p.movement) { p = p.copy(movement = it) }
            if (p.movement) {
                RowSwitch("优先户外散步", p.outdoor) { p = p.copy(outdoor = it) }
                NumberChoice("活动时间", p.activityMinutes, (0..60 step 5).toList()) {
                    p = p.copy(activityMinutes = it)
                }
            }
        }
        Label("设置目标后，AI 会在下班和通勤结束后的空档结合已记录的活动、恢复情况和天气给建议。活动时间设为 0 时不安排运动。")
        SectionTitle("个人计划")
        Tile {
            NumberChoice(
                "每天预留",
                p.personalMinutes,
                listOf(0, 10, 15, 20, 25, 30, 45, 60, 90, 120, 150, 180),
            ) {
                p = p.copy(personalMinutes = it)
            }
            if (p.personalMinutes > 0) {
                OutlinedTextField(
                    p.personalGoal,
                    { p = p.copy(personalGoal = it) },
                    label = { Text("名称，仅保存在本机") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    shape = RoundedCornerShape(14.dp),
                )
            }
        }
    }
}
