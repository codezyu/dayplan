package com.codezyu.dayplan

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import java.time.*

@Composable
fun ChangeTime(vm: Assistant, d: Dashboard) {
    val date = vm.now.toLocalDate()
    var input by rememberSaveable { mutableStateOf("") }
    val tomorrow = "明天" in input || "明晚" in input || "明日" in input
    val selected = date.plusDays(if (tomorrow) 1 else 0)
    val existing =
        when (selected) {
            d.calendarToday.plan.date -> d.calendarToday.changes
            d.calendarTomorrow.plan.date -> d.calendarTomorrow.changes
            else -> Changes()
        }
    val edit = IntentParser.parse(input, date, d.profile, existing)
    fun apply(value: Edit) {
        vm.run(
            onSaved = {
                vm.preview = value.date != date
                vm.tab = 1
            }
        ) {
            vm.app.engine.change(value)
        }
    }
    PanelPage(
        "临时调整",
        vm,
        { WideButton("更新日程", enabled = edit != null && !vm.busy) { edit?.let { apply(it) } } },
    ) {
        Label("只需说出变化。已过去的时间保持不变，固定作息仍在以后生效。")
        Tile {
            Item("休假与加班", "选择日期或连续多天", DayIcons.EditCalendar, onClick = { vm.show(Panel.CALENDAR) })
        }
        OutlinedTextField(
            value = input,
            onValueChange = {
                input = it
                vm.error = null
            },
            modifier = Modifier.fillMaxWidth().testTag("change"),
            placeholder = { Text("今晚加班到九点半") },
            minLines = 2,
            maxLines = 4,
            shape = RoundedCornerShape(18.dp),
        )
        if (edit != null) {
            Tile { Item(if (tomorrow) "明天" else "今天", edit.summary, Icons.Rounded.CheckCircle) }
        } else if (input.isNotBlank()) {
            Label("没识别到具体安排。可以照下面的例子填一个时间段。", color = palette.error)
        }
        SectionTitle("常用说法")
        Tile {
            listOf("下午三点到四点开会", "今晚额外工作 1 小时", "今天有点累", "今天不运动", "明天休假").forEach {
                Item(
                    it,
                    onClick = {
                        input = it
                        vm.error = null
                    },
                )
            }
        }
        Label("本机解析作息变化，不上传输入内容。每次只处理一条。")
        listOf(d.calendarToday, d.calendarTomorrow)
            .filter { it.changes != Changes() }
            .forEach { record ->
                SectionTitle("${record.plan.date} 的变更")
                Tile {
                    val changes = record.changes
                    changes.events.forEach { event ->
                        Item(event.name, "${event.start.clock()} – ${event.end.clock()}") {
                            TextButton(
                                onClick = {
                                    apply(
                                        Edit(
                                            record.plan.date,
                                            changes.copy(events = changes.events - event),
                                            "已移除该安排",
                                        )
                                    )
                                }
                            ) {
                                Text("移除")
                            }
                        }
                    }
                    if (changes.overtimeEnd != null) Item("加班至 ${changes.overtimeEnd.clock()}")
                    if (changes.extraWork > 0) Item("额外工作 ${changes.extraWork.duration()}")
                    if (changes.shift != null)
                        Item("加班 ${changes.shift.start.clock()} – ${changes.shift.end.clock()}")
                    else if (changes.workday != null)
                        Item(if (changes.workday) "改为工作日" else "改为休息日")
                    if (changes.netMinutes != null) Item("净工作 ${changes.netMinutes.duration()}")
                    if (changes.energy != Energy.AUTO) Item(changes.energy.label)
                    if (changes.noExercise) Item("不安排运动")
                    TextButton(onClick = { apply(Edit(record.plan.date, Changes(), "已恢复常规安排")) }) {
                        Text("撤销当天的临时调整")
                    }
                }
            }
    }
}
