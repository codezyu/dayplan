package com.codezyu.dayplan

import org.json.JSONArray
import org.json.JSONObject

/** OpenCode Go chat. Only the explicitly constructed JSON below can leave the device. */
internal class GoClient(
    private val send: (String, JSONObject) -> JSONObject? = { key, body ->
        GoHttp.post("https://opencode.ai/inference/go/openai/v1/chat/completions", key, body, 90000)
    }
) {
    companion object {
        const val MODEL = "deepseek-v4.1-flash"
    }

    fun request(settings: AiSettings, task: PromptTask, payload: JSONObject): JSONObject {
        val protocol =
            when (task) {
                PromptTask.UNDERSTAND -> Prompts.understand
                PromptTask.ANALYSE -> Prompts.analyse
            }
        val message =
            JSONObject()
                .put("contract", ModelContract.VERSION)
                .put("task", task.name)
                .put("format", protocol)
                .put("data", payload)
        return JSONObject()
            .put("model", MODEL)
            .put("stream", false)
            .put("response_format", JSONObject().put("type", "json_object"))
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", settings.systemPrompt))
                    .put(JSONObject().put("role", "user").put("content", message.toString())),
            )
    }

    fun complete(key: String, request: JSONObject): JSONObject? {
        if (key.isBlank()) return null
        val root = send(key, request) ?: return null
        return runCatching {
                val choice = root.getJSONArray("choices").getJSONObject(0)
                if (choice.optString("finish_reason", "stop") != "stop") return null
                val content =
                    choice
                        .getJSONObject("message")
                        .getString("content")
                        .trim()
                        .removePrefix("```json")
                        .removePrefix("```")
                        .removeSuffix("```")
                        .trim()
                JSONObject(content)
            }
            .getOrNull()
    }
}

internal fun JSONObject.textOrNull(key: String) =
    (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

internal fun JSONObject.whole(key: String) =
    (opt(key) as? Number)?.let { n -> n.toInt().takeIf { it.toDouble() == n.toDouble() } }

internal fun JSONArray?.objects() =
    if (this == null) emptyList() else List(length()) { getJSONObject(it) }
