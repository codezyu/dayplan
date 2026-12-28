package com.codezyu.dayplan

import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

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
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        } finally {
            conn.disconnect()
        }
    }
}
