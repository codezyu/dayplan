package com.codezyu.dayplan

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun GoScreen(vm: Assistant, d: Dashboard) {
    val saved = vm.ai.settings
    var settings by remember(saved) { mutableStateOf(saved) }
    var key by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<PromptTask?>(null) }
    var preview by remember { mutableStateOf(false) }
    val hasKey = key.isNotBlank() || d.hasKey
    val dirty = settings != saved || key.isNotBlank()
    fun save(value: AiSettings, newKey: String? = null, after: () -> Unit = {}) {
        vm.run(
            close = false,
            onSaved = {
                vm.refreshSources()
                after()
            },
        ) {
            vm.app.engine.configure(value, newKey)
        }
    }

    PanelPage(
        "OpenCode Go",
        vm,
        footer = {
            WideButton(
                if (dirty) "保存设置" else "设置已保存",
                dirty && !vm.busy && (!settings.enabled || hasKey),
            ) {
                save(settings, key.takeIf { it.isNotBlank() }) { key = "" }
            }
        },
    ) {
        Tile {
            RowSwitch("AI 综合分析", settings.enabled, "结合身体状态调整当天安排") {
                settings = settings.copy(enabled = it)
            }
        }
        Label("文本模型 · ${GoClient.MODEL}。关闭后保留本机记录和基础排程。")
        SectionTitle("系统提示词")
        Tile {
            for (task in PromptTask.entries) {
                Item(
                    task.title,
                    if (saved.prompt(task) == task.defaults) "使用默认提示词"
                    else "已自定义 · ${saved.prompt(task).length} 字",
                    icon =
                        if (task == PromptTask.ANALYSE) DayIcons.AutoAwesome else DayIcons.Vitality,
                    end = "编辑",
                    onClick = { editing = task },
                )
            }
        }
        SectionTitle("连接模型")
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            label = { Text(if (d.hasKey) "更换 API Key" else "OpenCode Go API Key") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        if (settings.enabled && !hasKey) Label("先输入密钥再保存，才能发送分析请求。", color = palette.error)
        if (d.hasKey) Label("密钥已保存在本机。留空沿用现有密钥。")
        SectionTitle("自动分析范围")
        Label("开启综合分析后，会发送相对时间、时段类型、工作与休息偏好、执行次数、提示词和适用知识。以下三类摘要可以单独关闭。")
        Tile {
            RowSwitch("手环与运动", settings.health, "睡眠、心率、压力、活动和消耗") {
                settings = settings.copy(health = it)
            }
            RowSwitch("用屏与播放", settings.exposure, "手机、推算的电脑使用和音乐时长") {
                settings = settings.copy(exposure = it)
            }
            RowSwitch("体感、饮食与效果", settings.journal, "本人记录、食物、饮水节奏和效果反馈") {
                settings = settings.copy(journal = it)
            }
        }
        Label(
            "三类都开启时，自动分析可参考相似时段的汇总统计。在「记一下」点 AI 理解时单独确认发送短句。自动分析会使用你勾选的记录。不要把个人身份信息写进提示词。服务方的数据留存规则按所用模型而定。"
        )
        Tile {
            Item("查看综合分析请求", end = if (preview) "收起" else "预览", onClick = { preview = !preview })
        }
        if (preview) {
            var value by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(settings) {
                value =
                    withContext(Dispatchers.IO) {
                        synchronized(vm.app.engine) { vm.app.engine.analysis.preview(settings) }
                    } ?: "等待本机收集今天的记录"
            }
            Label("按当前选项生成，预览不会发送请求。")
            SelectionContainer { Label(value ?: "准备中…") }
        }
        if (d.hasKey) {
            if (saved.enabled) {
                OutlinedButton(
                    onClick = {
                        vm.run(close = false) {
                            vm.app.engine.refresh(forceAI = true)
                            Outcome()
                        }
                    },
                    enabled = !vm.busy && !vm.ai.pending && !dirty,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (vm.ai.pending) "正在分析" else "重新分析现在的状态")
                }
                vm.ai.message?.let { Label(it, color = palette.error) }
            }
            TextButton(
                onClick = { save(saved.copy(enabled = false), "") { key = "" } },
                enabled = !vm.busy,
            ) {
                Text("删除密钥并停用 AI", color = palette.error)
            }
        }
    }
    editing?.let { task ->
        PromptEditor(task, saved.prompt(task), vm.busy, { editing = null }) { text ->
            val draft = settings.withPrompt(task, text)
            save(saved.withPrompt(task, text)) {
                settings = draft
                editing = null
            }
        }
    }
}

@Composable
private fun PromptEditor(
    task: PromptTask,
    original: String,
    busy: Boolean,
    close: () -> Unit,
    save: (String) -> Unit,
) {
    var text by remember(task) { mutableStateOf(original) }
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = palette.background) {
            Column(
                Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        task.title,
                        Modifier.weight(1f),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    TextButton(onClick = close) { Text("取消") }
                }
                Label("这段话会作为系统提示词发送。可以自由调整语气和侧重点，数据格式由日序提供。")
                OutlinedTextField(
                    text,
                    { text = it },
                    modifier = Modifier.fillMaxWidth().weight(1f).testTag("system-prompt"),
                    shape = RoundedCornerShape(18.dp),
                    label = { Text("系统提示词") },
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { text = task.defaults }) { Text("恢复默认") }
                    Spacer(Modifier.weight(1f))
                    Label("${text.length} 字")
                }
                WideButton("保存提示词", text.isNotBlank() && text.trim() != original && !busy) {
                    save(text)
                }
            }
        }
    }
}
