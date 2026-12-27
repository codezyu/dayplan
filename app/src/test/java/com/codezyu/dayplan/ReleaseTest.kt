package com.codezyu.dayplan

import java.io.File
import java.io.IOException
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
    fun parsesOfficialAssetAndBothRoutes() {
        val r = GitHub.parse(release().toString(), 2)!!
        assertEquals("0.2.0", r.version)
        assertEquals(200, r.code)
        assertEquals("支持应用内更新", r.notes)
        assertEquals(
            "https://api.github.com/repos/codezyu/dayplan/releases/assets/8",
            r.downloads.first(),
        )
        assertEquals(url, r.downloads.last())
        assertEquals(digest, r.sha256)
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
                "digest" to "",
                "digest" to "sha256:bad",
            )) {
            val json = release()
            json.getJSONArray("assets").getJSONObject(1).put(k, v)
            assertThrows(IOException::class.java) { GitHub.parse(json.toString(), 2) }
        }
    }

    @Test
    fun triesDirectLinkOnlyWhenApiFails() {
        val dest = File(tmp.root, "updates/Dayplan.apk")
        val release = GitHub.parse(release().toString(), 2)!!
        val attempted = mutableListOf<String>()
        GitHub.fetchVerified(release, dest) { route, file ->
            attempted += route
            if (route == url) file.writeText("abc") else throw IOException("offline")
        }
        assertEquals(release.downloads, attempted)
        assertTrue(GitHub.matches(dest, release))
        attempted.clear()
        GitHub.fetchVerified(release, dest) { route, file ->
            attempted += route
            file.writeText("abc")
        }
        assertEquals(listOf(release.downloads.first()), attempted)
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
