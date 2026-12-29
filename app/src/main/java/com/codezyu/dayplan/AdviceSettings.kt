package com.codezyu.dayplan

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

private fun Assistant.saveRules(rules: List<AdviceRule>, close: Boolean) {
    run(close = close, onSaved = { refreshSources() }) { app.engine.setAdviceRules(rules) }
}

@Composable
internal fun AdviceSettings(vm: Assistant, d: Dashboard) {
    val options = vm.ai.settings
    val rules = options.adviceRules
    fun edit(index: Int?) {
        vm.editingAdvice = index
        vm.show(Panel.ADVICE_EDIT)
    }
    PanelPage("建议配置", vm, { WideButton("新增建议", !vm.busy) { edit(null) } }) {
        if (!options.enabled || !d.hasKey) {
            Tile {
                Item(
                    "先配置，开启 AI 后生效",
                    "设置 OpenCode Go",
                    DayIcons.AutoAwesome,
                    onClick = { vm.show(Panel.AI) },
                )
            }
        }
        if (rules.isEmpty()) Label("还没有自定义建议。可以从你每天要做的决定开始。")
        rules.forEachIndexed { index, rule ->
            Tile {
                Column(
                    Modifier.fillMaxWidth()
                        .clickable { edit(index) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            rule.name,
                            Modifier.weight(1f),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Switch(
                            checked = rule.enabled,
                            enabled = !vm.busy,
                            onCheckedChange = { enabled ->
                                vm.saveRules(
                                    rules.toMutableList().apply {
                                        set(index, rule.copy(enabled = enabled))
                                    },
                                    false,
                                )
                            },
                        )
                    }
                    RuleLine(
                        "触发",
                        listOf(rule.timing, rule.condition)
                            .filter(String::isNotBlank)
                            .joinToString(" · "),
                    )
                    RuleLine("输入", rule.sources.joinToString("、") { it.label })
                    RuleLine("输出", rule.targetName + if (rule.notify) " · 可提醒" else " · 仅在应用内")
                    if (rule.enabled && !rule.available(options))
                        Label("所选资料未共享，已暂停这条建议。", color = palette.error)
                    else RuleLine("要求", rule.output)
                }
            }
        }
    }
}

@Composable
private fun RuleLine(label: String, text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            label,
            Modifier.alignByBaseline(),
            color = palette.primary,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(text, Modifier.weight(1f).alignByBaseline(), fontSize = 14.sp, lineHeight = 21.sp)
    }
}

@Composable
private fun <T> ChoiceRow(
    title: String,
    value: String,
    items: List<T>,
    label: (T) -> String,
    choose: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Item(title, end = value, onClick = { open = true })
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.heightIn(max = 336.dp),
        ) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = { Text(label(item)) },
                    onClick = {
                        open = false
                        choose(item)
                    },
                )
            }
        }
    }
}

