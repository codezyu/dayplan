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
private const val ACCELERATOR = "gh-proxy.org"

internal enum class DownloadSource(val label: String) {
    ACCELERATED("加速线路"),
    GITHUB_API("GitHub 接口"),
    GITHUB_DIRECT("GitHub 直连"),
}

internal data class DownloadRoute(val source: DownloadSource, val url: String)

internal data class Release(
    val version: String,
    val code: Int,
    val notes: String,
    val bytes: Long,
    val sha256: String,
    val downloads: List<DownloadRoute>,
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
        val routes = buildList {
            add(DownloadRoute(DownloadSource.ACCELERATED, "https://$ACCELERATOR/$direct"))
            if (id > 0) add(DownloadRoute(DownloadSource.GITHUB_API, "$API/assets/$id"))
            add(DownloadRoute(DownloadSource.GITHUB_DIRECT, direct))
        }
        return Release(
            version,
            code,
            json.optString("body").trim().take(2000),
            asset.getLong("size"),
            digest.removePrefix("sha256:").lowercase(),
            routes,
        )
    }

    // Only the accelerated APK request may reach the proxy, including on redirects.
    // Version metadata and the expected digest always come from GitHub.
    internal fun allowed(target: URL, source: DownloadSource?): Boolean {
        val host = target.host.lowercase()
        return target.protocol == "https" &&
            (host == "api.github.com" ||
                host == "github.com" ||
                host.endsWith(".githubusercontent.com") ||
                (source == DownloadSource.ACCELERATED && host == ACCELERATOR))
    }

    private fun <T> get(
        url: String,
        source: DownloadSource? = null,
        consume: (HttpsURLConnection) -> T,
    ): T {
        val accelerated = source == DownloadSource.ACCELERATED
        var target = URL(url)
        repeat(6) {
            if (!allowed(target, source)) throw IOException("安装包下载地址无效")
            val http = target.openConnection() as HttpsURLConnection
            try {
                http.instanceFollowRedirects = false
                http.useCaches = false
                http.connectTimeout = if (accelerated) 5000 else 15000
                http.readTimeout = if (accelerated) 10000 else 30000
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

    fun download(release: Release, dest: File, progress: (DownloadSource, Int) -> Unit) {
        fetchVerified(release, dest) { route, part ->
            progress(route.source, 0)
            get(route.url, route.source) { connection ->
                connection.inputStream.use { input ->
                    part.outputStream().buffered().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            copied += n
                            progress(
                                route.source,
                                (copied * 100 / release.bytes).coerceAtMost(100).toInt(),
                            )
                        }
                    }
                }
            }
        }
    }

    internal fun fetchVerified(release: Release, dest: File, fetch: (DownloadRoute, File) -> Unit) {
        dest.parentFile?.mkdirs()
        val part = File.createTempFile("dayplan-", ".part", dest.parentFile)
        try {
            for ((index, route) in release.downloads.withIndex()) {
                try {
                    fetch(route, part)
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
