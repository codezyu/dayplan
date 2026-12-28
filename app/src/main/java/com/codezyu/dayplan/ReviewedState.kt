package com.codezyu.dayplan

/** Only model-authored findings enter a body assessment. An observation alone is not a verdict. */
internal fun DailyBoard.reviewed(result: AnalysisResult?): DailyBoard {
    val report = result?.takeIf { r -> r.findings.any { it.domain != null } } ?: return this
    val findings =
        body.domains.map { item ->
            val finding = report.finding(item.id) ?: return@map item
            item.copy(
                priority = Priority.RECORDED,
                state = finding.label,
                basis =
                    listOf(
                            finding.reason,
                            finding.detail
                                .takeIf { it.isNotBlank() }
                                ?.let { "仍不确定 · $it" }
                                .orEmpty(),
                        )
                        .filter(String::isNotBlank)
                        .joinToString("\n"),
                action = finding.suggestion,
            )
        }
    val known = energy.estimates
    val unpriced = journal.meals.withIndex().filter { it.value.data.energy == null }
    val estimates =
        unpriced.mapNotNull { (n, _) ->
            report.mealEstimates.firstOrNull { it.id == "M$n" }?.amount
        }
    val partial = estimates.size < unpriced.size
    val food =
        if (estimates.isEmpty()) energy
        else {
            val base = energy.recorded ?: 0
            val low = (known?.first ?: base) + estimates.sumOf { it.low }
            val high = (known?.last ?: base) + estimates.sumOf { it.high }
            energy.copy(
                estimates = low..high,
                unquantified = partial,
                source = if (partial) "AI 估算 · 部分未计" else "含 AI 餐食估算",
            )
        }
    val waterReview = report.finding("WATER")
    val environment =
        report.finding("OUTSIDE")?.let { OutdoorAdvice(it.label, it.reason + " " + it.suggestion) }
    return copy(
        body = body.copy(domains = findings, outside = environment),
        energy = food,
        hydration = hydration?.copy(reason = waterReview?.reason.orEmpty()),
    )
}
