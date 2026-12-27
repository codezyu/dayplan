package com.codezyu.dayplan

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
    ): AnalysisContext {
        val p = frame.profile
        val c = frame.record.changes
        val now = sources.now
        val minute = now.offsetFrom(board.plan.date)
        val stamp = now.atZone(sources.zone).toInstant().toEpochMilli()
        fun age(ms: Long) = ((stamp - ms) / 60_000).coerceAtLeast(0)
        val labels = linkedMapOf<String, String>()
        val facts = JSONArray()
        fun fact(id: String, source: String, value: String) {
            labels[id] = value
            facts.put(JSONObject().put("id", id).put("source", source).put("value", value))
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
        fact("MEALS", "日常作息", "早餐、午餐和晚餐由本人设置。用餐不计工时，不能自动改期，安排不等于已吃。")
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
                frame.responses.toSortedMap(),
                c.json(),
                p.json(),
                knowledge.version,
                settings.encode(),
            )
        if (settings.health) {
            val today = i.today
            for (metric in i.metrics) fact(metric.key, "同源手环摘要", metric.description())
            val sleepParts =
                listOf(
                        "深睡" to today?.deepMinutes,
                        "浅睡" to today?.lightMinutes,
                        "快速眼动" to today?.remMinutes,
                        "午睡" to today?.napMinutes,
                    )
                    .mapNotNull { (k, v) -> v?.let { "$k $it 分钟" } }
            if (sleepParts.isNotEmpty()) fact("PHASES", "手环摘要", sleepParts.joinToString("，"))
            today?.lastSync?.let { fact("SYNC", "手环", "最近同步距今 ${age(it)} 分钟，独立于实际采样。") }
            if (board.steps != null)
                fact(
                    "STEPS",
                    "累计记录",
                    "今日已记录 ${board.steps} 步。${board.stepReference.orEmpty()}无法确认连续坐姿。",
                )
            val pulseTime =
                listOfNotNull(today?.latestHrMs, sources.platform.pulse?.ms)
                    .filter { it <= stamp }
                    .maxOrNull()
            if (pulseTime != null) {
                val beats =
                    if (today?.latestHrMs == pulseTime) today.latestHr
                    else sources.platform.pulse?.bpm
                fact(
                    "PULSE",
                    "最近一次样本",
                    "距今 ${age(pulseTime)} 分钟测得 $beats 次/分，${board.body.pulseContext}。不能替代静息心率。",
                )
            }
            today?.lastStepMs?.let {
                fact(
                    "WALK",
                    "手环",
                    "最后有步数距今 ${age(it)} 分钟。最近活动采样距今 ${today.activitySampleMs?.let(::age)?:"未知"} 分钟。",
                )
            }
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
                )
            markers.addAll(
                listOf(
                    today,
                    i.metrics,
                    pulseTime,
                    pulseTime?.let { age(it) > 15 },
                    board.body.workoutMinutes,
                    sources.platform.workouts?.lastOrNull(),
                )
            )
        }
        if (settings.exposure) {
            fact(
                "EYES",
                "手机观测与工作推算",
                "手机 ${board.phoneMinutes?:"未知"} 分钟，按已经过去的工作时段估计电脑 ${board.computerMinutes} 分钟，去重后今天 ${board.screenMinutes} 分钟，最近一段 ${board.boutMinutes} 分钟。",
            )
            if (board.phoneMinutes != null || board.computerMinutes > 0)
                fact(
                    "BOUT",
                    "今天可见的用屏区间",
                    "近半小时用屏 ${board.screen30} 分钟，近一小时 ${board.screen60} 分钟，近两小时 ${board.screen120} 分钟，当前连续用屏 ${board.visualMinutes} 分钟。本人报告的非电脑时段已扣除，不据此推定已休息。",
                )
            board.musicMinutes?.let {
                fact("MEDIA", "播放会话", "可识别的音乐 $it 分钟，当前连续 ${board.playingMinutes} 分钟。不能确认实际收听或音量。")
            }
            markers.addAll(
                listOf(
                    board.screen.authorized,
                    board.music.connected,
                    board.boutMinutes >= 50,
                    board.playingMinutes >= 60,
                )
            )
        }
        if (settings.journal) {
            val journal = board.journal
            if (c.energy != Energy.AUTO) fact("ENERGY", "本人修正", c.energy.label)
            journal.recent.forEachIndexed { n, a ->
                fact(
                    "R$n",
                    "本人最近报告",
                    "记录于 ${age(a.ms)} 分钟前 · ${InputMeaning.redact(a.change.label)}",
                )
            }
            if (journal.earlier.isNotEmpty())
                fact(
                    "PRIOR",
                    "昨天报告，当前未确认",
                    journal.earlier.joinToString("、") { InputMeaning.redact(it.change.label) },
                )
            journal.today
                .firstOrNull { it.data.preferences.isNotEmpty() }
                ?.let { e ->
                    fact(
                        "WISH",
                        "本人意愿",
                        "记录于 ${age(e.ms)} 分钟前 · " +
                            e.data.preferences.joinToString("，") { InputMeaning.redact(it) },
                    )
                }
            journal.meals.take(4).forEachIndexed { n, e ->
                val entry = e.data
                val what = entry.foods.joinToString("、") { InputMeaning.redact(it) }
                fact(
                    "M$n",
                    "本人餐食",
                    "记录于 ${age(e.ms)} 分钟前 · ${entry.meal} $what ${entry.energy?.text?:"份量未知"}。记录时刻不等于进食时刻。",
                )
            }
            fun amount(id: String, name: String, x: Amount, unit: String) {
                val recorded =
                    if (x.recorded != null || x.estimates != null) "${x.display} $unit" else "未知"
                val typical = x.typical?.let { "，可比 ${x.samples} 天同期中位数 $it $unit" }.orEmpty()
                fact(
                    id,
                    "本人及健康平台",
                    "今日$name 已知部分 $recorded$typical${if(!x.unquantified)"" else if(id=="WATER")"，另有未记量的饮水" else "，还有未估算食物"}。记录可能不完整。",
                )
            }
            fact(
                "DRINK",
                "饮水条件",
                if (p.waterAllowed && p.age != Age.UNKNOWN)
                    "允许提醒。" +
                        (board.lastDrinkMinute?.let { "距上次饮水记录或确认 ${minute-it} 分钟，确认不代表已知饮水量。" }
                            ?: "今天暂无饮水记录，不能认定未喝水。")
                else "不安排饮水提醒。",
            )
            board.hydration?.let { h ->
                fact(
                    "RHYTHM",
                    "饮水记录习惯，不能推断缺水量",
                    h.reference + "。" + h.conditional.orEmpty() + "仅作为下次复查参考。",
                )
            }
            amount("WATER", "饮水", board.water, "毫升")
            amount("FOOD", "摄入", board.energy, "千卡")
            experience.forEachIndexed { n, text -> fact("FEEDBACK$n", "过去 7 天本人反馈", text) }
            markers.addAll(
                listOf(
                    journal.revision,
                    board.water.recorded,
                    board.energy.recorded,
                    board.energy.estimates,
                    experience,
                )
            )
        }
        val visibleChecks =
            board.body.checks.filter {
                when (it.kind) {
                    ActionKind.WATER -> settings.journal && settings.health
                    ActionKind.SCREEN,
                    ActionKind.QUIET -> settings.exposure
                    ActionKind.MOVEMENT -> settings.exposure && settings.health
                    ActionKind.REST -> settings.health
                    else -> false
                }
            }
        val pending =
            visibleChecks.map { check ->
                JSONObject()
                    .put("kind", check.kind.name)
                    .put("inMinutes", (check.at - minute).coerceAtLeast(0))
                    .put("condition", check.reason)
            }
        val acknowledged =
            frame.responses
                .filterKeys { it.startsWith("care-") }
                .toList()
                .sortedBy { it.first.split('-')[1].toIntOrNull() }
                .takeLast(4)
        val feedback =
            acknowledged.mapNotNull { (id, response) ->
                val types =
                    id.substringAfterLast('-').split('+').filter { name ->
                        when (name) {
                            "WATER",
                            "MEAL" -> settings.journal
                            "SCREEN",
                            "QUIET" -> settings.exposure
                            "MOVEMENT" -> settings.exposure && settings.health
                            else -> settings.health && settings.journal
                        }
                    }
                if (types.isEmpty()) null else types.joinToString("+") + " · " + response.name
            }
        if (feedback.isNotEmpty()) fact("CARE", "今日提醒反馈", feedback.joinToString("，"))
        markers.addAll(
            listOf(
                board.lastDrinkMinute.takeIf { settings.journal },
                visibleChecks.filter { it.at <= minute }.map { it.kind.name },
            )
        )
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
        val topics = buildSet {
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
        return AnalysisContext(
            JSONObject()
                .put("period", period)
                .put("facts", facts)
                .put("schedule", schedule)
                .put("rechecks", JSONArray(pending))
                .put("knowledge", JSONArray(cards)),
            labels,
            personal,
            movable,
            fingerprint(markers.joinToString("|")),
            now,
        )
    }
}
