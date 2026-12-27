package com.codezyu.dayplan

import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

private const val PROJECT = "codezyu/dayplan"
private const val API = "https://api.github.com/repos/$PROJECT/releases"

internal data class Release(
    val version: String,
    val code: Int,
    val notes: String,
    val bytes: Long,
    val sha256: String,
    val downloads: List<String>,
)

internal object GitHub {
    private val versionTag = Regex("""v(\d+)\.(\d{1,2})\.(\d{1,2})""")

    fun parse(response: String, installed: Int): Release? {
        val json = JSONObject(response)
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
        val tag = json.getString("tag_name")
        val (major, minor, patch) =
            versionTag.matchEntire(tag)?.destructured ?: throw IOException("无法识别发布版本")
        val version = tag.drop(1)
        val code = major.toInt() * 10000 + minor.toInt() * 100 + patch.toInt()
        if (code <= installed) return null

        val name = "Dayplan-$tag.apk"
        val assets = json.getJSONArray("assets")
        val asset =
            (0 until assets.length())
                .map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name") == name } ?: throw IOException("新版安装包还未上传")
        val direct = "https://github.com/$PROJECT/releases/download/$tag/$name"
        val digest = asset.optString("digest")
        if (
            asset.optString("browser_download_url") != direct ||
                !digest.matches(Regex("sha256:[a-fA-F0-9]{64}")) ||
                asset.optLong("size") <= 0
        )
            throw IOException("GitHub 上的安装包信息不完整")
        val id = asset.optLong("id")
        val routes = if (id > 0) listOf("$API/assets/$id", direct) else listOf(direct)
        return Release(
            version,
            code,
            json.optString("body").trim().take(2000),
            asset.getLong("size"),
            digest.removePrefix("sha256:").lowercase(),
            routes,
        )
    }

    // This client only requests public release metadata and files. It has no account or schedule
    // access.
    private fun <T> get(url: String, consume: (HttpsURLConnection) -> T): T {
        var target = URL(url)
        repeat(6) {
            val host = target.host.lowercase()
            if (
                target.protocol != "https" ||
                    !(host == "api.github.com" ||
                        host == "github.com" ||
                        host.endsWith(".githubusercontent.com"))
            )
                throw IOException("安装包下载地址无效")
            val http = target.openConnection() as HttpsURLConnection
            try {
                http.instanceFollowRedirects = false
                http.useCaches = false
                http.connectTimeout = 15000
                http.readTimeout = 30000
                http.setRequestProperty("User-Agent", "Dayplan-Android")
                if (target.toString().startsWith("$API/assets/"))
                    http.setRequestProperty("Accept", "application/octet-stream")
                when (val status = http.responseCode) {
                    200 -> return consume(http)
                    301,
                    302,
                    303,
                    307,
                    308 ->
                        target =
                            URL(
                                target,
                                http.getHeaderField("Location") ?: throw IOException("下载地址缺失"),
                            )
                    403,
                    429 -> throw IOException("GitHub 请求受限，请稍后重试")
                    404 -> throw IOException("未找到公开发布的版本")
                    else -> throw IOException("GitHub 返回 $status，请稍后重试")
                }
            } finally {
                http.disconnect()
            }
        }
        throw IOException("下载跳转次数过多")
    }

    fun latest(installed: Int): Release? =
        get("$API/latest") { connection ->
            connection.inputStream.bufferedReader().use { parse(it.readText(), installed) }
        }

    fun matches(file: File, release: Release): Boolean {
        if (!file.isFile || file.length() != release.bytes) return false
        val hasher = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                hasher.update(buffer, 0, n)
            }
        }
        return hasher.digest().joinToString("") { "%02x".format(it) } == release.sha256
    }

    fun download(release: Release, dest: File, progress: (Int) -> Unit) {
        fetchVerified(release, dest) { url, part ->
            progress(0)
            get(url) { connection ->
                connection.inputStream.use { input ->
                    part.outputStream().buffered().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            copied += n
                            progress((copied * 100 / release.bytes).coerceAtMost(100).toInt())
                        }
                    }
                }
            }
        }
    }

    internal fun fetchVerified(release: Release, dest: File, fetch: (String, File) -> Unit) {
        dest.parentFile?.mkdirs()
        val part = File.createTempFile("dayplan-", ".part", dest.parentFile)
        try {
            for ((index, url) in release.downloads.withIndex()) {
                try {
                    fetch(url, part)
                    if (!matches(part, release)) throw IOException("安装包校验失败，请重试")
                    Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    return
                } catch (e: IOException) {
                    if (index == release.downloads.lastIndex) throw e
                }
            }
        } finally {
            part.delete()
        }
    }
}
