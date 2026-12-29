package com.codezyu.dayplan

import org.json.JSONObject

data class Evidence(
    val id: String,
    val claim: String,
    val limit: String,
    val source: String,
    val section: String,
    val url: String,
    val whenAll: Map<String, String>,
)

class Knowledge(json: String) {
    private val pack = JSONObject(json)
    val version: String = pack.getString("version")
    val drinkReference: IntRange? =
        pack
            .getJSONArray("cards")
            .validRows()
            .firstOrNull { it.optString("id") == "N05" }
            ?.getJSONObject("source_values")
            ?.let { it.getInt("minMl")..it.getInt("maxMl") }
    val cards: Map<String, Evidence> = buildMap {
        val all = pack.getJSONArray("cards")
        repeat(all.length()) { i ->
            val card = all.getJSONObject(i)
            val publisher = pack.getJSONObject("sources").getJSONObject(card.getString("source"))
            val id = card.getString("id")
            val conditions = card.getJSONObject("when")
            put(
                id,
                Evidence(
                    id,
                    card.getString("claim"),
                    card.getString("limit"),
                    publisher.getString("publisher"),
                    card.getString("section"),
                    publisher.getString("url"),
                    conditions.keys().asSequence().associateWith { conditions.get(it).toString() },
                ),
            )
        }
    }
}