@Composable
internal fun AdviceEditor(vm: Assistant, d: Dashboard) {
    val index = vm.editingAdvice
    val options = vm.ai.settings
    val rules = options.adviceRules
    val original = index?.let(rules::getOrNull)
    var rule by
        rememberSaveable(
            stateSaver =
                Saver<AdviceRule, String>(
                    save = { it.json().toString() },
                    restore = { AdviceRule.read(JSONObject(it)) },
                )
        ) {
            mutableStateOf(original ?: AdviceRule(start = d.profile.wake, end = d.profile.bed))
        }
    var early by rememberSaveable { mutableStateOf(rule.before.toString()) }
    var remove by rememberSaveable { mutableStateOf(false) }
    val timeOk =
        when (rule.trigger) {
            AdviceTrigger.PERIOD -> rule.start != rule.end
            AdviceTrigger.BLOCK -> rule.block != null && (early.toIntOrNull() ?: -1) in 0 until DAY
            AdviceTrigger.MODEL -> true
        }
    val valid =
        rule.name.isNotBlank() && rule.sources.isNotEmpty() && rule.output.isNotBlank() && timeOk
    val shape = RoundedCornerShape(16.dp)
    PanelPage(
        if (original == null) "新增建议" else "编辑建议",
        vm,
        {
            WideButton("保存建议", valid && !vm.busy) {
                val saved =
                    rule.copy(
                        name = rule.name.trim(),
                        condition = rule.condition.trim(),
                        before = early.toIntOrNull() ?: 0,
                        output = rule.output.trim(),
                    )
                vm.saveRules(
                    rules.toMutableList().apply {
                        if (index == null) add(saved) else set(index, saved)
                    },
                    true,
                )
            }
        },
    ) {
        OutlinedTextField(
            rule.name,
            { rule = rule.copy(name = it) },
            Modifier.fillMaxWidth(),
            label = { Text("建议名称") },
            singleLine = true,
            shape = shape,
        )
        SectionTitle("触发")
        Segments(AdviceTrigger.entries.map { it.label }, rule.trigger.ordinal) {
            rule = rule.copy(trigger = AdviceTrigger.entries[it])
        }
        when (rule.trigger) {
            AdviceTrigger.MODEL -> Label("每轮分析都让 AI 看条件是否满足。需要提前准备时，可让 AI 安排下一次复查。")
            AdviceTrigger.PERIOD -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TimeBox("开始", rule.start, Modifier.weight(1f)) { rule = rule.copy(start = it) }
                    TimeBox("结束", rule.end, Modifier.weight(1f)) { rule = rule.copy(end = it) }
                }
                if (rule.start == rule.end) Label("开始和结束时间要不同。", color = palette.error)
                else if (rule.end < rule.start) Label("跨过午夜，次日结束。")
            }
            AdviceTrigger.BLOCK -> {
                Tile {
                    ChoiceRow("日程类型", rule.block?.label ?: "请选择", Kind.entries, { it.label }) {
                        rule = rule.copy(block = it)
                    }
                }
                OutlinedTextField(
                    early,
                    { early = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("提前多久") },
                    suffix = { Text("分钟") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    shape = shape,
                    supportingText = { Text("填 0 从开始时评估，到这段日程结束为止。") },
                )
            }
        }
        OutlinedTextField(
            rule.condition,
            { rule = rule.copy(condition = it) },
            Modifier.fillMaxWidth(),
            label = { Text("适用条件（可选）") },
            placeholder = { Text("例如，快到下一餐，想提前决定吃什么") },
            minLines = 2,
            shape = shape,
        )
        SectionTitle("输入")
        Tile {
            for (source in AdviceSource.entries) {
                val selected = source in rule.sources
                val allowed = source.sharedBy(options)
                fun toggle() {
                    rule =
                        rule.copy(
                            sources = if (selected) rule.sources - source else rule.sources + source
                        )
                }
                Item(
                    source.label,
                    if (!allowed) "未共享" else "",
                    onClick =
                        if (allowed || selected) {
                            { toggle() }
                        } else null,
                ) {
                    Checkbox(
                        selected,
                        onCheckedChange = { toggle() },
                        enabled = allowed || selected,
                    )
                }
            }
        }
        Label("勾选本条建议应引用的资料。整轮 AI 分析共享已授权摘要，授权范围在「OpenCode Go」中调整。")
        SectionTitle("输出")
        OutlinedTextField(
            rule.output,
            { rule = rule.copy(output = it) },
            Modifier.fillMaxWidth(),
            label = { Text("希望 AI 给什么建议") },
            placeholder = { Text("例如，给一份能点到的搭配，带上大致份量") },
            minLines = 3,
            shape = shape,
        )
        Tile {
            val destinations =
                listOf<String?>(null) +
                    AI_DOMAINS.keys.filter { it != "OUTSIDE" && options.inScope(it) }
            ChoiceRow(
                "显示位置",
                rule.targetName,
                destinations,
                { it?.let(AI_DOMAINS::get) ?: "独立建议" },
            ) {
                rule = rule.copy(target = it)
            }
            RowSwitch("允许 AI 提醒", rule.notify, "需要时发送简短行动，完整内容留在状态页。") {
                rule = rule.copy(notify = it)
            }
        }
        if (!rule.available(options)) Label("这条建议需要的资料未共享，保存后将暂停。")
        Label("配置内容会随相关分析发给 AI，请勿写入身份信息。")
        if (original != null)
            TextButton(onClick = { remove = true }) { Text("删除这条建议", color = palette.error) }
    }
    if (remove && index != null)
        AlertDialog(
            onDismissRequest = { remove = false },
            title = { Text("删除这条建议？") },
            text = { Text("只删除配置，保留已记下的内容和分析历史。") },
            dismissButton = { TextButton({ remove = false }) { Text("取消") } },
            confirmButton = {
                TextButton(
                    onClick = {
                        remove = false
                        vm.saveRules(rules.filterIndexed { n, _ -> n != index }, true)
                    }
                ) {
                    Text("删除")
                }
            },
        )
}
