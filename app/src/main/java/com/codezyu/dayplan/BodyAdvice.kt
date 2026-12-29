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

internal fun AnalysisView.activeReview(board: DailyBoard) =
    review?.takeIf {
        settings.enabled &&
            !board.journal.urgent &&
            it.day == board.plan.date &&
            !pending &&
            message == null
    }

internal fun AnalysisView.adviceLines(
    board: DailyBoard,
    cards: List<BodyDisplay>,
    minute: Int,
): List<AdviceLine> {
    if (!settings.enabled || board.journal.urgent) return emptyList()
    val accepted = activeReview(board)
    val report = accepted?.result
    val active = settings.adviceAt(board.plan, minute).map { it.id }.toSet()
    val lines = mutableListOf<AdviceLine>()
    fun add(title: String, target: String?, dated: DatedFinding, current: Boolean) {
        val f = dated.finding
        if (f.suggestion.isBlank() || dated.day != board.plan.date) return
        // Superseded instructions belong in the dated detail sheet. Never reissue a
        // past quantity, exercise or reminder while waiting for replacement facts.
        if (!current && (f.kind != null || f.plannedAt != null || f.adviceTitle != null)) return
        if (!current && target == "WATER" && (board.lastDrinkMinute ?: -1) >= dated.minute) return
        if (
            !current &&
                target == "FUEL" &&
                board.journal.meals.any { it.ms.asLocalMinute() >= dated.minute }
        )
            return
        val held = f.kind?.let { kind -> report?.hold?.firstOrNull { it.kind == kind } }
        val workout =
            if (current && target == "EXERCISE" && f.adviceTitle == null) report?.afterWork
            else null
        val due = workout?.start ?: f.plannedAt
        val scheduled =
            if (due == null) null
            else
                board.pendingActions
                    .firstOrNull {
                        f.kind != null && f.kind in it.kinds && it.text.contains(f.suggestion)
                    }
                    ?.at ?: due
        val text =
            held?.let { listOf(it.label, it.detail).filter(String::isNotBlank).joinToString("，") }
                ?: workout?.description
                ?: f.suggestion
        val whenText =
            when {
                !current -> "上次 ${dated.minute.clock()}"
                held != null -> null
                scheduled != null && scheduled > minute -> scheduled.clock()
                else -> null
            }
        lines += AdviceLine(title, text, dated, target, current, whenText)
    }
    if (accepted != null)
        for (extra in accepted.result.findings) {
            val title = extra.adviceTitle ?: continue
            if (extra.domain == null || extra.domain !in active) continue
            add(title, extra.target, DatedFinding(accepted.day, accepted.minute, extra), true)
        }
    val replaced = lines.mapNotNull { it.target }.toSet()
    for (card in cards) {
        if (card.domain.id in replaced) continue
        val finding = card.judged ?: continue
        add(card.domain.shortName(), card.domain.id, finding, card.current)
    }
    return lines.sortedByDescending { it.current }
}

private fun Long.asLocalMinute() =
    java.time.Instant.ofEpochMilli(this)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalTime()
        .minuteOfDay()
