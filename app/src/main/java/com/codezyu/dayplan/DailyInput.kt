package com.codezyu.dayplan

import java.time.LocalDate

/**
 * One utterance, one preview. Keep calendar-only clauses out of food parsing and out of the
 * optional text request. A report about an earlier offline period never reserves future time.
 */
internal data class DailyInput(val observation: String, val local: CheckIn, val edits: List<Edit>) {
    companion object {
        private val boundaries =
            Regex(
                """[，,；;。！？!?\n]+|(?<=[^，,；;。！？!?\n])(?=(?:今晚|明晚|明天|明日|今天)(?:要|不|想|临时)?(?:加班|休假|请假|开会|不上班|工作|补班))"""
            )

        fun parse(
            text: String,
            today: LocalDate,
            profile: Profile,
            changes: (LocalDate) -> Changes,
            active: Set<Feeling> = emptySet(),
            lastDrink: Long? = null,
        ): DailyInput {
            val retained = mutableListOf<String>()
            val edits = linkedMapOf<LocalDate, Edit>()
            for (piece in text.split(boundaries).map(String::trim).filter(String::isNotEmpty)) {
                val tomorrow = "明天" in piece || "明晚" in piece || "明日" in piece
                val date = if (tomorrow) today.plusDays(1) else today
                val earlier = edits[date]
                val old = earlier?.changes ?: changes(date)
                val edit = IntentParser.parse(piece, today, profile, old)
                if (edit == null) {
                    retained += piece
                    continue
                }
                val record = CheckInParser.parse(piece, active, lastDrink)
                // Preserve "今天有点累" as the user's own observation. The AI judges its impact.
                if (!record.empty) {
                    retained += piece
                    if (
                        record.offlineMinutes != null ||
                            edit.changes.copy(energy = old.energy) == old
                    )
                        continue
                    if (
                        edit.changes.events != old.events &&
                            edit.changes.events.lastOrNull()?.working == false
                    )
                        continue
                }
                val summary =
                    listOfNotNull(earlier?.summary, edit.summary).distinct().joinToString("，")
                edits[date] = edit.copy(summary = summary)
            }
            val observation = if (edits.isEmpty()) text else retained.joinToString("，")
            return DailyInput(
                observation,
                CheckInParser.parse(observation, active, lastDrink),
                edits.values.toList(),
            )
        }
    }
}
