package com.codezyu.dayplan

/**
 * A reading is always available independently of a model response. These strings contain
 * observations or their source, with no local judgement about the person's health.
 */
internal data class Reading(val summary: String, val detail: String, val missing: Boolean = false)

internal fun DailyBoard.reading(id: String, day: BandDay?): Reading {
    fun missing(summary: String, detail: String) = Reading(summary, detail, true)
    fun own(vararg kinds: Feeling): String? =
        journal.recent.firstOrNull { it.change.kind in kinds }?.change?.label
    val screen = phoneMinutes != null || computerMinutes > 0
    val sleep = day?.sleepMinutes?.let { "主睡眠 ${it.duration()}" }
    return when (id) {
        "EYES" -> {
            val current = own(Feeling.EYES)
            if (!screen && current == null) missing("暂无用屏记录", "可开启手机使用时间，电脑时长按已过去的工作时段估计。")
            else
                Reading(
                    current ?: "用屏 ${screenMinutes.duration()}",
                    listOfNotNull(
                            current?.let { "本人记录 · $it" },
                            if (screen)
                                "去重用屏 ${screenMinutes.duration()}，本段 ${boutMinutes.duration()}。手机 ${phoneMinutes?.duration()?:"未接入"}，电脑估计 ${computerMinutes.duration()}。"
                            else null,
                        )
                        .joinToString(" "),
                )
        }
        "MIND" -> {
            val stated =
                journal.alertness()?.change?.label
                    ?: own(Feeling.DISTRACTED, Feeling.MOOD, Feeling.TENSE)
            val detail =
                listOfNotNull(
                    stated?.let { "本人记录 · $it" },
                    sleep,
                    day?.napMinutes?.let { "午睡 ${it.duration()}" },
                    if (screen) "近两小时用屏 ${screen120.duration()}" else null,
                )
            if (detail.isEmpty()) missing("暂无相关记录", "还没有睡眠、清醒感受或用屏记录。")
            else Reading(stated ?: sleep ?: detail.first(), detail.joinToString(" · "))
        }
        "EARS" -> {
            val stated = own(Feeling.EARS)
            val info = music.playbackText()
            Reading(
                stated ?: info.summary,
                listOfNotNull(stated?.let { "本人记录 · $it" }, info.detail).joinToString("。"),
                stated == null && info.missing,
            )
        }
        "HEART" -> {
            val latest =
                listOfNotNull(
                        if (day?.latestHrMs != null && day.latestHr != null)
                            PulseSample(day.latestHrMs, day.latestHr, "手环")
                        else null,
                        platform.pulse,
                    )
                    .maxByOrNull { it.ms }
            val rest = day?.restingHr?.let { "静息 $it 次/分" }
            val detail =
                listOfNotNull(
                    latest?.let { "${it.ms.asClock()} · ${it.source} ${it.bpm} 次/分" },
                    rest,
                    own(Feeling.PALPITATIONS)?.let { "本人记录 · $it" },
                )
            if (detail.isEmpty()) missing("暂无心率记录", "尚未取得带时间的心率或静息心率。")
            else
                Reading(
                    latest?.let { "${it.bpm} 次/分" } ?: detail.first(),
                    detail.joinToString(" · "),
                )
        }
        "EXERCISE" -> {
            val items =
                listOfNotNull(
                    steps?.let { "$it 步" },
                    (body.workoutMinutes ?: day?.activeMinutes)?.let { "活动 ${it.duration()}" },
                    activeKcal?.let { "活动消耗 $it 千卡" },
                )
            if (items.isEmpty()) missing("暂无活动记录", "尚未取得步数、活动时段或活动消耗。")
            else Reading(items.first(), items.joinToString(" · "))
        }
        "POSTURE" -> {
            val stated = own(Feeling.NECK, Feeling.MUSCLE)
            val items =
                listOfNotNull(
                    stated?.let { "本人记录 · $it" },
                    if (computerMinutes > 0) "电脑估计 ${computerMinutes.duration()}" else null,
                    if (screen) "本段用屏 ${boutMinutes.duration()}" else null,
                    steps?.let { "$it 步" },
                )
            if (items.isEmpty()) missing("暂无活动线索", "还没有用屏、步数或肩颈感受记录。")
            else Reading(stated ?: items.first(), items.joinToString(" · ") + "。用屏时长不能确认坐姿。")
        }
        "SLEEP" -> {
            val nap = day?.napMinutes?.let { "午睡 ${it.duration()}" }
            val span =
                if (day?.sleepStart != null && day.sleepEnd != null)
                    "${day.sleepStart.asClock()} – ${day.sleepEnd.asClock()}"
                else null
            if (sleep == null && nap == null && span == null)
                missing("暂无睡眠记录", "手环同步后，在这里查看按醒来日期统计的睡眠。")
            else
                Reading(
                    day?.sleepMinutes?.duration() ?: nap ?: "有睡眠区间",
                    listOfNotNull(sleep, span, nap).joinToString(" · "),
                )
        }
        "WATER" -> {
            val named = own(Feeling.THIRST)
            val known = water.recorded?.let { "已记 $it 毫升" }
            val last = lastDrinkMinute?.let { "上次 ${it.clock()} 喝水" }
            if (named == null && last == null && known == null) missing("今日未记饮水", "今天没有饮水记录或确认。")
            else
                Reading(
                    known ?: last ?: named!!,
                    listOfNotNull(known, last, named).joinToString(" · "),
                )
        }
        "FUEL" -> {
            val energyText = energy.display?.let { "$it 千卡" }
            val meal =
                journal.mealNames.joinToString("、").takeIf { it.isNotBlank() }?.let { "已记$it" }
                    ?: if (journal.meals.isNotEmpty()) "已记食物" else null
            val items =
                listOfNotNull(energyText, meal, own(Feeling.HUNGER, Feeling.FULL, Feeling.APPETITE))
            if (items.isEmpty()) missing("今日未记餐食", "还没有记录摄入。计划用餐不代表已经吃过。")
            else Reading(items.first(), items.joinToString(" · "))
        }
        "OUTSIDE" ->
            outside?.let { x ->
                val detail =
                    listOfNotNull(
                            x.temperature?.let { "气温 $it °C" },
                            x.apparent?.let { "体感 $it °C" },
                            x.humidity?.let { "湿度 $it%" },
                            x.wind?.let { "风速 $it m/s" },
                            x.aqi?.let { "美标 AQI $it" },
                        )
                        .joinToString(" · ")
                Reading("室外预报", detail)
            } ?: missing("无预报", "本时段还没有可用的室外预报。")
        else -> missing("暂无记录", "尚无这个项目的记录。")
    }
}

