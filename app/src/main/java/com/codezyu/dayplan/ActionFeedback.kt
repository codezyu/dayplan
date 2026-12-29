package com.codezyu.dayplan

import org.json.JSONArray
import org.json.JSONObject

/**
 * A suggestion belongs to one accepted review. Neither delivery nor opening a page completes it.
 */
internal data class SuggestedStep(
    val key: String,
    val domain: String,
    val kind: ActionKind?,
    val text: String,
    val at: Int,
    val durationSeconds: Int? = null,
    val noticeText: String? = null,
)

internal fun Review.steps(): List<SuggestedStep> {
    val report = result
    if (!report.canSchedule || report.delivery == Delivery.URGENT) return emptyList()
    val held = report.hold.mapNotNull { it.kind }
    return buildList<SuggestedStep> {
        fun addStep(
            domain: String,
            kind: ActionKind?,
            text: String,
            at: Int?,
            seconds: Int?,
            notice: String? = null,
        ) {
            if (text.isBlank() || kind in held) return
            val time = at ?: minute
            val same = firstOrNull {
                kind != null && it.kind == kind && it.text == text && it.at == time
            }
            add(
                SuggestedStep(
                    same?.key ?: "step-$id-$domain",
                    domain,
                    kind,
                    text,
                    time,
                    seconds,
                    notice,
                )
            )
        }
        val configured =
            report.findings.filter { it.adviceTitle != null }.mapNotNull { it.target }.toSet()
        for (f in report.findings) {
            val domain = f.domain ?: continue
            if (domain in configured && f.adviceTitle == null && f.kind == null) continue
            val workout =
                report.afterWork?.takeIf { domain == "EXERCISE" && it.description != null }
            if (workout != null)
                addStep(
                    domain,
                    ActionKind.WORKOUT,
                    workout.description!!,
                    workout.start,
                    workout.minutes?.times(60),
                )
            else if (f.actionable)
                addStep(domain, f.kind, f.suggestion, f.plannedAt, f.durationSeconds, f.noticeText)
        }
        if (report.action.actionable && report.delivery != Delivery.SILENT)
            addStep(
                "MAIN",
                report.kind,
                report.action.label,
                report.action.plannedAt,
                report.action.durationSeconds,
                report.action.noticeText,
            )
        for ((i, item) in report.reminders.withIndex()) {
            if (none { (it.noticeText ?: it.text) == item.text && it.kind == item.kind })
                addStep("EXTRA$i", item.kind, item.text, minute + item.delay, item.durationSeconds)
        }
    }
}

internal fun Review.stepFeedback(
    responses: Map<String, Response>,
    minute: Int,
    running: Set<String> = emptySet(),
): JSONArray =
    JSONArray(
        steps()
            .distinctBy { it.key }
            .map { step ->
                JSONObject()
                    .put("domain", step.domain)
                    .put("kind", step.kind?.name)
                    .put("minutesSinceDue", minute - step.at)
                    .put("completed", responses[step.key] == Response.DONE)
                    .put("inProgress", step.key in running)
            }
    )

/** Anchor a check to the previous decision. Repeated data refreshes cannot push it forward. */
internal fun NoticeState.planCheck(
    p: Profile,
    board: DailyBoard,
    minute: Int,
    review: Review?,
    waterEnabled: Boolean,
) {
    val previous = reviewAt?.takeIf { it > minute }
    val watchWater =
        waterEnabled &&
            p.waterAllowed &&
            (p.waterGoalMl == null || (board.water.recorded ?: 0) < p.waterGoalMl)
    val checkWater =
        if (watchWater) {
            val interval = board.hydration?.interval?.takeIf { it > 0 } ?: 60
            val last =
                maxOf(p.wake, board.lastDrinkMinute ?: p.wake, sent[ActionKind.WATER] ?: p.wake)
            (last + interval).takeIf { it > minute } ?: (minute + interval)
        } else null
    val reviewAction =
        review?.steps()?.minOfOrNull { step ->
            val start = maxOf(minute, step.at)
            // Use the next real change of activity, or a one-hour re-evaluation for long blocks.
            minOf(board.plan.current(start)?.end ?: p.night, start + 60)
        }
    reviewAt =
        listOfNotNull(previous, checkWater, reviewAction)
            .filter { it > minute && it < p.night }
            .minOrNull()
}
