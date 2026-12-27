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
    QUIET("安静休息一会儿"),
    SCREEN("暂时离开屏幕"),
    MEAL("看看用餐安排"),
    MOVEMENT("留意活动安排"),
    ROUTINE("按计划继续"),
    REVIEW("查看新的安排"),
    HELP("请留意当前情况，及时寻求帮助"),
}

internal enum class ActionEffect(val label: String) {
    HELPED("有帮助"),
    UNCHANGED("没变化"),
    UNSUITABLE("不合适"),
}

internal data class Finding(val label: String, val detail: String, val ids: List<String>) {
    fun json() = JSONObject().put("label", label).put("detail", detail).put("ids", JSONArray(ids))

    companion object {
        fun read(o: JSONObject) =
            Finding(o.getString("label"), o.getString("detail"), o.getJSONArray("ids").strings())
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
) {
    fun encode(): String =
        JSONObject()
            .put("findings", JSONArray(findings.map { it.json() }))
            .put("action", action.json())
            .put("kind", kind.name)
            .put("hold", JSONArray(hold.map { it.json() }))
            .put("delivery", delivery.name)
            .put("question", question)
            .put("review", JSONArray(reviewOn))
            .put("evidence", JSONObject(evidence))
            .put("applied", applied)
            .toString()

    companion object {
        const val contract =
            """
严格返回单个 JSON 对象。事实与引用范围仅限 data.facts、schedule 和 knowledge 的 id。要有个人事实支持，禁止自造引用。
{"assessments":[{"state":"当前状态","basis":["事实编号"],"unknown":"不确定的地方"}],"action":{"text":"一句可执行建议","kind":"REST","basis":["事实编号"]},"hold":[{"what":"暂缓内容","release":"解除条件","basis":["事实编号"]}],"plan":{"pace":null,"pauseInMinutes":null,"holdActivity":false,"move":null,"basis":[]},"delivery":"in_app","reviewOn":["触发重新判断的事件"],"question":null}
action.kind 只能是 REST、QUIET、SCREEN、MEAL、MOVEMENT、ROUTINE、REVIEW、HELP。delivery 只能是 silent、in_app、notify、urgent。hold 和 reviewOn 可为空数组。plan 只输出实际需要的调整，默认不变。pace 仅可为 LIGHT、USUAL、LONG 或 null，尊重本人对精力的修正。pauseInMinutes 是几分钟后提前工间短休，holdActivity 表示暂缓可选运动。move 可用 {"target":"可移动时段编号","startInMinutes":0} 表示相对现在移动到可用空档，时长保留。任何调整必须在 plan.basis 中给出事实依据，不能仅引用通用知识。不要在正文里声称已执行。
"""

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
                    val findings =
                        json.getJSONArray("assessments").objects().map {
                            finding(it, "state", "unknown")
                        }
                    require(findings.isNotEmpty())
                    val advice = json.getJSONObject("action")
                    val action = finding(advice, "text", "reason")
                    val kind = ActionKind.valueOf(advice.getString("kind").uppercase())
                    val holds =
                        json.optJSONArray("hold").objects().map { finding(it, "what", "release") }
                    val delivery = Delivery.valueOf(json.getString("delivery").uppercase())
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
                    AnalysisResult(
                        findings,
                        action,
                        kind,
                        holds,
                        delivery,
                        json.textOrNull("question"),
                        json.optJSONArray("reviewOn").strings(),
                        labels,
                        intent,
                    )
                }
                .getOrNull()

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
