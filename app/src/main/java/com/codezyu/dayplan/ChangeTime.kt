package com.codezyu.dayplan

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/**
 * Both entry points use CheckInScreen. Keep existing calendar overrides within reach when editing.
 */
@Composable
internal fun ScheduleEntries(vm: Assistant, d: Dashboard) {
    val date = vm.now.toLocalDate()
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
    Tile {
        Item("休假与加班", "选择日期或连续多天", DayIcons.EditCalendar, onClick = { vm.show(Panel.CALENDAR) })
    }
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
                else if (changes.workday != null) Item(if (changes.workday) "改为工作日" else "改为休息日")
                if (changes.netMinutes != null) Item("净工作 ${changes.netMinutes.duration()}")
                if (changes.energy != Energy.AUTO) Item(changes.energy.label)
                if (changes.noExercise) Item("不安排运动")
                TextButton(onClick = { apply(Edit(record.plan.date, Changes(), "已恢复常规安排")) }) {
                    Text("撤销当天的临时调整")
                }
            }
        }
}
