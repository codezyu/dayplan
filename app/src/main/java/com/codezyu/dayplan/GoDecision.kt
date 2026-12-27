package com.codezyu.dayplan

import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

/** The entire outbound payload is built here. No free text, package names or raw records. */
object GoDecision {
    const val MODEL = "jev-1.14"
    const val ENDPOINT = "https://opencode.ai/inference/go/systemone/v1/systemone"
    private const val QUESTION = "day_plan"

    fun request(
        candidates: List<Plan>,
        changes: Changes,
        insight: Insight,
        knowledge: Knowledge,
    ): JSONObject {
        val criteria = JSONObject()
        for (plan in candidates) {
            val pauses = plan.blocks.filter { it.kind == Kind.PAUSE }
            val move = plan.blocks.firstOrNull { it.kind == Kind.MOVE }
            criteria.put(
                plan.pace.name,
                buildString {
                    append("Net work ${plan.workMinutes} min. ")
                    append(
                        "Screen breaks: " +
                            pauses
                                .joinToString { "${it.start.clock()} for ${it.length} min" }
                                .ifBlank { "none" }
                    )
                    append(
                        ". Optional light activity: " +
                            (move?.let { "${it.start.clock()} for ${it.length} min" } ?: "none")
                    )
                },
            )
        }
        val cards =
            candidates
                .flatMap { it.blocks }
                .flatMap { it.evidence }
                .toSet()
                .filter { it in setOf("W01", "W02", "M01", "S06") }
        val state = buildString {
            appendLine(
                "Scheduling the user's day. All options respect the user's fixed commitments."
            )
            appendLine(
                "Self-reported energy: ${changes.energy.takeUnless { it == Energy.AUTO }?.name ?: "unknown"}."
            )
            val sleep =
                when {
                    insight.delta == null -> "unknown"
                    Signal.SHORT_SLEEP in insight.signals -> "shorter than usual"
                    else -> "near or above usual"
                }
            appendLine("Estimated sleep vs recent baseline: $sleep.")
            appendLine(
                "Local pacing estimate: ${insight.status.name}. Prefer shorter focus blocks for EASE. Honor explicit user preferences."
            )
            appendLine(
                "Explicit recent break deferrals: ${insight.laterBreaks}. Confirmed breaks: ${insight.completedBreaks}."
            )
            cards.forEach { id -> appendLine(knowledge.cards.getValue(id).claim) }
        }
        val question =
            JSONObject()
                .put("type", "choice")
                .put(
                    "instructions",
                    "Select the most suitable plan for today's energy, recent break preferences and working hours. Prefer regular breaks if uncertain. Do not assume missing data.",
                )
                .put("criteria", criteria)
        return JSONObject()
            .put("model", MODEL)
            .put("state", state)
            .put("questions", JSONObject().put(QUESTION, question))
    }

    fun choice(json: JSONObject, options: List<Plan>): Plan? {
        val answer = json.optJSONObject("answers")?.optJSONObject(QUESTION) ?: return null
        val id = answer.optString("choice")
        return options
            .singleOrNull { it.pace.name == id && it.conflicts.isEmpty() }
            ?.copy(ai = true)
    }

    fun send(key: String, body: JSONObject, options: List<Plan>): Plan? {
        val conn = URL(ENDPOINT).openConnection() as HttpsURLConnection
        return try {
            conn.requestMethod = "POST"
            conn.instanceFollowRedirects = false
            conn.doOutput = true
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", "Dayplan/0.1 (Android)")
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) return null
            val raw = conn.inputStream.bufferedReader().use { it.readText() }
            choice(JSONObject(raw), options)
        } finally {
            conn.disconnect()
        }
    }
}
