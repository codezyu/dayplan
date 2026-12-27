package com.codezyu.dayplan

import android.app.DatePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class DayMode(val label: String) {
    LEAVE("休假"),
    SHIFT("加班"),
    OFFICE("上班"),
    AUTO("自动"),
}

data class DayOverride(val date: LocalDate, val mode: DayMode, val shift: Shift?)

val Changes.mode: DayMode
    get() =
        when {
            shift != null -> DayMode.SHIFT
            workday == false -> DayMode.LEAVE
            workday == true -> DayMode.OFFICE
            else -> DayMode.AUTO
        }

fun Changes.withMode(mode: DayMode, window: Shift? = null): Changes =
    when (mode) {
        DayMode.AUTO -> copy(workday = null, shift = null)
        DayMode.OFFICE -> copy(workday = true, shift = null)
        DayMode.LEAVE,
        DayMode.SHIFT ->
            copy(
                workday = if (mode == DayMode.LEAVE) false else null,
                shift = if (mode == DayMode.SHIFT) window else null,
                overtimeEnd = null,
                extraWork = 0,
                netMinutes = null,
            )
    }

private val dayFormat = DateTimeFormatter.ofPattern("M月d日 E", Locale.CHINA)

@Composable
private fun DateField(
    title: String,
    date: LocalDate,
    minimum: LocalDate,
    modifier: Modifier,
    change: (LocalDate) -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surfaceVariant)
            .clickable {
                val picker =
                    DatePickerDialog(
                        context,
                        { _, y, m, d -> change(LocalDate.of(y, m + 1, d)) },
                        date.year,
                        date.monthValue - 1,
                        date.dayOfMonth,
                    )
                picker.datePicker.minDate =
                    minimum.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                picker.show()
            }
            .padding(13.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Label("$title · ${date.year}年")
        Text(
            date.format(dayFormat),
            fontWeight = FontWeight.SemiBold,
            color = palette.primary,
            fontSize = 16.sp,
        )
    }
}

@Composable
fun CalendarScreen(vm: Assistant, d: Dashboard) {
    val today = vm.now.toLocalDate()
    val record = if (vm.tab == 1 && vm.preview) d.calendarTomorrow else d.calendarToday
    val p = d.profile
    var entries by remember { mutableStateOf<List<DayOverride>>(emptyList()) }
    LaunchedEffect(d, today) {
        entries = withContext(Dispatchers.IO) { vm.app.store.calendarEntries(today) }
    }
    var first by remember(today) { mutableStateOf(record.plan.date) }
    var last by remember(today) { mutableStateOf(first) }
    var mode by
        remember(today) {
            mutableStateOf(record.changes.mode.takeUnless { it == DayMode.AUTO } ?: DayMode.LEAVE)
        }
    var shift by
        remember(today) { mutableStateOf(record.changes.shift ?: Shift(p.office, p.leave)) }
    fun pick(day: LocalDate) {
        if (first == last || last < day) last = day
        first = day
        val old = entries.find { it.date == day }
        if (old != null) {
            mode = old.mode
            shift = old.shift ?: shift
        }
        vm.error = null
    }
    fun apply(a: LocalDate, b: LocalDate, m: DayMode) {
        vm.run(
            onSaved = {
                if (a == today || a == today.plusDays(1)) {
                    vm.tab = 1
                    vm.preview = a != today
                }
            }
        ) {
            vm.app.engine.setCalendar(a, b, m, if (m == DayMode.SHIFT) shift else null)
        }
    }
    val base = remember(first, p) { vm.app.planner.dayLabel(first, p) }
    val holidays = remember(today, p) { vm.app.planner.upcoming(today, p) }
    PanelPage(
        "休假与加班",
        vm,
        {
            WideButton(if (mode == DayMode.AUTO) "恢复自动安排" else "保存${mode.label}安排", !vm.busy) {
                apply(first, last, mode)
            }
        },
    ) {
        SectionTitle("选择日期") {
            TextButton(
                onClick = {
                    pick(today)
                    last = today
                }
            ) {
                Text("今天")
            }
            TextButton(
                onClick = {
                    pick(today.plusDays(1))
                    last = first
                }
            ) {
                Text("明天")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DateField("开始", first, today, Modifier.weight(1f), ::pick)
            DateField("结束", last, first, Modifier.weight(1f)) {
                last = it
                vm.error = null
            }
        }
        Label(
            if (first == last) "默认安排 · $base"
            else "共 ${last.toEpochDay()-first.toEpochDay()+1} 天，含首尾两天。首日默认安排为$base。"
        )
        Segments(DayMode.entries.map { it.label }, mode.ordinal) {
            mode = DayMode.entries[it]
            vm.error = null
        }
        if (mode == DayMode.SHIFT) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TimeBox("开始", shift.start, Modifier.weight(1f)) { shift = shift.copy(start = it) }
                TimeBox("结束", shift.end, Modifier.weight(1f)) {
                    shift = shift.copy(end = if (it < p.wake && p.night >= DAY) it + DAY else it)
                }
            }
        }
        Label(
            when (mode) {
                DayMode.LEAVE -> "取消这几天的固定工作、通勤和加班。单独预留的会议和其他安排保留。"
                DayMode.SHIFT ->
                    "只在所选时段安排工作与短休，不排通勤。保留 ${p.breakfast.clock()} 早餐、${p.lunch.clock()} – ${p.resume.clock()} 午餐与午休、${p.dinner.clock()} 晚餐。"
                DayMode.OFFICE -> "即使是假期，也按平常的上下班和通勤时间安排。"
                DayMode.AUTO -> "撤销所选日期的申报，恢复节假日、调休和每周作息。"
            } + " 已过去的时段不变。"
        )
        if (holidays.isNotEmpty()) {
            SectionTitle("近期放假与调休") { Label("点选填入日期") }
            Tile {
                holidays.take(3).forEach { day ->
                    val span =
                        if (day.first == day.last) day.first.format(dayFormat)
                        else day.first.format(dayFormat) + " – " + day.last.format(dayFormat)
                    Item(
                        day.name + " · " + if (day.working) "调休上班" else "放假",
                        span,
                        DayIcons.Event,
                        onClick = {
                            val start = maxOf(today, day.first)
                            first = start
                            last = day.last
                            vm.error = null
                        },
                    )
                }
            }
        }
        if (entries.isNotEmpty()) {
            SectionTitle("已申报")
            Tile {
                for (entry in entries) {
                    Item(
                        entry.date.toString() + " · " + entry.mode.label,
                        entry.shift?.let { "${it.start.clock()} – ${it.end.clock()}" }.orEmpty(),
                        onClick = {
                            pick(entry.date)
                            last = first
                        },
                    ) {
                        TextButton(
                            enabled = !vm.busy,
                            onClick = { apply(entry.date, entry.date, DayMode.AUTO) },
                        ) {
                            Text("撤销")
                        }
                    }
                }
            }
        }
        Label("按中国大陆 2026、2027 年国务院办公厅放假调休安排。个人申报优先，未列入通知的日期按每周作息。")
    }
}
