package com.codezyu.dayplan

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CheckInScreen(vm: Assistant, d: Dashboard) {
    val journal = vm.board?.journal ?: return
    var text by remember { mutableStateOf("") }
    var revised by remember(text, journal.revision) { mutableStateOf<CheckIn?>(null) }
    val settings = vm.ai.settings
    val local =
        remember(text, journal.revision) {
            CheckInParser.parse(
                text,
                journal.active.map { it.change.kind }.toSet(),
                journal.lastUnknownDrink?.id,
            )
        }
    val draft = revised ?: local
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
        remember(text, journal.revision, settings, vm.followUp) {
            InputMeaning(text, journal, settings.journal, vm.followUp)
        }
    val client = remember { GoClient() }
    val request =
        remember(meaning) { client.request(settings, PromptTask.UNDERSTAND, meaning.payload) }
    val tomorrow = "明天" in text || "明日" in text || "明晚" in text
    val target = if (tomorrow) d.calendarTomorrow else d.calendarToday
    val edit =
        if (text.isBlank() || !draft.empty) null
        else IntentParser.parse(text, vm.now.toLocalDate(), d.profile, target.changes)
    PanelPage(
        "记一下",
        vm,
        footer = {
            WideButton(
                if (edit != null) "确认调整" else "确认记录",
                (!draft.empty || edit != null) && !future && !running && !vm.busy,
            ) {
                kb?.hide()
                if (edit != null)
                    vm.run(
                        onSaved = {
                            vm.tab = 1
                            vm.preview = tomorrow
                        }
                    ) {
                        vm.app.engine.change(edit)
                    }
                else vm.saveReport(draft)
            }
        },
    ) {
        if (vm.followUp != null)
            Tile { Item("补充这条信息", vm.followUp.orEmpty(), DayIcons.AutoAwesome) }
        else Label("说说当前感受、刚吃喝的东西或日程变化。可以把感受和饮食写在一起。")
        OutlinedTextField(
            text,
            {
                text = it
                vm.error = null
            },
            modifier = Modifier.fillMaxWidth().testTag("check-in"),
            placeholder = { Text("今晚吃了什么？现在感觉怎么样？") },
            enabled = !running,
            minLines = 3,
            maxLines = 6,
            shape = RoundedCornerShape(18.dp),
        )
        if (future) Label("只能更正今天已经发生的时段。", color = palette.error)
        if (emergency) UrgentHint()
        if (edit != null) {
            Tile { Item("调整日程", edit.summary, DayIcons.EditCalendar) }
        } else if (text.isNotBlank()) {
            if (!draft.empty) {
                SectionTitle(if (fromModel) "AI 识别结果" else "确认这次记录") {
                    if (fromModel)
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
                    Text(if (preview) "确认发送给 OpenCode Go" else "用 AI 理解和估算")
                }
                if (preview) {
                    Label("下面是本次将发送的文字和关联记录。请核对并移除不想分享的内容。")
                    SelectionContainer { Label(meaning.payload.toString(2)) }
                    TextButton(onClick = { preview = false }) { Text("取消发送") }
                }
            } else if (!d.hasKey) Label("当前使用本机识别。可在「档案 → OpenCode Go」配置 AI 理解和餐食估算。")
            if (draft.empty && !running) {
                Label("暂时没有识别到记录。可换个说法，或直接把这句话作为体感记下。")
                val short = InputMeaning.redact(text)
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
            if (settings.enabled && settings.journal) Label("保存后，提取的记录会参与 AI 综合分析。原输入框内容不会单独保存。")
        }
        if (text.isBlank()) {
            SectionTitle("试试这样说")
            Tile {
                listOf(
                        "今晚吃了一碗米饭和两个鸡蛋，现在有点恶心",
                        "有点饿，能等到晚饭，眼睛也有点酸",
                        "刚喝了 300 毫升水",
                        "我感觉有点恶心",
                        "刚喝过水",
                        "今天很清醒，刚才 45 分钟是线下会议",
                        "今晚加班到九点半",
                    )
                    .forEach { example -> Item(example, onClick = { text = example }) }
            }
            if (journal.today.isNotEmpty()) JournalRows(vm, journal)
        }
    }
}

@Composable
internal fun UrgentHint() {
    Label("如果突发胸口紧压样疼痛或呼吸困难，请立即寻求急救，中国大陆可拨 120。不要等待 AI 回复。", color = palette.error)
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
            else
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
        value.feelings.forEach { f ->
            Item(f.label, "本人感受") {
                TextButton(
                    enabled = !locked,
                    onClick = { change(value.copy(feelings = value.feelings - f)) },
                ) {
                    Text("移除")
                }
            }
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
    SectionTitle("今天的补充记录")
    val assessed =
        journal.assessedMeals(vm.ai.review?.takeIf { it.day == vm.board?.plan?.date }?.result)
    Tile {
        for (e in journal.today) {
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
