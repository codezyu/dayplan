package com.codezyu.dayplan

import org.json.JSONObject

internal data class Applied(val plan: Plan, val summary: String)

/** Work back from the AI's intent, with fixed items, elapsed time and net work checked in Rust. */
internal fun Planner.applyAnalysis(
    profile: Profile,
    record: DayRecord,
    report: AnalysisResult,
    hold: Boolean,
    minute: Int,
    baseMinute: Int,
): Applied {
    val request = report.intent
    val prior = record.plan
    var next = prior
    val edits = mutableListOf<String>()
    val freeze = hold || request.holdActivity
    val pace = request.pace?.takeIf { record.changes.energy == Energy.AUTO }
    if (pace != null || request.pauseIn != null || request.holdActivity) {
        val deadline = request.pauseIn?.let { maxOf(minute, baseMinute + it) }
        val policy =
            BodyPolicy(
                JSONObject()
                    .put("light", freeze || pace == Pace.LIGHT)
                    .put("offscreen", deadline != null)
                    .put("pauseBy", deadline)
                    .put("holdActivity", freeze)
                    .toString()
            )
        val options =
            candidates(
                prior.date,
                profile,
                record.changes,
                Insight(regulation = policy),
                prior,
                minute,
            )
        val pick = options.choices.firstOrNull { it.pace == (pace ?: prior.pace) } ?: options.local
        if (pick.conflicts.isEmpty()) {
            val oldBreak = prior.blocks.firstOrNull { it.kind == Kind.PAUSE && it.start > minute }
            val newBreak = pick.blocks.firstOrNull { it.kind == Kind.PAUSE && it.start > minute }
            val movedBreak =
                request.pauseIn != null &&
                    newBreak != null &&
                    (oldBreak == null || newBreak.start < oldBreak.start)
            val held =
                freeze &&
                    prior.blocks.any { it.kind == Kind.MOVE && it.end > minute } &&
                    pick.blocks.none { it.kind == Kind.MOVE && it.end > minute }
            val switched = pace != null && prior.pace != pick.pace && pick.pace == pace
            if (held || movedBreak || switched) {
                next = pick
                if (held) edits.add("已暂缓可选活动")
                if (movedBreak) edits.add("短休改到 ${newBreak!!.start.clock()}")
                if (switched) edits.add("已改为${pick.pace.label}节奏")
            }
            if (request.pauseIn != null && !movedBreak && oldBreak?.start != newBreak?.start)
                edits.add("短休未提前")
        } else edits.add("保留原计划，${pick.conflicts.first()}")
    }
    val id = request.moveId
    if (id != null && request.moveIn != null) {
        val at = maxOf(minute, baseMinute + request.moveIn)
        val block = next.blocks.singleOrNull { it.id == id }
        val moved =
            if (
                block != null &&
                    block.start != at &&
                    id !in record.changes.skipped &&
                    id !in record.changes.deferred &&
                    !(freeze && block.kind == Kind.MOVE)
            )
                relocate(next, id, minute, at)
            else null
        if (moved != null && block != null) {
            edits.add("${block.kind.label}从 ${block.start.clock()} 调至 ${at.clock()}")
            next = moved
        } else if (block?.start != at) edits.add("没有符合条件的空档，未移动该项")
    }
    return Applied(next.copy(ai = true), edits.joinToString(" · ").ifEmpty { "原日程保持不变" })
}
