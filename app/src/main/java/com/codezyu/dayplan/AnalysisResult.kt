package com.codezyu.dayplan

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal enum class Delivery {
    SILENT,
    IN_APP,
    NOTIFY,
    URGENT,
}

internal enum class ActionKind(val title: String) {
    REST("留点时间休息"),
    QUIET("暂停播放，安静一会儿"),
    WATER("如果还没喝水，方便时喝几口"),
    SCREEN("离开屏幕，看看远处"),
    MEAL("看看用餐安排"),
    MOVEMENT("起身走走，放松双肩"),
    WORKOUT("查看下班后的运动建议"),
    ROUTINE("按计划继续"),
    REVIEW("查看新的安排"),
    HELP("请留意当前情况，及时寻求帮助"),
}

internal enum class ActionEffect(val label: String) {
    HELPED("有帮助"),
    UNCHANGED("没变化"),
    UNSUITABLE("不合适"),
}

internal enum class Confidence(val label: String) {
    HIGH("把握较高"),
    MEDIUM("有一定把握"),
    LOW("仅供参考"),
}

internal data class Finding(
    val label: String,
    val detail: String,
    val ids: List<String>,
    val kind: ActionKind? = null,
    val domain: String? = null,
    val reason: String = "",
    val suggestion: String = "",
    val plannedAt: Int? = null,
    val adviceTitle: String? = null,
    val target: String? = null,
    val confidence: Confidence? = null,
    val actionable: Boolean = true,
    val durationSeconds: Int? = null,
    val noticeText: String? = null,
) {
    fun json() =
        JSONObject()
            .put("label", label)
            .put("detail", detail)
            .put("ids", JSONArray(ids))
            .put("kind", kind?.name)
            .put("domain", domain)
            .put("reason", reason)
            .put("suggestion", suggestion)
            .put("plannedAt", plannedAt)
            .put("adviceTitle", adviceTitle)
            .put("target", target)
            .put("confidence", confidence?.name)
            .put("actionable", actionable)
            .put("durationSeconds", durationSeconds)
            .put("noticeText", noticeText)

    companion object {
        fun read(o: JSONObject) =
            Finding(
                o.getString("label"),
                o.getString("detail"),
                o.getJSONArray("ids").strings(),
                o.textOrNull("kind")?.let { ActionKind.valueOf(it) },
                o.textOrNull("domain"),
                o.optString("reason"),
                o.optString("suggestion"),
                o.whole("plannedAt"),
                o.textOrNull("adviceTitle"),
                o.textOrNull("target"),
                Confidence.entries.firstOrNull { it.name == o.optString("confidence") },
                o.optBoolean("actionable", true),
                o.whole("durationSeconds"),
                o.textOrNull("noticeText"),
            )
    }
}

internal data class ScheduleIntent(
    val pace: Pace? = null,
    val pauseIn: Int? = null,
    val holdActivity: Boolean = false,
    val moveId: String? = null,
    val moveIn: Int? = null,
) {
    val adjusts
        get() = pace != null || pauseIn != null || holdActivity || moveId != null
}

