package com.codezyu.band

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.codezyu.band.ble.watchfaceBytes
import com.codezyu.band.data.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class FaceDownloadTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val folder=File(context.cacheDir,"catalog-test-"+System.nanoTime())

    @Test fun oneSelectedFileSurvivesRestartAndAnInterruptedUpdate(){
        val urls=mutableListOf<String>()
        var offline=false
        val catalog=FaceCatalog(folder){url->
            urls+=url
            val name=url.substringAfter("/watchfaces/")
            if(offline && name.endsWith("-2.webp"))throw IOException()
            if(url.startsWith("https://gh-proxy.org/")) byteArrayOf(9,7)
            else fixtureFile(name)
        }
        assertTrue(catalog.local().isEmpty())
        val first=catalog.refresh().single { it.id=="GlowPool" }
        assertFalse(urls.single().contains("proxy"))
        assertNotNull(catalog.thumbnail(first))
        assertTrue(urls.none { it.endsWith(".hwt") })
        catalog.download(first)
        assertTrue(urls.filter { it.endsWith(".hwt") }.all { it.endsWith("Band-GlowPool.hwt") })
        val updated=FaceTheme(JSONObject(first.metadata).put("version","future"))
        assertTrue(updated.differsFrom(first))
        offline=true
        assertTrue(runCatching{catalog.download(updated)}.isFailure)
        val restarted=FaceCatalog(folder){error("must be local")}
        assertEquals(first.version,restarted.local().single().version)
        assertEquals(first.version,restarted.cached().single { it.id==first.id }.version)
        val library=FaceLibrary(context,restarted)
        assertEquals(4,library.stageImages(first).size)
        assertArrayEquals(fixtureFile("Band-GlowPool.hwt").inputStream().use(::watchfaceBytes),library.read(first.uri).data)
        assertTrue(folder.listFiles()!!.none { it.name.endsWith(".part") })
        offline=false
        catalog.download(updated)
        assertEquals("future",restarted.local().single().version)
    }

    @Test fun directLinkImportsACompleteHwtWithoutSharingItsUrlWithAnAccelerator(){
        val calls=mutableListOf<String>()
        val raw=fixtureFile("Band-Spectrum.hwt")
        val catalog=FaceCatalog(folder){ url->calls+=url; if(url.endsWith("fail")) "html".toByteArray() else raw }
        val url="https://example.test/gift.hwt?private=only-here"
        val theme=catalog.importLink(url)
        assertEquals(listOf(url),calls)
        assertFalse(catalog.local().single().metadata.contains("private"))
        assertArrayEquals(raw.inputStream().use(::watchfaceBytes),catalog.read(theme.id).second.data)
        assertEquals(theme.id,catalog.importLink(url).id)
        assertTrue(runCatching { catalog.importLink("https://example.test/fail") }.isFailure)
        assertEquals(1,catalog.local().size)
    }
}
