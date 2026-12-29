package com.codezyu.dayplan

import org.json.JSONArray
import org.json.JSONObject

/** A rule describes a question for the same AI turn, never a local health decision. */
internal enum class AdviceSource(val label: String) {
    PLAN("日程与作息"),
    JOURNAL("饮食、饮水和感受"),
    HEALTH("手环与活动"),
    EXPOSURE("用屏与聆听"),
    OUTSIDE("室外环境");

    fun sharedBy(settings: AiSettings) =
        when (this) {
            PLAN -> true
            JOURNAL -> settings.journal
            HEALTH -> settings.health
            EXPOSURE -> settings.exposure
            OUTSIDE -> settings.environment
        }
}

internal enum class AdviceTrigger(val label: String) {
    MODEL("AI 判断"),
    PERIOD("每天时段"),
    BLOCK("跟随日程"),
}

internal data class AdviceWindow(val start: Int, val end: Int)

internal data class AdviceRule(
    val name: String = "",
    val enabled: Boolean = true,
    val trigger: AdviceTrigger = AdviceTrigger.MODEL,
    val condition: String = "",
    val start: Int = 0,
    val end: Int = 0,
    val block: Kind? = null,
    val before: Int = 0,
    val sources: Set<AdviceSource> = setOf(AdviceSource.PLAN),
    val output: String = "",
    val target: String? = null,
    val notify: Boolean = false,
) {
    val targetName
        get() = target?.let(AI_DOMAINS::get) ?: "独立建议"

    val timing
        get() =
            when (trigger) {
                AdviceTrigger.MODEL -> trigger.label
                AdviceTrigger.PERIOD -> "${start.clock()} – ${end.clock()}"
                AdviceTrigger.BLOCK ->
                    block?.label.orEmpty() + if (before == 0) "期间" else "前 $before 分钟起"
            }

    fun available(settings: AiSettings) =
        sources.all { it.sharedBy(settings) } && (target == null || settings.inScope(target))

    /** A configured time makes this question eligible, not an instruction to send a reminder. */
    fun windows(plan: Plan): List<AdviceWindow> =
        when (trigger) {
            AdviceTrigger.MODEL -> listOf(AdviceWindow(0, DAY))
            AdviceTrigger.PERIOD ->
                if (start < end) listOf(AdviceWindow(start, end))
                else if (start > end) listOf(AdviceWindow(0, end), AdviceWindow(start, DAY))
                else emptyList()
            AdviceTrigger.BLOCK ->
                plan.blocks
                    .filter { it.kind == block }
                    .map { AdviceWindow((it.start - before).coerceAtLeast(0), it.end) }
        }

    fun json() =
        JSONObject()
            .put("name", name)
            .put("enabled", enabled)
            .put("trigger", trigger.name)
            .put("condition", condition)
            .put("start", start)
            .put("end", end)
            .put("block", block?.name)
            .put("before", before)
            .put("sources", JSONArray(sources.map { it.name }))
            .put("output", output)
            .put("target", target)
            .put("notify", notify)

    companion object {
        // An editable example. There is no hard-coded mealtime, lead time, menu, or portion.
        val examples =
            listOf(
                AdviceRule(
                    name = "下一餐怎么吃",
                    condition = "根据用餐安排、今天已吃的食物和感受，判断是否要提前选下一餐。餐次已吃过时不要重复推荐。还早时可安排临近用餐再评估。",
                    sources = setOf(AdviceSource.PLAN, AdviceSource.JOURNAL),
                    output = "给一套能直接点单或准备的搭配，写清是哪一餐、具体食物和大致家常份量。尊重饮食限制和当前感受。若更适合暂缓，告诉我现在怎么做、何时再看。",
                    target = "FUEL",
                )
            )

        fun read(o: JSONObject) =
            AdviceRule(
                name = o.getString("name"),
                enabled = o.optBoolean("enabled", true),
                trigger = AdviceTrigger.valueOf(o.getString("trigger")),
                condition = o.optString("condition"),
                start = o.optInt("start"),
                end = o.optInt("end"),
                block = o.textOrNull("block")?.let(Kind::valueOf),
                before = o.optInt("before"),
                sources = o.getJSONArray("sources").strings().map(AdviceSource::valueOf).toSet(),
                output = o.getString("output"),
                target = o.textOrNull("target"),
                notify = o.optBoolean("notify"),
            )
    }
}

internal fun AiSettings.nextAdviceWindow(plan: Plan, profile: Profile, minute: Int): Int? =
    adviceRules
        .asSequence()
        .filter { it.enabled && it.available(this) && it.trigger != AdviceTrigger.MODEL }
        .flatMap { it.windows(plan) }
        .mapNotNull { window ->
            val at = maxOf(profile.wake, window.start)
            at.takeIf { it > minute && it < profile.night && it < window.end }
        }
        .minOrNull()

internal data class AdviceRequest(val id: String, val rule: AdviceRule, val window: AdviceWindow) {
    fun fields(facts: Map<String, AdviceSource>, minute: Int, reminders: Boolean): JSONObject =
        ModelContract.fields(
            "id" to id,
            "name" to InputMeaning.redact(rule.name),
            "target" to rule.target,
            "when" to InputMeaning.redact(rule.condition),
            "window" to rule.trigger.name,
            "untilMinutes" to (window.end - minute),
            "inputs" to JSONArray(facts.filterValues { it in rule.sources }.keys.toList()),
            "output" to InputMeaning.redact(rule.output),
            "allowNotice" to (rule.notify && reminders),
        )
}

internal fun AiSettings.adviceAt(plan: Plan, minute: Int): List<AdviceRequest> =
    adviceRules.mapIndexedNotNull { index, rule ->
        if (!rule.enabled || !rule.available(this)) return@mapIndexedNotNull null
        val window =
            rule.windows(plan).firstOrNull { minute in it.start until it.end }
                ?: return@mapIndexedNotNull null
        AdviceRequest("Q$index", rule, window)
    }
