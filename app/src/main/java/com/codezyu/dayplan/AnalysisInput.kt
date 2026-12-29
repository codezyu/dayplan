package com.codezyu.dayplan

import com.codezyu.dayplan.ModelContract.fields
import java.security.MessageDigest
import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject

internal data class AnalysisContext(
    val payload: JSONObject,
    val evidence: Map<String, String>,
    val personal: Set<String>,
    val movable: Map<String, String>,
    val token: String,
    val time: LocalDateTime,
    val afterWork: AfterWork? = null,
)

internal fun fingerprint(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") {
        (it.toInt() and 255).toString(16).padStart(2, '0')
    }

/**
 * Build a self-contained, permission-scoped turn. No raw plan, application names, raw sensor
 * series, absolute dates or journal IDs are serialised into the request.
 */
internal object AnalysisInput {
    private val flexible = setOf(Kind.MOVE, Kind.GOAL, Kind.INBOX)

    fun build(
        settings: AiSettings,
        frame: BodyFrame,
        sources: BodySources,
        board: DailyBoard,
        knowledge: Knowledge,
        experience: List<String> = emptyList(),
        previous: Review? = null,
        running: Set<String> = emptySet(),
    ): AnalysisContext {
        val p = frame.profile
        val c = frame.record.changes
        val now = sources.now
        val minute = now.offsetFrom(board.plan.date)
        val evening = if (settings.health) board.plan.afterWork(p, c) else null
        val workout = evening?.request(minute)
        val stamp = now.atZone(sources.zone).toInstant().toEpochMilli()
        fun age(ms: Long) = ((stamp - ms) / 60_000).coerceAtLeast(0)
        val labels = linkedMapOf<String, String>()
        val facts = JSONArray()
        val sourcesById = linkedMapOf<String, AdviceSource>()
        var group: AdviceSource? = AdviceSource.PLAN
        fun fact(id: String, source: String, value: String, values: JSONObject? = null) {
            labels[id] = value
            group?.let { sourcesById[id] = it }
            facts.put(
                JSONObject()
                    .put("id", id)
                    .put("source", source)
                    .put("type", ModelContract.sourceType(id))
                    .put("value", value)
                    .put("fields", values)
            )
        }
        val period =
            when {
                minute < p.wake || minute >= p.night -> "夜间"
                minute < p.office -> "起床后"
                minute < p.lunch -> "上午"
                minute < p.restStart -> "午餐时段"
                minute < p.resume -> "午休时段"
                minute < p.dinner -> "下午"
                else -> "晚间"
            }
        val current = board.plan.current(minute)
        val goal = c.netMinutes ?: p.netMinutes
        fact(
            "DAY",
            "日程",
            "$period，当前计划为${current?.kind?.label?:"空闲"}。今日已排工作 ${board.plan.workMinutes} 分钟，净工时要求 ${goal?.toString()?:"未设"}。",
        )
        fact(
            "PREF",
            "本人偏好",
            "短休${if(p.shortBreaks)"开启" else "关闭"}，可选活动${if(p.movement && !c.noExercise)"开启" else "关闭"}，午睡${if(p.nap)"开启" else "关闭"}。",
        )
        fact("MEALS", "用餐安排", "用餐时间按日程，安排不等于已吃。", ObservationModel.meals(board.plan, minute))
        fact(
            "LOAD",
            "已过去的计划时段",
            "近两小时排定的工作分钟数，不能证明实际专注。",
            ObservationModel.recentPlan(board.plan, minute),
        )
        fact(
            "COVERAGE",
            "本轮范围",
            "手环与运动 ${settings.health}，用屏和播放 ${settings.exposure}，本人饮食与体感 ${settings.journal}，天气 ${settings.environment}。缺项未提供。",
        )
        fact(
            "CLOCK",
            "作息进度",
            "距计划起床 ${minute-p.wake} 分钟，距计划就寝 ${p.night-minute} 分钟，提醒开关 ${p.reminders}。",
        )
        val mealIds = JSONArray()
        val i = frame.insight
        fact("REST", "执行反馈", "前 14 天短休确认完成 ${i.completedBreaks} 次、延后 ${i.laterBreaks} 次。未回应不视为完成。")
        val replied =
            board.plan.blocks.mapNotNull { b ->
                frame.responses[b.id]?.let { "${b.kind.label} ${it.name}" }
            }
        if (replied.isNotEmpty()) fact("DONE", "今日反馈", replied.joinToString("，"))
        val markers =
            mutableListOf<Any?>(
                board.plan.date,
                period,
                current?.kind,
                current?.start,
                frame.responses.filterKeys { !it.startsWith("step-") }.toSortedMap(),
                c.json(),
                p.json(),
                knowledge.version,
                settings.encode(),
                ModelContract.VERSION,
                workout != null,
            )
        group = AdviceSource.HEALTH
        if (settings.health) {
            val today = i.today
            p.activeKcalGoal?.let { goalKcal ->
                val source =
                    when {
                        today?.energyKcal != null -> "手环"
                        board.platform.activeKcal != null -> "健康平台"
                        else -> "未取得"
                    }
                val progress = ActivityProgress(goalKcal, board.activeKcal)
                fact(
                    "ACTIVE_GOAL",
                    "本人每日活动消耗目标",
                    progress.summary + "。活动消耗来源 $source。只比较活动千卡，不含静息消耗。",
                )
                if (evening != null) {
                    val timing =
                        when {
                            workout != null -> "现已下班，通勤已结束，按 afterWork 的空档评估。"
                            evening.reviewAt == null || minute >= evening.reviewAt ->
                                "今天已没有完整可用的下班后空档。"
                            else -> "下班和通勤结束后，距首个可用空档还有 ${evening.reviewAt-minute} 分钟。"
                        }
                    fact(
                        "OFF_WORK",
                        "工作与通勤后的时间",
                        timing + "本人预留活动 ${p.activityMinutes} 分钟，优先户外散步 ${p.outdoor}。",
                    )
                } else
                    fact(
                        "OFF_WORK",
                        "运动安排",
                        if (!p.movement || c.noExercise || p.activityMinutes == 0) "本人已关闭今天的运动安排。"
                        else "今天没有排定工作，不触发下班提醒。",
                    )
            }
            for (metric in i.metrics) fact(
                metric.key,
                "同源手环摘要",
                metric.description(),
                fields(
                    "value" to metric.value,
                    "unit" to metric.unit,
                    "referenceMedian" to metric.median,
                    "referenceDays" to metric.samples,
                    "windowDays" to metric.windowDays,
                    "delta" to metric.delta,
                ),
            )
            if ("SLEEP" !in labels && today?.sleepMinutes != null)
                fact(
                    "SLEEP",
                    "手环主睡眠",
                    "主睡眠 ${today.sleepMinutes} 分钟，个人参照未提供。",
                    fields("value" to today.sleepMinutes, "unit" to "分钟", "referenceMedian" to null),
                )
            if (
                today?.sleepMinutes != null ||
                    today?.sleepEnd != null ||
                    frame.band.days.any { it.sleepMinutes != null }
            ) {
                val nights =
                    ObservationModel.recentSleep(
                        board.plan.date,
                        frame.band.days,
                        today,
                        i.baselineMinutes ?: i.metrics.firstOrNull { it.key == "SLEEP" }?.median,
                        stamp,
                    )
                fact("NIGHTS", "手环睡眠变化", "按醒来日期对齐近七晚，缺测留空。主睡眠结束后可能还有午睡。", nights)
                markers.add(nights.getJSONArray("nights").toString())
            }
            today
                ?.sleepEnd
                ?.takeIf { it <= stamp }
                ?.let {
                    fact(
                        "AWAKE_SINCE",
                        "主睡眠结束",
                        "距今 ${age(it)} 分钟，按结束时刻计算。",
                        fields("elapsedMinutes" to age(it)),
                    )
                }
            if (frame.band.hours.isNotEmpty()) {
                val midnight = now.toLocalDate().atStartOfDay(sources.zone).toEpochSecond()
                fact(
                    "SERIES",
                    "本地按小时汇总",
                    "距今分钟数为时段开始。步数、米及活动千卡为每小时合计，已纳入全天数据，不能重复相加。其余为最小–最大/均值，括号内为采样数。" +
                        frame.band.hours.entries.joinToString("；") { (h, v) ->
                            "${age((midnight+h*3600)*1000)} 分钟前 $v"
                        },
                )
            }
            val sleepParts =
                listOf(
                        "深睡" to today?.deepMinutes,
                        "浅睡" to today?.lightMinutes,
                        "快速眼动" to today?.remMinutes,
                        "午睡" to today?.napMinutes,
                    )
                    .mapNotNull { (k, v) -> v?.let { "$k $it 分钟" } }
            if (sleepParts.isNotEmpty()) fact("PHASES", "手环摘要", sleepParts.joinToString("，"))
            today
                ?.lastSync
                ?.takeIf { it <= stamp }
                ?.let {
                    fact(
                        "SYNC",
                        "手环",
                        "最近同步距今 ${age(it)} 分钟，独立于实际采样。",
                        fields("syncAgeMinutes" to age(it)),
                    )
                }
            if (board.steps != null)
                fact(
                    "STEPS",
                    "累计记录",
                    "今日已记录 ${board.steps} 步。${board.stepReference.orEmpty()}无法确认连续坐姿。",
                    fields(
                        "steps" to board.steps,
                        "sampleAgeMinutes" to
                            today?.activitySampleMs?.takeIf { it <= stamp }?.let(::age),
                    ),
                )
            val pulseTime =
                listOfNotNull(
                        today?.latestHrMs?.takeIf { today.latestHr != null },
                        sources.platform.pulse?.ms,
                    )
                    .filter { it <= stamp }
                    .maxOrNull()
            if (pulseTime != null) {
                val beats =
                    if (today?.latestHrMs == pulseTime && today.latestHr != null) today.latestHr
                    else sources.platform.pulse?.bpm
                fact(
                    "PULSE",
                    "最近一次样本",
                    "距今 ${age(pulseTime)} 分钟测得 $beats 次/分，${board.body.pulseContext}。不能替代静息心率。",
                    fields(
                        "bpm" to beats,
                        "sampleAgeMinutes" to age(pulseTime),
                        "from" to
                            if (today?.latestHrMs == pulseTime && today.latestHr != null) "BAND"
                            else "PLATFORM",
                    ),
                )
            }
            if (today?.lastStepMs != null || today?.activitySampleMs != null) {
                fact(
                    "WALK",
                    "手环",
                    "分别记录走动与采样时间。采样空白不能证明没动。",
                    fields(
                        "lastStepAgeMinutes" to
                            today.lastStepMs?.takeIf { it <= stamp }?.let(::age),
                        "sampleAgeMinutes" to
                            today.activitySampleMs?.takeIf { it <= stamp }?.let(::age),
                    ),
                )
            }
            today?.activeMinutes?.let { fact("ACTIVE", "手环", "今日活动时长 $it 分钟，与运动时段可能重合。") }
            board.body.workoutMinutes?.let { fact("MOVE", "活动记录", "今日活动 $it 分钟。") }
            sources.platform.workouts
                ?.maxByOrNull { it.end }
                ?.let {
                    fact(
                        "TRAIN",
                        "健康平台",
                        "最近运动开始距今 ${age(it.start)} 分钟，${if(it.end>stamp)"仍在进行" else "结束距今 ${age(it.end)} 分钟"}。",
                    )
                }
            if (board.activeKcal != null || board.totalKcal != null)
                fact(
                    "BURN",
                    "设备估算",
                    "今日活动消耗 ${board.activeKcal?:"未知"} 千卡，总消耗 ${board.totalKcal?:"未知"} 千卡。不可相加。",
                    fields("activeKcal" to board.activeKcal, "totalKcal" to board.totalKcal),
                )
            markers.addAll(
                listOf(
                    today?.copy(lastSync = null),
                    i.metrics,
                    pulseTime,
                    frame.band.hours.hashCode(),
                    board.steps,
                    board.activeKcal,
                    board.totalKcal,
                    board.body.workoutMinutes,
                    sources.platform.workouts?.lastOrNull(),
                )
            )
        }
        group = AdviceSource.EXPOSURE
        if (settings.exposure) {
            fact(
                "EYES",
                "手机观测与工作推算",
                "手机 ${board.phoneMinutes?:"未知"} 分钟，按已经过去的工作时段估计电脑 ${board.computerMinutes} 分钟，去重后今天 ${board.screenMinutes} 分钟，最近一段 ${board.boutMinutes} 分钟。",
                fields(
                    "phoneObservedMinutes" to board.phoneMinutes,
                    "computerEstimatedMinutes" to board.computerMinutes,
                    "unionMinutes" to board.screenMinutes,
                    "currentMinutes" to board.visualMinutes,
                ),
            )
            if (board.phoneMinutes != null || board.computerMinutes > 0)
                fact(
                    "BOUT",
                    "今天可见的用屏区间",
                    "近半小时用屏 ${board.screen30} 分钟，近一小时 ${board.screen60} 分钟，近两小时 ${board.screen120} 分钟，当前连续用屏 ${board.visualMinutes} 分钟。本人报告的非电脑时段已扣除，不据此推定已休息。",
                    ObservationModel.screen(board, minute),
                )
            fact(
                "MEDIA",
                "播放会话",
                board.music.exposureFact(),
                fields(
                    "connected" to (board.music.granted && board.music.connected),
                    "totalSeconds" to board.music.seconds,
                    "playingSeconds" to board.music.playingSeconds,
                    "includedBackgroundSeconds" to
                        board.music.seconds?.let { board.music.backgroundSeconds },
                ),
            )
            markers.addAll(
                listOf(
                    board.screen.authorized,
                    board.music.connected,
                    board.music.playingSeconds != null,
                    when {
                        board.music.video == VideoPosition.BACK -> "background-playing"
                        board.music.backgroundSeconds > 0 -> "background-recorded"
                        else -> null
                    },
                    board.screen.periods?.size,
                    board.screen.periods?.lastOrNull()?.first,
                )
            )
        }
        group = AdviceSource.JOURNAL
        if (settings.journal) {
            val journal = board.journal
            if (c.energy != Energy.AUTO) fact("ENERGY", "本人修正", c.energy.label)
            // Keep every reported transition, including the original and later resolution.
            journal.today
                .flatMap { e -> e.data.feelings.map { ActiveFeeling(it, e.ms) } }
                .forEachIndexed { n, a ->
                    fact(
                        "R$n",
                        "本人报告（按记录从新到旧）",
                        "记录于 ${age(a.ms)} 分钟前 · ${InputMeaning.redact(a.change.label)}",
                        fields(
                            "reportedAgeMinutes" to age(a.ms),
                            "kind" to a.change.kind.name,
                            "degree" to a.change.degree.name,
                            "cleared" to a.change.resolved,
                        ),
                    )
                }
            if (journal.earlier.isNotEmpty())
                fact(
                    "PRIOR",
                    "昨天报告，当前未确认",
                    journal.earlier.joinToString("、") { InputMeaning.redact(it.change.label) },
                )
            journal.today
                .filter { it.data.preferences.isNotEmpty() }
                .forEachIndexed { idx, e ->
                    fact(
                        if (idx == 0) "WISH" else "WISH$idx",
                        "本人意愿",
                        "记录于 ${age(e.ms)} 分钟前 · " +
                            e.data.preferences.joinToString("，") { InputMeaning.redact(it) },
                    )
                }
            journal.mealInputs.forEach { meal ->
                if (meal.needsEstimate) mealIds.put(meal.key)
                fact(
                    meal.key,
                    if (meal.previousDay) "前一日餐食，勿计入今天" else "今日餐食",
                    meal.describe(minute, age(meal.event.ms)),
                    fields(
                        "day" to if (meal.previousDay) "YESTERDAY" else "TODAY",
                        "reportedAgeMinutes" to age(meal.event.ms),
                        "energySource" to meal.energy?.origin?.name,
                        "needsEstimate" to meal.needsEstimate,
                        "mealNames" to
                            JSONArray(
                                meal.parts
                                    .map { InputMeaning.redact(it.name) }
                                    .filter(String::isNotBlank)
                            ),
                        "consumedAgeMinutes" to
                            JSONArray(
                                meal.parts.map { part ->
                                    part.minute
                                        ?.let { minute - it + if (meal.previousDay) DAY else 0 }
                                        ?.takeIf { it >= 0 } ?: JSONObject.NULL
                                }
                            ),
                    ),
                )
            }
            fun amount(id: String, name: String, x: Amount, unit: String) {
                val recorded =
                    x.recorded?.let { "$it $unit" }
                        ?: when {
                            id != "WATER" -> "尚无实记热量，未记录食物仍为未知"
                            board.lastDrinkMinute == null -> "0 次记录，没有已确认的饮水"
                            else -> "已确认喝过，毫升数未记"
                        }
                val typical = x.typical?.let { "，可比 ${x.samples} 天同期中位数 $it $unit" }.orEmpty()
                val unknown =
                    when {
                        !x.unquantified -> ""
                        id != "WATER" -> "，还有未估算食物"
                        x.recorded != null -> "，另有未记量的饮水"
                        else -> ""
                    }
                fact(
                    id,
                    "本人及健康平台",
                    "今日$name 已知部分 $recorded$typical$unknown。",
                    fields(
                        "recorded" to x.recorded,
                        "unit" to unit,
                        "hasUnquantified" to x.unquantified,
                        "estimatedLow" to x.estimates?.first,
                        "estimatedHigh" to x.estimates?.last,
                        "referenceMedian" to x.typical,
                        "referenceDays" to x.samples,
                    ),
                )
            }
            fact(
                "DRINK",
                "饮水条件",
                if (p.waterAllowed)
                    "允许提醒。" +
                        (board.lastDrinkMinute?.let { "距上次饮水记录或确认 ${minute-it} 分钟，确认不代表已知饮水量。" }
                            ?: "今日饮水记录为空，按本人提示词中的饮水约定处理。")
                else "不安排饮水提醒。",
                fields(
                    "allowed" to p.waterAllowed,
                    "minimumMl" to p.waterGoalMl,
                    "awakeMinutes" to (minute - p.wake).coerceAtLeast(0),
                    "awakeWindowMinutes" to p.night - p.wake,
                    "recordedMl" to board.water.recorded,
                    "unknownAmounts" to board.hydration?.unknownCount,
                    "noDrinkReported" to
                        (board.lastDrinkMinute == null && board.water.recorded == null),
                    "paceMl" to
                        p.waterGoalMl?.let { target ->
                            (target.toLong() * (minute - p.wake).coerceIn(0, p.night - p.wake) /
                                    (p.night - p.wake))
                                .toInt()
                        },
                    "minutesSinceLastRecord" to board.lastDrinkMinute?.let { minute - it },
                ),
            )
            board.hydration?.let { h ->
                fact(
                    "RHYTHM",
                    "饮水记录习惯，不能推断缺水量",
                    h.reference + "。" + h.conditional.orEmpty() + "仅作为下次复查参考。",
                    fields(
                        "intervalMinutes" to h.interval,
                        "typicalMinutes" to h.typical,
                        "referenceDays" to h.samples,
                        "unquantifiedCount" to h.unknownCount,
                    ),
                )
            }
            val startOfDay = now.toLocalDate().atStartOfDay(sources.zone).toInstant().toEpochMilli()
            val drinking =
                (journal.intake + sources.local + sources.platform.entries).filter {
                    it.kind == IntakeKind.WATER && it.ms in startOfDay..stamp
                }
            if (drinking.isNotEmpty())
                fact(
                    "DRINKS",
                    "饮水时间线，各来源可能重复，合计以 WATER 为准",
                    drinking.joinToString("，") {
                        "${age(it.ms)}分钟前 ${if(it.fromJournal || it.id!=null)"本人" else "平台"} " +
                            if (it.unquantified) "量未知" else "${it.amount}毫升"
                    },
                )
            amount("WATER", "饮水", board.water, "毫升")
            amount("FOOD", "摄入", board.energy, "千卡")
            if (p.foodLimitKcal != null)
                fact(
                    "FOOD_LIMIT",
                    "本人设置",
                    "每日能量摄入不高于 ${p.foodLimitKcal} 千卡",
                    fields(
                        "maximumKcal" to p.foodLimitKcal,
                        "loggedMeals" to JSONArray(journal.mealNames),
                    ),
                )
            experience.forEachIndexed { n, text -> fact("FEEDBACK$n", "过去 7 天本人反馈", text) }
            markers.addAll(
                listOf(journal.revision, board.water.recorded, board.energy.recorded, experience)
            )
        }
        group = AdviceSource.OUTSIDE
        if (settings.environment)
            board.outside?.let { x ->
                val values = x.json().apply { remove("hour") }
                fact(
                    "OUTSIDE",
                    "本小时室外预报，温度与体感 °C、湿度 %、风速和阵风 m/s、风向角、降水 mm、美标 AQI、PM 浓度 μg/m³",
                    values.toString(),
                    values,
                )
                markers.add(x)
            }
        group = null
        // Preserve the due times of existing suggestions when the facts still support them.
        fun disclose(kind: String) =
            when (kind) {
                "WORKOUT" -> settings.health
                "WATER",
                "MEAL" -> settings.journal
                "SCREEN",
                "QUIET" -> settings.exposure
                "MOVEMENT" -> settings.exposure && settings.health
                else -> settings.health && settings.journal
            }
        val pending =
            board.pendingActions.flatMap { action ->
                action.kinds
                    .filter { disclose(it.name) }
                    .map { k ->
                        JSONObject()
                            .put("kind", k.name)
                            .put("inMinutes", (action.at - minute).coerceAtLeast(0))
                    }
            }
        val sent = board.sentActions.filterKeys { disclose(it.name) }
        if (sent.isNotEmpty())
            fact(
                "SENT",
                "今天最近的提醒或回应，发出不等于完成",
                sent.entries.joinToString("，") { (kind, at) -> "${kind.name} 距今 ${minute-at} 分钟" },
            )
        val acknowledged =
            frame.responses
                .filterKeys { it.startsWith("care-") }
                .toList()
                .sortedBy { it.first.split('-')[1].toIntOrNull() }

        val feedback =
            acknowledged.mapNotNull { (id, response) ->
                val batch = id.substringAfterLast('-').split('+')
                val types =
                    (if (response == Response.DONE && "WATER" in batch) listOf("WATER") else batch)
                        .filter(::disclose)
                if (types.isEmpty()) null else types.joinToString("+") + " · " + response.name
            }
        if (feedback.isNotEmpty()) fact("CARE", "今日提醒反馈", feedback.joinToString("，"))
        markers.addAll(listOf(board.lastDrinkMinute.takeIf { settings.journal }))

        // These comparisons are derived from all three sensitive categories.
        if (settings.health && settings.journal && settings.exposure) {
            board.similar
                ?.takeIf { it.days > 0 }
                ?.let { similar ->
                    fact("HISTORY", "同类日、相近时段和任务的本人记录", similar.summary + " 不能当成本次的疲劳概率。")
                    similar.actions.forEachIndexed { n, a ->
                        fact("EFFECT$n", "执行和效果分开统计", a.summary)
                    }
                }
        }
        val personal = labels.keys.toSet()
        val schedule = JSONArray()
        val movable = linkedMapOf<String, String>()
        board.plan.blocks
            .filter { it.end > minute }
            .forEachIndexed { n, b ->
                val key = "T$n"
                val canMove =
                    b.kind in flexible &&
                        !b.fixed &&
                        !b.work &&
                        b.start >= minute &&
                        b.id !in frame.responses
                if (canMove) movable[key] = b.id
                labels[key] = "${b.range} ${b.kind.label}"
                schedule.put(
                    JSONObject()
                        .put("id", key)
                        .put("kind", b.kind.label)
                        .put("fromMinutes", b.start - minute)
                        .put("toMinutes", b.end - minute)
                        .put("movable", canMove)
                        .put("working", b.work)
                )
            }
        val domains = AI_DOMAINS.filterKeys(settings::inScope)
        val topics = buildSet {
            addAll(domains.keys.mapNotNull(ObservationModel.research::get))
            add("B01")
            add("W01")
            add("W02")
            add("S02")
            add("N01")
            if (settings.exposure && board.musicMinutes != null) add("A01")
            if (settings.health) {
                add("H01")
                add("S01")
                add("S04")
            }
            if (!c.noExercise) {
                add("M01")
                add("M04")
            }
            if (settings.journal) {
                add("N02")
                add("N04")
                if (p.waterAllowed) add("N05")
            }
            if (period == "晚间") {
                add("N03")
                add("S03")
            }
        }
        val cards =
            board.knowledgeIds
                .filter { it in topics }
                .mapNotNull { knowledge.cards[it] }
                .map { k ->
                    labels[k.id] = k.claim
                    JSONObject().put("id", k.id).put("claim", k.claim).put("limit", k.limit)
                }
        val requests = settings.adviceAt(board.plan, minute)
        // A timer boundary matters even with unchanged measurements. Relative countdowns
        // inside one window do not cause a request on every clock tick.
        markers.add(requests.map { it.id to it.window })
        val requested = JSONArray(requests.map { it.fields(sourcesById, minute, p.reminders) })
        val quantities = JSONObject().put("durationUnit", "seconds")
        if ("N05" in labels)
            knowledge.drinkReference?.let {
                quantities.put(
                    "water",
                    fields(
                        "minMl" to it.first,
                        "maxMl" to it.last,
                        "reference" to "N05",
                        "adultConfirmed" to
                            (p.measurements.ageGroup(now.year, p.age) != Age.UNKNOWN),
                    ),
                )
            }
        val todayFoods =
            if (settings.journal)
                board.journal.mealInputs.filterNot { it.previousDay }.map { it.key }
            else emptyList()
        val needsWaterCheck =
            settings.journal &&
                p.reminders &&
                p.waterAllowed &&
                quantities.has("water") &&
                minute in p.wake until p.night - 1 &&
                (p.waterGoalMl == null || (board.water.recorded ?: 0) < p.waterGoalMl)
        val progress =
            previous
                ?.takeIf {
                    it.day == board.plan.date &&
                        settings.journal &&
                        it.result.requested.all(settings::inScope)
                }
                ?.stepFeedback(frame.responses, minute, running)
        return AnalysisContext(
            JSONObject()
                .put("period", period)
                .put("requiredDomains", JSONObject(domains))
                .put(
                    "domainInputs",
                    ObservationModel.domainInputs(domains.keys, personal, todayFoods),
                )
                .put("adviceRequests", requested)
                .put(
                    "domainBasis",
                    ModelContract.evidenceFor(domains.keys, personal, todayFoods, workout != null),
                )
                .put("allowedNotices", ModelContract.permittedNotifications(p, board, settings))
                .put("actionUnits", quantities)
                .put("minutesUntilBed", (p.night - minute).coerceAtLeast(0))
                .put("requireFollowUp", p.reminders)
                .put("requireActionSteps", true)
                .put("requireWaterCheck", needsWaterCheck)
                .put("previousActions", progress)
                .put("mealIds", mealIds)
                .put("afterWork", workout)
                .put("facts", facts)
                .put("schedule", schedule)
                .put("rechecks", JSONArray(pending))
                .put("knowledge", JSONArray(cards)),
            labels,
            personal,
            movable,
            fingerprint(markers.joinToString("|")),
            now,
            evening?.takeIf { workout != null },
        )
    }
}