internal data class BodyDisplay(
    val domain: BodyDomain,
    val reading: Reading,
    val judged: DatedFinding?,
    val current: Boolean,
) {
    val headline
        get() = judged?.finding?.label ?: reading.summary
}

internal fun AnalysisView.display(
    board: DailyBoard,
    day: BandDay?,
    domain: BodyDomain,
): BodyDisplay {
    val fresh =
        review?.takeIf {
            it.day == board.plan.date &&
                settings.enabled &&
                settings.inScope(domain.id) &&
                !board.journal.urgent
        }
    val present =
        fresh?.let { r -> r.result.finding(domain.id)?.let { DatedFinding(r.day, r.minute, it) } }
    val previous =
        latest[domain.id]?.takeIf {
            settings.enabled &&
                settings.inScope(domain.id) &&
                it.day <= board.plan.date &&
                !board.journal.urgent
        }
    val shown = if (pending || message != null) previous ?: present else present ?: previous
    val current = present != null && present == shown && !pending && message == null
    return BodyDisplay(domain, board.reading(domain.id, day), shown, current)
}

internal fun List<BodyPoint>.changesFor(id: String): List<Pair<BodyPoint, String>> {
    val rows = mutableListOf<Pair<BodyPoint, String>>()
    for (point in this) {
        val label = point.labels[id] ?: continue
        if (rows.lastOrNull()?.let { it.second == label && it.first.date == point.date } == true)
            continue
        rows += point to label
        if (rows.size == 10) break
    }
    return rows
}