/** Only a validated decision can reach the planner. Never parse action text as commands. */
internal data class AnalysisResult(
    val findings: List<Finding>,
    val action: Finding,
    val kind: ActionKind,
    val hold: List<Finding>,
    val delivery: Delivery,
    val question: String?,
    val reviewOn: List<String>,
    val evidence: Map<String, String>,
    val intent: ScheduleIntent = ScheduleIntent(),
    val applied: String = "",
    val remindInMinutes: Int = 0,
    val reminders: List<PlannedNotice> = emptyList(),
    val nextReview: Int? = null,
    val mealEstimates: List<EstimateMeal> = emptyList(),
    val requested: List<String> = AI_DOMAINS.keys.toList(),
    val mealIds: List<String> = emptyList(),
    val canSchedule: Boolean = true,
    val replacesReminders: Boolean = true,
    val afterWork: WorkoutAdvice? = null,
    val incompleteDecisions: Boolean = false,
) {
    fun finding(id: String) = findings.firstOrNull { it.domain == id }

    val missing
        get() = requested.filter { finding(it) == null }

    val unpriced
        get() = mealIds.filter { id -> mealEstimates.none { it.id == id } }

    fun encode(): String =
        JSONObject()
            .put("requested", JSONArray(requested))
            .put("mealIds", JSONArray(mealIds))
            .put("canSchedule", canSchedule)
            .put("replacesReminders", replacesReminders)
            .put("incompleteDecisions", incompleteDecisions)
            .put("afterWork", afterWork?.encode())
            .put("findings", JSONArray(findings.map { it.json() }))
            .put("action", action.json())
            .put("kind", kind.name)
            .put("hold", JSONArray(hold.map { it.json() }))
            .put("delivery", delivery.name)
            .put("question", question)
            .put("review", JSONArray(reviewOn))
            .put("evidence", JSONObject(evidence))
            .put("applied", applied)
            .put("remindInMinutes", remindInMinutes)
            .put("reminders", JSONArray(reminders.map { it.encode() }))
            .put("nextReview", nextReview)
            .put("meals", JSONArray(mealEstimates.map { it.json() }))
            .toString()

    companion object {
        fun parse(json: JSONObject, context: AnalysisContext): AnalysisResult? =
            runCatching {
                    val labels = linkedMapOf<String, String>()
                    fun basis(o: JSONObject): List<String> {
                        val ids = o.getJSONArray("basis").strings().distinct()
                        require(ids.any { it in context.personal })
                        ids.forEach { labels[it] = context.evidence.getValue(it) }
                        return ids
                    }
                    fun finding(o: JSONObject, title: String, extra: String) =
                        Finding(
                            requireNotNull(o.textOrNull(title)),
                            o.textOrNull(extra).orEmpty(),
                            basis(o),
                        )
                    val coverage = Coverage(context)
                    coverage.add(json)
                    val findings = coverage.findings()
                    require(findings.isNotEmpty())
                    findings
                        .flatMap { it.ids }
                        .forEach { labels[it] = context.evidence.getValue(it) }
                    val decisions = coverage.decisions
                    val advice = json.getJSONObject("action")
                    val main =
                        finding(advice, "text", "reason")
                            .copy(actionable = advice.optBoolean("actionable", true))
                    val kind = ActionKind.valueOf(advice.getString("kind").uppercase())
                    require(kind != ActionKind.WORKOUT)
                    val holds =
                        json.optJSONArray("hold").objects().map {
                            finding(it, "what", "release")
                                .copy(
                                    kind =
                                        it.textOrNull("kind")?.let { raw ->
                                            ActionKind.valueOf(raw.uppercase())
                                        }
                                )
                        }
                    val delivery = Delivery.valueOf(json.getString("delivery").uppercase())
                    val formatted =
                        requireNotNull(
                            ModelContract.actionText(
                                advice,
                                kind,
                                context.payload,
                                delivery == Delivery.NOTIFY,
                            )
                        )
                    val concrete =
                        if (
                            context.payload.optBoolean("requireActionSteps") &&
                                delivery !in setOf(Delivery.URGENT, Delivery.SILENT)
                        )
                            ModelContract.concreteText(advice, kind, context.payload)
                        else formatted
                    if (delivery == Delivery.NOTIFY) require(concrete != null && main.actionable)
                    val action =
                        main.copy(
                            label = concrete ?: formatted,
                            noticeText =
                                formatted.takeIf { delivery == Delivery.NOTIFY && it != concrete },
                            actionable = main.actionable && concrete != null,
                            durationSeconds =
                                advice.whole("durationSeconds")?.takeIf {
                                    kind in ModelContract.timedKinds
                                },
                        )
                    val delay = json.whole("remindInMinutes")?.takeIf { it in 0..DAY }
                    if (delivery == Delivery.NOTIFY) {
                        require(
                            delay != null &&
                                delay < (context.payload.whole("minutesUntilBed") ?: DAY) &&
                                coverage.permitted(kind) &&
                                holds.none { it.kind == kind }
                        )
                    }
                    val plan = json.optJSONObject("plan") ?: JSONObject()
                    val shift = plan.optJSONObject("move")
                    val moveId = shift?.let { context.movable.getValue(it.getString("target")) }
                    val target =
                        shift?.let {
                            requireNotNull(it.whole("startInMinutes")).also { n ->
                                require(n in 0..DAY)
                            }
                        }
                    val pause =
                        if (plan.isNull("pauseInMinutes")) null
                        else
                            requireNotNull(plan.whole("pauseInMinutes")).also {
                                require(it in 0..DAY)
                            }
                    val intent =
                        ScheduleIntent(
                            plan.textOrNull("pace")?.let { Pace.valueOf(it.uppercase()) },
                            pause,
                            plan.optBoolean("holdActivity"),
                            moveId,
                            target,
                        )
                    if (intent.adjusts) basis(plan)
                    if (
                        delivery == Delivery.NOTIFY &&
                            intent.holdActivity &&
                            kind == ActionKind.MOVEMENT
                    )
                        return null
                    val raw = json.optJSONArray("reminders")
                    val reminders =
                        raw.validRows().mapNotNull(coverage::notice).filter {
                            coverage.valid(it.refs)
                        }
                    val suppressed = holds.mapNotNull { it.kind }.toSet()
                    val directed = decisions.mapNotNull { it.notice }
                    val notices =
                        (directed + reminders)
                            .filter {
                                it.kind !in suppressed &&
                                    !(it.kind == ActionKind.MOVEMENT && intent.holdActivity) &&
                                    !(delivery == Delivery.NOTIFY &&
                                        kind == it.kind &&
                                        delay == it.delay)
                            }
                            .distinctBy { it.kind to it.delay }
                    AnalysisResult(
                        findings,
                        action.copy(
                            plannedAt =
                                if (delivery == Delivery.NOTIFY && delay != null)
                                    context.time.toLocalTime().minuteOfDay() + delay
                                else null
                        ),
                        kind,
                        holds,
                        delivery,
                        json.textOrNull("question"),
                        json.optJSONArray("reviewOn").strings(),
                        labels,
                        intent,
                        remindInMinutes = delay ?: 0,
                        reminders = notices,
                        // A missing or truncated list cannot cancel pending actions.
                        replacesReminders =
                            raw != null &&
                                raw.length() == reminders.size &&
                                coverage.decisionsComplete,
                        incompleteDecisions = !coverage.decisionsComplete,
                        requested = coverage.domains,
                        afterWork = coverage.workout(json),
                        mealIds = coverage.meals,
                        nextReview =
                            listOfNotNull(
                                    json.whole("nextReviewInMinutes")?.takeIf { it in 1..DAY },
                                    decisions.mapNotNull { it.reviewIn }.minOrNull(),
                                )
                                .minOrNull(),
                        mealEstimates =
                            json
                                .optJSONArray("mealEstimates")
                                .objects()
                                .mapNotNull(EstimateMeal::parse)
                                .filter { it.id in coverage.meals }
                                .distinctBy { it.id },
                    )
                }
                .getOrNull()

        /** A malformed schedule cannot issue commands or erase the valid findings. */
        fun observationsOnly(json: JSONObject, context: AnalysisContext): AnalysisResult? {
            val ids = Coverage(context)
            ids.add(json)
            val fields = ids.merge(JSONObject())
            val estimates =
                fields.optJSONArray("mealEstimates").objects().mapNotNull(EstimateMeal::parse)
            val findings = ids.findings()
            if (findings.isEmpty() && estimates.isEmpty()) return null
            return AnalysisResult(
                findings,
                Finding("本轮仅更新分析", "行动依据不完整，保留上次有效安排。", emptyList()),
                ActionKind.REVIEW,
                emptyList(),
                Delivery.IN_APP,
                null,
                emptyList(),
                context.evidence.filterKeys { key -> findings.any { key in it.ids } },
                mealEstimates = estimates,
                requested = ids.domains,
                afterWork = ids.workout(fields),
                mealIds = ids.meals,
                canSchedule = false,
                incompleteDecisions = true,
            )
        }

        // Historical results contain the applied outcome. They cannot reissue old commands.
        fun decode(text: String): AnalysisResult {
            val o = JSONObject(text)
            val refs = o.getJSONObject("evidence")
            return AnalysisResult(
                o.getJSONArray("findings").objects().map(Finding::read),
                Finding.read(o.getJSONObject("action")),
                ActionKind.valueOf(o.getString("kind")),
                o.getJSONArray("hold").objects().map(Finding::read),
                Delivery.valueOf(o.getString("delivery")),
                o.textOrNull("question"),
                o.getJSONArray("review").strings(),
                refs.keys().asSequence().associateWith { refs.getString(it) },
                applied = o.getString("applied"),
                remindInMinutes = o.optInt("remindInMinutes"),
                reminders =
                    o.optJSONArray("reminders").objects().mapNotNull {
                        PlannedNotice.parse(it)?.copy(until = it.whole("until"))
                    },
                requested =
                    if (o.has("requested")) o.optJSONArray("requested").strings() else emptyList(),
                mealIds = o.optJSONArray("mealIds").strings(),
                canSchedule = o.optBoolean("canSchedule", true),
                replacesReminders = o.optBoolean("replacesReminders", true),
                incompleteDecisions = o.optBoolean("incompleteDecisions"),
                afterWork = o.optJSONObject("afterWork")?.let(WorkoutAdvice::decode),
                nextReview = o.whole("nextReview"),
                mealEstimates = o.optJSONArray("meals").objects().mapNotNull(EstimateMeal::parse),
            )
        }
    }
}

internal data class Review(
    val id: Long,
    val day: LocalDate,
    val minute: Int,
    val token: String,
    val result: AnalysisResult,
    val effect: ActionEffect? = null,
)
