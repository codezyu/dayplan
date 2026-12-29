package com.codezyu.dayplan

/** Presentation only. Timers, the phone and the wrist all consume the same accepted AI output. */
internal data class AdviceLine(
    val title: String,
    val text: String,
    val source: DatedFinding,
    val target: String?,
    val current: Boolean,
    val whenText: String? = null,
)

internal fun AnalysisView.activeReview(plan: Plan, minute: Int) =
    review?.takeIf {
        settings.enabled &&
            it.day == plan.date &&
            !pending &&
            message == null &&
            minute >= it.minute &&
            minute < it.minute + (it.result.nextReview ?: 60) &&
            plan.current(it.minute)?.id == plan.current(minute)?.id
    }

internal fun AnalysisView.activeReview(board: DailyBoard, minute: Int) =
    if (board.journal.urgent) null else activeReview(board.plan, minute)

internal fun AnalysisView.adviceLines(
    board: DailyBoard,
    cards: List<BodyDisplay>,
    minute: Int,
): List<AdviceLine> {
    val accepted = activeReview(board, minute) ?: return emptyList()
    val report = accepted.result
    if (!report.canSchedule) return emptyList()
    val active = settings.adviceAt(board.plan, minute).map { it.id }.toSet()
    val lines = mutableListOf<AdviceLine>()
    fun add(title: String, target: String?, dated: DatedFinding) {
        val f = dated.finding
        val workout = report.afterWork?.takeIf { target == "EXERCISE" && f.adviceTitle == null }
        val text = workout?.description ?: f.suggestion.takeIf { f.actionable } ?: return
        if (text.isBlank() || dated.day != board.plan.date) return
        if (f.kind != null && report.hold.any { it.kind == f.kind }) return
        if (target == "WATER" && (board.lastDrinkMinute ?: -1) > accepted.minute) return
        if (target == "FUEL" && board.journal.meals.any { it.ms.asLocalMinute() > accepted.minute })
            return
        val planned = workout?.start ?: f.plannedAt
        val due =
            board.pendingActions
                .firstOrNull {
                    f.kind != null &&
                        f.kind in it.kinds &&
                        it.text.contains(f.noticeText ?: f.suggestion)
                }
                ?.at ?: planned
        lines += AdviceLine(title, text, dated, target, true, due?.takeIf { it > minute }?.clock())
    }
    for (extra in report.findings) {
        val title = extra.adviceTitle ?: continue
        if (extra.domain !in active) continue
        add(title, extra.target, DatedFinding(accepted.day, accepted.minute, extra))
    }
    val replaced = lines.mapNotNull { it.target }.toSet()
    for (card in cards) {
        if (!card.current || card.domain.id in replaced) continue
        add(card.domain.shortName(), card.domain.id, card.judged ?: continue)
    }
    return lines
}

private fun Long.asLocalMinute() =
    java.time.Instant.ofEpochMilli(this)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalTime()
        .minuteOfDay()
