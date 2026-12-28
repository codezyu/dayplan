package com.codezyu.dayplan

import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

/** Only expose the status code, never the request, key or server response. */
internal class GoFailure(val status: Int) : java.io.IOException() {
    val hint
        get() =
            when (status) {
                401,
                403 -> "OpenCode Go 未授权，请检查密钥和订阅权限"
                429 -> "OpenCode Go 已限流，请稍后重试"
                in 500..599 -> "OpenCode Go 服务暂时不可用"
                else -> "OpenCode Go 请求未成功（HTTP $status）"
            }
}

/** Shared transport. Callers own separate, explicit request schemas. */
internal object GoHttp {
    private val session = java.util.UUID.randomUUID().toString()

    fun post(endpoint: String, key: String, body: JSONObject, timeout: Int = 12000): JSONObject? {
        val conn = URL(endpoint).openConnection() as HttpsURLConnection
        return try {
            conn.requestMethod = "POST"
            conn.instanceFollowRedirects = false
            conn.doOutput = true
            conn.connectTimeout = 8000
            conn.readTimeout = timeout
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", "Dayplan/${BuildConfig.VERSION_NAME} (Android)")
            conn.setRequestProperty("x-opencode-session", session)
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            if (status !in 200..299) throw GoFailure(status)
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        } finally {
            conn.disconnect()
        }
    }
}
