package com.codezyu.dayplan

import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReleaseTest {
    @get:Rule val tmp = TemporaryFolder()

    private val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val url =
        "https://github.com/codezyu/dayplan/releases/download/v0.2.0/Dayplan-v0.2.0.apk"
    private val accelerated = DownloadRoute(DownloadSource.ACCELERATED, "https://gh-proxy.org/$url")
    private val api =
        DownloadRoute(
            DownloadSource.GITHUB_API,
            "https://api.github.com/repos/codezyu/dayplan/releases/assets/8",
        )
    private val direct = DownloadRoute(DownloadSource.GITHUB_DIRECT, url)

    private fun release() =
        JSONObject().apply {
            put("tag_name", "v0.2.0")
            put("body", "支持应用内更新")
            val apk =
                JSONObject()
                    .put("name", "Dayplan-v0.2.0.apk")
                    .put("id", 8L)
                    .put("size", 3L)
                    .put("digest", "sha256:$digest")
                    .put("browser_download_url", url)
            put(
                "assets",
                JSONArray().put(JSONObject().put("name", "Dayplan-v0.2.0.apk.sha256")).put(apk),
            )
        }

    @Test
    fun usesAcceleratorBeforeBothOfficialRoutes() {
        val r = GitHub.parse(release().toString(), 2)!!
        assertEquals("0.2.0", r.version)
        assertEquals(200, r.code)
        assertEquals("支持应用内更新", r.notes)
        assertEquals(listOf(accelerated, api, direct), r.downloads)
        assertEquals(digest, r.sha256)
    }

    @Test
    fun missingAssetIdStillHasAcceleratedAndDirectLinks() {
        val json = release()
        json.getJSONArray("assets").getJSONObject(1).remove("id")
        val r = GitHub.parse(json.toString(), 2)!!
        assertEquals(listOf(accelerated, direct), r.downloads)
    }

    @Test
    fun onlyAcceleratedDownloadsAllowTheProxy() {
        val proxy = URL(accelerated.url)
        assertTrue(GitHub.allowed(proxy, DownloadSource.ACCELERATED))
        assertFalse(GitHub.allowed(proxy, null))
        assertFalse(GitHub.allowed(proxy, DownloadSource.GITHUB_API))
        assertFalse(GitHub.allowed(proxy, DownloadSource.GITHUB_DIRECT))
        for (source in DownloadSource.entries) {
            assertFalse(GitHub.allowed(URL("http://gh-proxy.org/$url"), source))
            assertFalse(GitHub.allowed(URL("https://gh-proxy.org.example.com/$url"), source))
            assertTrue(
                GitHub.allowed(URL("https://release-assets.githubusercontent.com/file.apk"), source)
            )
        }
        assertTrue(
            GitHub.allowed(
                URL("https://api.github.com/repos/codezyu/dayplan/releases/latest"),
                null,
            )
        )
    }

    @Test
    fun ignoresEqualOlderDraftAndPrerelease() {
        assertNull(GitHub.parse(release().toString(), 200))
        assertNull(GitHub.parse(release().toString(), 201))
        for (flag in listOf("draft", "prerelease")) {
            assertNull(GitHub.parse(release().put(flag, true).toString(), 2))
        }
    }

    @Test
    fun rejectsMissingUnrelatedAndUnverifiableFiles() {
        assertThrows(IOException::class.java) {
            GitHub.parse(release().put("assets", JSONArray()).toString(), 2)
        }
        for ((k, v) in
            listOf(
                "name" to "Other.apk",
                "browser_download_url" to url.replace("dayplan", "other"),
                "browser_download_url" to accelerated.url,
                "digest" to "",
                "digest" to "sha256:bad",
            )) {
            val json = release()
            json.getJSONArray("assets").getJSONObject(1).put(k, v)
            assertThrows(IOException::class.java) { GitHub.parse(json.toString(), 2) }
        }
    }

    @Test
    fun verifiedAcceleratorDoesNotContactFallbacks() {
        val dest = File(tmp.root, "updates/Dayplan.apk")
        val release = GitHub.parse(release().toString(), 2)!!
        val attempted = mutableListOf<DownloadRoute>()
        GitHub.fetchVerified(release, dest) { route, file ->
            attempted += route
            file.writeText("abc")
        }
        assertEquals(listOf(accelerated), attempted)
        assertTrue(GitHub.matches(dest, release))
    }

    @Test
    fun timeoutOrInvalidMirrorFileRetriesApiWithTheOfficialDigest() {
        val dest = File(tmp.root, "updates/Dayplan.apk")
        val release = GitHub.parse(release().toString(), 2)!!
        for (response in listOf(null, "ab", "xyz")) {
            val attempted = mutableListOf<DownloadRoute>()
            GitHub.fetchVerified(release, dest) { route, file ->
                attempted += route
                when (route) {
                    accelerated -> file.writeText(response ?: throw SocketTimeoutException())
                    api -> file.writeText("abc")
                    else -> fail("Unexpected route")
                }
            }
            assertEquals(listOf(accelerated, api), attempted)
            assertTrue(GitHub.matches(dest, release))
        }
    }

    @Test
    fun fallsBackToDirectAfterInterruptedMirrorAndFailedApi() {
        val dest = File(tmp.root, "updates/Dayplan.apk")
        val release = GitHub.parse(release().toString(), 2)!!
        val attempted = mutableListOf<DownloadRoute>()
        GitHub.fetchVerified(release, dest) { route, file ->
            attempted += route
            if (route == accelerated) file.writeText("a")
            if (route == direct) file.writeText("abc") else throw IOException("offline")
        }
        assertEquals(listOf(accelerated, api, direct), attempted)
        assertTrue(GitHub.matches(dest, release))
    }

    @Test
    fun badDownloadNeverReplacesVerifiedPackage() {
        val dest = tmp.newFile("Dayplan.apk").apply { writeText("abc") }
        val release = GitHub.parse(release().toString(), 2)!!
        for (bad in listOf("ab", "xyz")) {
            assertThrows(IOException::class.java) {
                GitHub.fetchVerified(release, dest) { _, part -> part.writeText(bad) }
            }
            assertTrue(GitHub.matches(dest, release))
            assertEquals(listOf("Dayplan.apk"), tmp.root.listFiles()!!.map { it.name })
        }
    }
}
