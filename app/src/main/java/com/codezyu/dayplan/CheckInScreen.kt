package com.codezyu.dayplan

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun EntryTile(vm: Assistant, showDrink: Boolean = true) {
    val amount = vm.data?.profile?.quickWaterMl
    Tile {
        Item("记一下", "饮食、感受或日程变化", DayIcons.EditCalendar, onClick = { vm.show(Panel.CHECKIN) }) {
            if (!showDrink) return@Item
            FilledTonalButton(
                onClick = {
                    if (amount == null) vm.drinkPrompt = DrinkPrompt() else vm.quickWater(amount)
                },
                enabled = !vm.busy,
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) {
                Icon(DayIcons.Drop, null, Modifier.size(17.dp))
                Spacer(Modifier.width(3.dp))
                Text(drinkButton(amount), fontSize = 14.sp, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun CheckInScreen(vm: Assistant, d: Dashboard, scheduleFirst: Boolean = false) {
    val journal = vm.board?.journal
    if (journal == null) {
        PanelPage("记一下", vm) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        return
    }
    var field by remember { mutableStateOf(TextFieldValue()) }
    val text = field.text
    val focus = remember { FocusRequester() }
    var revised by remember(text, journal.revision) { mutableStateOf<CheckIn?>(null) }
    val settings = vm.ai.settings
    val input =
        remember(
            text,
            journal.revision,
            d.calendarToday.changes,
            d.calendarTomorrow.changes,
            d.profile,
            vm.now.toLocalDate(),
        ) {
            DailyInput.parse(
                text,
                vm.now.toLocalDate(),
                d.profile,
                { day ->
                    if (day == d.calendarTomorrow.plan.date) d.calendarTomorrow.changes
                    else d.calendarToday.changes
                },
                journal.active.map { it.change.kind }.toSet(),
                journal.lastUnknownDrink?.id,
            )
        }
    val draft = revised ?: input.local
    var omitted by remember(text) { mutableStateOf(emptySet<java.time.LocalDate>()) }
    val edits = input.edits.filterNot { it.date in omitted }
    val future =
        listOfNotNull(draft.drinkMinute, draft.offlineEnd).any {
            it > vm.now.toLocalTime().minuteOfDay()
        }
    val emergency =
        draft.feelings.any {
            !it.resolved && (it.kind == Feeling.CHEST || it.kind == Feeling.BREATH)
        }
    val kb = LocalSoftwareKeyboardController.current
    var running by remember { mutableStateOf(false) }
    var message by remember(text) { mutableStateOf<String?>(null) }
    var fromModel by remember(text) { mutableStateOf(false) }
    var preview by remember(text) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val meaning =
        remember(input.observation, journal.revision, settings, vm.followUp) {
            InputMeaning(input.observation, journal, settings.journal, vm.followUp)
        }
    val client = remember { GoClient() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    PanelPage(
        if (scheduleFirst) "临时调整" else "记一下",
        vm,
        footer = {
            WideButton(
                when {
                    edits.isEmpty() -> "确认记录"
                    !draft.empty -> "确认记录并调整日程"
                    else -> "确认调整"
                },
                (!draft.empty || edits.isNotEmpty()) && !future && !running && !vm.busy,
            ) {
                kb?.hide()
                if (edits.isNotEmpty())
                    vm.run(
                        onSaved = {
                            vm.refreshSources()
                            vm.tab = if (draft.empty) 1 else 2
                            vm.preview = edits.first().date != vm.now.toLocalDate()
                        }
                    ) {
                        vm.app.engine.saveInput(edits, draft)
                    }
                else vm.saveReport(draft)
            }
        },
    ) {
        if (vm.followUp != null)
            Tile { Item("补充这条信息", vm.followUp.orEmpty(), DayIcons.AutoAwesome) }
        OutlinedTextField(
            field,
            {
                field = it
                vm.error = null
            },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("check-in"),
            placeholder = { Text(if (scheduleFirst) "比如明天休假，或今晚加班到九点半" else "刚吃了碗面，有点困，今晚加班到九点半") },
            enabled = !running,
            minLines = 1,
            maxLines = 4,
            shape = RoundedCornerShape(18.dp),
        )
        if (future) Label("只能更正今天已经发生的时段。", color = palette.error)
        if (emergency) UrgentHint()
        if (edits.isNotEmpty()) {
            Tile {
                for (edit in edits) {
                    PreviewLine(
                        if (edit.date == vm.now.toLocalDate()) "今天" else "明天",
                        edit.summary,
                        running,
                    ) {
                        omitted = omitted + edit.date
                        vm.error = null
                    }
                }
            }
        }
        if (input.observation.isNotBlank()) {
            if (!draft.empty) {
                if (fromModel)
                    SectionTitle("AI 识别结果") {
                        TextButton(
                            onClick = {
                                revised = null
                                message = null
                                fromModel = false
                            }
                        ) {
                            Text("用本机结果")
                        }
                    }
                DraftSummary(
                    draft,
                    journal,
                    running,
                    settings.enabled && settings.journal && d.hasKey,
                ) {
                    revised = it
                }
            }
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            message?.let { Label(it, color = palette.primary) }
            if (!running && !emergency && d.hasKey) {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        if (!preview) {
                            kb?.hide()
                            preview = true
                        } else {
                            kb?.hide()
                            running = true
                            message = null
                            scope.launch {
                                try {
                                    val result =
                                        withContext(Dispatchers.IO) {
                                            val key = vm.app.store.key() ?: return@withContext null
                                            val request =
                                                client.request(
                                                    settings,
                                                    PromptTask.UNDERSTAND,
                                                    meaning.payload,
                                                )
                                            client.complete(key, request)?.let(meaning::parse)
                                        }
                                    if (
                                        vm.ai.settings == settings &&
                                            vm.board?.journal?.revision == journal.revision
                                    ) {
                                        if (result != null && !result.data.empty) {
                                            revised = result.data
                                            fromModel = true
                                            message = result.question ?: "可以修改输入或移除不准确的项目。"
                                        } else message = result?.question ?: "没有识别出可用记录，已保留本机结果。"
                                    } else message = "记录已变化，请重新识别。"
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: GoFailure) {
                                    message = e.hint + "。本机结果仍可用。"
                                } catch (_: Exception) {
                                    message = "暂时无法连接 AI，本机结果仍可用。"
                                } finally {
                                    running = false
                                    preview = false
                                }
                            }
                        }
                    },
                ) {
                    Text(if (preview) "确认发送给 OpenCode Go" else "让 AI 补充识别")
                }
                if (preview) {
                    Label("仅发送以下脱敏文字和已授权的相关记录，日程调整在本机处理。")
                    SelectionContainer { Label(meaning.payload.getString("text")) }
                    var full by remember { mutableStateOf(false) }
                    TextButton({ full = !full }) { Text(if (full) "收起" else "查看完整发送内容") }
                    if (full) SelectionContainer { Label(meaning.payload.toString(2)) }
                    TextButton(onClick = { preview = false }) { Text("取消发送") }
                }
            }
            if (draft.empty && !running) {
                Label("暂时没有识别到记录。可换个说法，或直接把这句话作为体感记下。")
                val short = InputMeaning.redact(input.observation)
                TextButton(
                    onClick = {
                        revised =
                            CheckIn(
                                feelings = listOf(FeelingChange(Feeling.OTHER, subject = short))
                            )
                    }
                ) {
                    Text("记为本人感受")
                }
            }
            if (settings.enabled && settings.journal) Label("保存后，确认的记录将参与 AI 分析。")
        }
        if (text.isBlank()) {
            Label("饮食、感受和日程可以写在一起，确认后再保存。")
            val examples =
                if (scheduleFirst) listOf("明天休假", "今晚加班到九点半", "下午三点到四点开会")
                else listOf("刚喝了 300 毫升水", "有点困", "明天休假")
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                for (example in examples) SuggestionChip(
                    onClick = {
                        field = TextFieldValue(example, TextRange(example.length))
                        focus.requestFocus()
                    },
                    label = { Text(example) },
                )
            }
            if (scheduleFirst) ScheduleEntries(vm, d)
            else TextButton({ vm.show(Panel.ASK) }) { Text("管理已有调整和休假") }
        }
    }
}

@Composable
internal fun UrgentHint() {
    Label("如果突发胸口紧压样疼痛或呼吸困难，请立即寻求急救，中国大陆可拨 120。不要等待 AI 回复。", color = palette.error)
}

@Composable
private fun PreviewLine(category: String, value: String, locked: Boolean, remove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Label(category, color = palette.primary)
        Text(value, Modifier.weight(1f), fontSize = 15.sp)
        TextButton(remove, enabled = !locked) { Text("移除") }
    }
}

@Composable
private fun DraftSummary(
    value: CheckIn,
    journal: Journal,
    locked: Boolean,
    analyseFood: Boolean,
    change: (CheckIn) -> Unit,
) {
    val target = journal.meals.firstOrNull { it.id == value.replacesMeal }
    Tile {
        value.feelings.forEach { f ->
            PreviewLine("感受", f.label, locked) { change(value.copy(feelings = value.feelings - f)) }
        }
        if (value.foods.isNotEmpty() || value.energy != null) {
            Item(
                value.foodDescription,
                listOfNotNull(
                        value.energy?.text ?: if (analyseFood) "确认后由 AI 逐餐估算" else "仅记食物，未开启饮食分析",
                        value.energy?.origin?.label,
                        value.energy
                            ?.missing
                            ?.takeIf { it.isNotEmpty() }
                            ?.joinToString("、", prefix = "未计入："),
                        value.energy?.basis?.ifBlank { null },
                    )
                    .joinToString(" · "),
            ) {
                TextButton(
                    enabled = !locked,
                    onClick = {
                        change(
                            value.copy(
                                foods = emptyList(),
                                parts = emptyList(),
                                energy = null,
                                replacesMeal = null,
                                meal = "",
                            )
                        )
                    },
                ) {
                    Text("移除")
                }
            }
            if (target != null)
                Item(
                    "将更正这一餐",
                    target.data.foods.joinToString("、"),
                    end = "取消更正",
                    onClick = { if (!locked) change(value.copy(replacesMeal = null)) },
                )
            else if (journal.meals.isNotEmpty()) {
                var corrections by remember(value.foods) { mutableStateOf(false) }
                TextButton(onClick = { corrections = !corrections }, enabled = !locked) {
                    Text(if (corrections) "收起更正" else "更正之前的一餐")
                }
                if (corrections)
                    journal.meals.take(3).forEach { row ->
                        Item(
                            if (row.data.mealParts.size > 1)
                                "更正 ${value.meal.takeIf{n->row.data.mealParts.any{p->p.name==n}}?: "整条餐食"}"
                            else "更正 ${row.ms.localClock()} 的餐食",
                            row.data.foods.joinToString("、"),
                            onClick = {
                                if (!locked)
                                    change(
                                        value.copy(
                                            replacesMeal = row.id,
                                            meal = value.meal.ifBlank { row.data.meal },
                                        )
                                    )
                            },
                        )
                    }
            }
        }
        if (value.drinkUnknown)
            Item(value.drinkTime + "已喝水", "只更新时间，不增加毫升数") {
                TextButton(
                    enabled = !locked,
                    onClick = { change(value.copy(drinkUnknown = false, drinkMinute = null)) },
                ) {
                    Text("移除")
                }
            }
        value.offlineMinutes?.let {
            Item(value.offlineText, "只修正用屏估计，保留工时") {
                TextButton(
                    enabled = !locked,
                    onClick = { change(value.copy(offlineMinutes = null, offlineEnd = null)) },
                ) {
                    Text("移除")
                }
            }
        }
        value.waterMl?.let {
            Item(value.drinkTime + "饮水 $it 毫升") {
                TextButton(
                    enabled = !locked,
                    onClick = {
                        change(value.copy(waterMl = null, replacesDrink = null, drinkMinute = null))
                    },
                ) {
                    Text("移除")
                }
            }
        }
        if (value.waterMl != null && journal.lastUnknownDrink != null)
            RowSwitch(
                "补上一次饮水量",
                value.replacesDrink != null,
                "保留 ${journal.lastUnknownDrink.data.drinkMinute?.clock()?:journal.lastUnknownDrink.ms.localClock()} 的饮水时间，不另算一次。",
            ) {
                if (!locked)
                    change(
                        value.copy(
                            replacesDrink = if (it) journal.lastUnknownDrink.id else null,
                            drinkMinute = null,
                        )
                    )
            }
        value.preferences.forEach { pref ->
            Item(pref, "当前意愿") {
                TextButton(
                    enabled = !locked,
                    onClick = { change(value.copy(preferences = value.preferences - pref)) },
                ) {
                    Text("移除")
                }
            }
        }
    }
}

private fun Long.localClock() =
    Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalTime().minuteOfDay().clock()

@Composable
internal fun JournalRows(vm: Assistant, journal: Journal) {
    if (journal.active.isNotEmpty()) {
        SectionTitle("最近报告的感受")
        Tile {
            for (entry in journal.active) {
                val f = entry.change
                Item(f.label, "${entry.ms.localClock()} 记录") {
                    TextButton(
                        enabled = !vm.busy,
                        onClick = {
                            vm.saveReport(
                                CheckIn(feelings = listOf(f.copy(degree = Degree.CLEARED))),
                                false,
                            )
                        },
                    ) {
                        Text(if (f.kind == Feeling.ALERT) "结束记录" else "已缓解")
                    }
                }
            }
        }
    }
    var all by remember(journal.today.size) { mutableStateOf(false) }
    SectionTitle("今天的补充记录") {
        if (journal.today.size > 2)
            TextButton({ all = !all }) { Text(if (all) "收起" else "查看全部 ${journal.today.size} 条") }
    }
    val assessed =
        journal.assessedMeals(vm.ai.review?.takeIf { it.day == vm.board?.plan?.date }?.result)
    Tile {
        for (e in if (all) journal.today else journal.today.take(2)) key(e.id) {
            val item = e.data
            val estimates = assessed.filter { it.input.event.id == e.id }
            val details =
                estimates.mapNotNull { m -> m.estimate?.basis?.let { m.input.title + " · " + it } }
            val canExpand = details.isNotEmpty() || !item.energy?.basis.isNullOrBlank()
            var expanded by remember(e.id, item.energy) { mutableStateOf(false) }
            val meta =
                listOfNotNull(
                        e.ms.localClock(),
                        item.energy?.text,
                        item.energy?.origin?.label,
                        item.energy
                            ?.missing
                            ?.takeIf { it.isNotEmpty() }
                            ?.joinToString("、", prefix = "未计入："),
                        item.energy?.basis?.takeIf { expanded && it.isNotBlank() },
                        estimates
                            .filter { it.estimate != null }
                            .takeIf { it.isNotEmpty() }
                            ?.joinToString("\n") { it.line },
                        details.takeIf { expanded && it.isNotEmpty() }?.joinToString("\n"),
                    )
                    .joinToString(" · ")
            Item(
                (if (item.replacesDrink != null) "补充水量 · "
                else if (item.replacesMeal != null) "更正餐食 · " else "") + item.title,
                meta,
                onClick =
                    if (canExpand) {
                        { expanded = !expanded }
                    } else null,
            ) {
                Column {
                    if (canExpand)
                        TextButton(onClick = { expanded = !expanded }) {
                            Text(if (expanded) "收起" else "依据")
                        }
                    TextButton(enabled = !vm.busy, onClick = { vm.undoReport(e.id) }) { Text("撤销") }
                }
            }
        }
    }
}
