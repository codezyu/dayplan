package com.codezyu.dayplan

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter

private fun BodyDomain.icon() =
    when (id) {
        "EYES" -> DayIcons.Eyes
        "MIND" -> DayIcons.Mind
        "EARS" -> DayIcons.Ear
        "HEART" -> DayIcons.Heart
        "EXERCISE" -> DayIcons.DirectionsWalk
        "POSTURE" -> DayIcons.Spa
        "SLEEP" -> DayIcons.Bedtime
        "WATER" -> DayIcons.Drop
        "OUTSIDE" -> DayIcons.WbSunny
        else -> DayIcons.Restaurant
    }

internal fun BodyDomain.shortName() =
    when (id) {
        "HEART" -> "心率"
        "EXERCISE" -> "体力"
        "POSTURE" -> "肩颈"
        "SLEEP" -> "睡眠"
        "WATER" -> "水分"
        "FUEL" -> "能量"
        "OUTSIDE" -> "环境"
        else -> name
    }

@Composable
internal fun StepButton(vm: Assistant, d: Dashboard, step: SuggestedStep) {
    val done = d.responses[step.key] == Response.DONE
    val water = step.kind == ActionKind.WATER
    val day = d.calendarToday.plan.date
    val amount = d.profile.quickWaterMl
    val label =
        when {
            done -> "✓ 已完成"
            water -> drinkButton(amount)
            else -> "标记完成"
        }
    TextButton(
        onClick = {
            if (water && amount == null) vm.drinkPrompt = DrinkPrompt(day, step.key)
            else
                vm.run(close = false, onSaved = { vm.refreshSources() }) {
                    vm.app.engine.respond(
                        day,
                        step.key,
                        Response.DONE,
                        waterMl = if (water) amount else null,
                    )
                }
        },
        modifier = Modifier.semantics { stateDescription = if (done) "已完成" else "未完成" },
        contentPadding = PaddingValues(horizontal = 4.dp),
        enabled = !done && !vm.busy,
    ) {
        Text(label, fontSize = 14.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BodyOverview(
    vm: Assistant,
    d: Dashboard,
    board: DailyBoard,
    minute: Int = vm.now.offsetFrom(board.plan.date),
    entry: @Composable (hasDrinkAction: Boolean) -> Unit = {},
) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var showAnalysis by rememberSaveable { mutableStateOf(false) }
    val current = vm.ai.activeReview(board, minute)
    val review = current?.takeIf { it.result.canSchedule }
    val domains =
        board.body.domains +
            if (board.outside != null)
                listOf(BodyDomain("OUTSIDE", "室外环境", Priority.UNKNOWN, "", "", "", "E01"))
            else emptyList()
    val cards =
        domains.associate { part ->
            val display = vm.ai.display(board, d.insight.today, part)
            part.id to if (current == null) display.copy(current = false) else display
        }
    val lines = vm.ai.adviceLines(board, cards.values.toList(), minute)
    val steps = review?.steps().orEmpty().associateBy { it.domain }
    val actions = lines.groupBy { it.target }
    val arranged =
        cards.values.sortedBy { display ->
            when (display.domain.id) {
                "MIND" -> 0
                "WATER" -> 1
                "FUEL" -> 2
                else -> 3
            }
        }
    entry(
        steps["MAIN"]?.kind == ActionKind.WATER ||
            lines.any { steps[it.source.finding.domain]?.kind == ActionKind.WATER }
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 510.dp) 3 else 2
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (row in arranged.chunked(columns)) Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (display in row) {
                    val part = display.domain
                    val tips = actions[part.id].orEmpty()
                    val amount =
                        when (part.id) {
                            "WATER" -> board.water.display?.let { "$it 毫升" }
                            "FUEL" -> board.energy.display?.let { "$it 千卡" }
                            else -> null
                        }
                    val goal =
                        when (part.id) {
                            "WATER" -> board.waterProgress(d.profile.waterGoalMl)
                            "FUEL" -> board.energy.foodProgress(d.profile.foodLimitKcal)
                            else -> null
                        }
                    val label = if (display.current) display.headline else display.reading.summary
                    Tile(
                        Modifier.weight(1f).fillMaxHeight().clickable {
                            selected = tips.firstOrNull()?.source?.finding?.domain ?: part.id
                        }
                    ) {
                        Column(
                            Modifier.fillMaxSize().padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    part.icon(),
                                    null,
                                    Modifier.size(18.dp),
                                    tint = palette.primary,
                                )
                                Text(
                                    part.shortName(),
                                    Modifier.weight(1f),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Icon(
                                    DayIcons.ChevronRight,
                                    null,
                                    Modifier.size(14.dp),
                                    tint = palette.onSurfaceVariant,
                                )
                            }
                            Text(
                                amount ?: label,
                                fontSize = 16.sp,
                                lineHeight = 21.sp,
                                fontWeight = FontWeight.Bold,
                                color = palette.primary,
                            )
                            if (goal != null) Label(goal)
                            if (
                                amount != null && display.current && goal == null && label != amount
                            )
                                Label(label)
                            for (tip in tips) {
                                val step = steps[tip.source.finding.domain]
                                val done = step != null && d.responses[step.key] == Response.DONE
                                if (!done) {
                                    val prefix = tip.whenText?.let { "$it  " }.orEmpty()
                                    Text(
                                        prefix + tip.text,
                                        fontSize = 14.sp,
                                        lineHeight = 20.sp,
                                        maxLines = 3,
                                        overflow =
                                            androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    )
                                }
                                if (step != null) {
                                    if (tip == tips.last()) Spacer(Modifier.weight(1f))
                                    StepButton(vm, d, step)
                                }
                            }
                        }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    if (review != null) {
        val extra = lines.filter { it.target !in cards }
        for (line in extra) Tile {
            Item(line.title, line.text, onClick = { selected = line.source.finding.domain })
            steps[line.source.finding.domain]?.let { StepButton(vm, d, it) }
        }
        val result = review.result
        val main = steps["MAIN"]
        val repeated =
            lines.any { steps[it.source.finding.domain]?.key == main?.key && main != null }
        if (main != null && !repeated)
            Tile {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clickable { showAnalysis = true },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(main.text, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        Label("依据", color = palette.primary)
                    }
                    StepButton(vm, d, main)
                }
            }
        for (hold in result.hold) Label(hold.label)
        result.question?.let { question ->
            Tile { Item(question, end = "补充", onClick = { vm.show(Panel.CHECKIN, question) }) }
        }
    }
    if (showAnalysis && review != null) {
        ModalBottomSheet(
            onDismissRequest = { showAnalysis = false },
            containerColor = palette.background,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                ResultCard(vm, review, onQuestion = { showAnalysis = false })
            }
        }
    }
    val chosen = lines.firstOrNull { it.source.finding.domain == selected }
    val card = cards[chosen?.target ?: selected]
    if (card != null) {
        BodySheet(vm, card, board, chosen) { selected = null }
    } else if (chosen != null) {
        ModalBottomSheet(onDismissRequest = { selected = null }, containerColor = palette.surface) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SectionTitle(chosen.title)
                Text(chosen.text, fontSize = 18.sp, lineHeight = 26.sp)
                Label(chosen.source.finding.reason)
                TextButton({
                    selected = null
                    vm.show(Panel.ADVICE)
                }) {
                    Text("建议配置")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BodySheet(
    vm: Assistant,
    display: BodyDisplay,
    board: DailyBoard,
    line: AdviceLine?,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val part = display.domain
    val judged = display.judged
    val history = remember(board.history, part.id) { board.history.changesFor(part.id) }
    ModalBottomSheet(
        onDismissRequest = close,
        containerColor = palette.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Glyph(part.icon(), 44)
                Column {
                    Text(part.name, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(
                        display.headline,
                        color = palette.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    judged?.let {
                        Label(
                            (if (display.current) "分析于 " else "上次判断 · ") +
                                it.timeText(board.plan.date)
                        )
                    }
                }
            }
            val suggestion =
                line?.text
                    ?: judged?.finding?.takeIf { it.actionable && !display.current }?.suggestion
            if (!suggestion.isNullOrBlank()) {
                if (!display.current && line?.current != true && judged != null)
                    Label("当时的建议 · ${judged.timeText(board.plan.date)}")
                else line?.whenText?.let { Label("$it 建议") }
                Text(
                    suggestion,
                    Modifier.fillMaxWidth()
                        .background(palette.primaryContainer, RoundedCornerShape(14.dp))
                        .padding(15.dp),
                    color = palette.onPrimaryContainer,
                    lineHeight = 22.sp,
                )
                if (line?.source?.finding?.adviceTitle != null) Label(line.source.finding.reason)
                if (line != null) {
                    val step =
                        vm.ai.review?.steps()?.firstOrNull {
                            it.domain == line.source.finding.domain
                        }
                    val d = vm.data
                    if (step != null && d != null) StepButton(vm, d, step)
                }
            }
            if (judged != null) {
                val finding = judged.finding
                SectionTitle(if (display.current) "判断依据" else "当时的依据")
                finding.confidence?.let { Label("AI 估计 · ${it.label}") }
                if (finding.reason.isNotBlank())
                    Text(finding.reason, fontSize = 15.sp, lineHeight = 23.sp)
                if (finding.detail.isNotBlank()) Label("仍不确定 · " + finding.detail)
            }
            SectionTitle("今日记录")
            Text(display.reading.detail, fontSize = 15.sp, lineHeight = 23.sp)
            if (part.id == "FUEL")
                MealBreakdown(board, vm.ai.review?.takeIf { it.day == board.plan.date }?.result)
            if (part.id == "WATER") DrinkDetails(board)
            if (part.id == "MIND") {
                val today = vm.data?.calendarToday
                if (today != null) {
                    SectionTitle("修正今日精神状态")
                    Segments(Energy.entries.map { it.label }, today.changes.energy.ordinal) { index
                        ->
                        vm.run(close = false, onSaved = close) {
                            vm.app.engine.change(
                                Edit(
                                    today.plan.date,
                                    today.changes.copy(energy = Energy.entries[index]),
                                    "今日节奏已更新",
                                )
                            )
                        }
                    }
                }
            }
            val settingsDisabled = !vm.ai.settings.enabled || !vm.ai.settings.inScope(part.id)
            if (display.reading.missing || part.id == "HEART" || part.id == "EARS") {
                TextButton({
                    close()
                    vm.show(Panel.SOURCES)
                }) {
                    Text("查看数据来源")
                }
            }
            if (settingsDisabled || vm.ai.message != null) {
                TextButton({
                    close()
                    vm.show(Panel.AI)
                }) {
                    Text(if (settingsDisabled) "设置 AI 分析范围" else "查看连接和重试")
                }
            }
            if (history.isNotEmpty()) {
                SectionTitle("近期状态变化")
                for ((row, label) in history) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        Label(
                            row.date.format(DateTimeFormatter.ofPattern("MM/dd")) +
                                "  " +
                                row.minute.clock()
                        )
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            if (row.date != judged?.day || row.minute != judged.minute)
                                row.measurement(part.id)?.let { Label(it) }
                        }
                    }
                }
            }
            vm.app.knowledge.cards[part.evidence]?.let { card ->
                SectionTitle("参考依据")
                Label(card.claim + " " + card.limit)
                TextButton(
                    onClick = {
                        runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(card.url))
                                )
                            }
                            .onFailure { vm.say("未找到可以打开链接的应用") }
                    }
                ) {
                    Text(card.source + " ↗")
                }
            }
        }
    }
}
