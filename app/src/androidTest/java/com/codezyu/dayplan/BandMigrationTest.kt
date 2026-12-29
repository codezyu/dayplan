package com.codezyu.dayplan

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.codezyu.band.data.BandCore
import com.codezyu.band.data.HealthStore
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BandMigrationTest {
    private val id = "migrate-" + UUID.randomUUID()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val home = File(app.cacheDir, id).apply { mkdirs() }
    private val prefs = mutableSetOf<String>()
    private val ctx =
        object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = home

            override fun getFilesDir() = home

            override fun getSharedPreferences(name: String, mode: Int) =
                app.getSharedPreferences("$id-$name".also(prefs::add), mode)
        }
    private val day = LocalDate.of(2025, 5, 15)
    private val zone = ZoneId.systemDefault()
    private val start = day.atStartOfDay(zone).toEpochSecond()
    private val archive = File(home, "band-transfer/band.zip")
    private val health = HealthStore(ctx)
    private val migration = BandMigration(ctx)
    private val old = Store(ctx, "$id.db")
    private val reader =
        BandReader(old, health) { ctx.getSharedPreferences("device", 0).contains("address") }

    @After
    fun cleanup() {
        old.close()
        app.deleteDatabase("$id.db")
        prefs.forEach { app.deleteSharedPreferences(it) }
        home.deleteRecursively()
    }

    private fun seedOld() {
        old.save(Profile(dinner = 1090))
        old.recordCheckIn(CheckIn(waterMl = 230), start * 1000)
        old.bandTimelineGranted = true
        old.replaceBand(
            0,
            start + 500,
            sequenceOf(
                BandSample(start + 20, "steps", 15),
                BandSample(start + 90, "steps", 25),
                BandSample(start + 150, "energy", 12500),
                BandSample(start - 1200, "stage", start + 300, 2, 1),
            ),
            (start + 500) * 1000,
            (start + 451) * 1000,
            (start + 435) * 1000,
        )
    }

    private fun incoming(bad: Boolean = false) {
        val file = File(home, "standalone.db")
        BandCore.run(
            file.path,
            "ingest",
            """{"points":[[${start+90},"steps",35],[${start+270},"energy",15200],[${start+310},"hr",66]],"stages":[[${start+300},${start+10800},3,2]]}""",
        )
        archive.parentFile!!.mkdirs()
        ZipOutputStream(archive.outputStream()).use { zip ->
            fun put(name: String, data: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
            put(
                "settings.json",
                """{
                "device":{"address":["string","00:00:00:00:00:01"],"client":["string","fixture"],"key":["string","fixture"],"identity":["string","fixture"],"features":["set",["1","3"]]},
                "forwarding":{"enabled":["boolean",true],"packages":["set",["com.codezyu.dayplan"]]},
                "preferences":{"goal":["int",475]},"history":{"lastSync":["long",${(start+400)*1000}]},"face-titles":{}
            }"""
                    .toByteArray(),
            )
            put("band.db", if (bad) byteArrayOf(1, 2, 3) else file.readBytes())
            put("face-photos/test.png", byteArrayOf(9, 8, 7))
            put("complete", "band-1".toByteArray())
        }
    }

    @Test
    fun directConnectionReusesHistoryWithNoStandaloneApplication() {
        seedOld()
        val view = reader.read(day, zone)
        assertEquals(40, view.days.first().steps)
        assertEquals(12, view.days.first().energyKcal)
        assertNull(old.bandStamp())
        assertTrue(old.bandSamples(0, Long.MAX_VALUE).isEmpty())
        assertSame(view, reader.read(day, zone))
        assertEquals(40, health.load(day, 1).day.metrics["steps"])
        health.ingest(JSONObject("""{"points":[[${start+155},"energy",6500]]}"""))
        reader.invalidate()
        assertEquals(19, reader.read(day, zone).days.first().energyKcal)
        assertEquals(19, health.load(day, 1).day.metrics["energy"])
    }

    @Test
    fun importKeepsOldAndNewPointsAndNeverResetsTheProfile() {
        seedOld()
        incoming()
        assertEquals(BandTransfer.RESUME, migration.state())
        migration.importInto(health, reader)
        assertFalse(archive.exists())
        assertEquals(BandTransfer.DONE, migration.state())
        assertEquals(475, ctx.getSharedPreferences("preferences", 0).getInt("goal", 0))
        assertEquals(
            setOf("1", "3"),
            ctx.getSharedPreferences("device", 0).getStringSet("features", null),
        )
        assertTrue(ctx.getSharedPreferences("forwarding", 0).getBoolean("enabled", false))
        assertArrayEquals(byteArrayOf(9, 8, 7), File(home, "face-photos/test.png").readBytes())
        assertEquals(1090, old.profile()!!.dinner)
        assertEquals(230, old.checkIns(0, Long.MAX_VALUE).single().data.waterMl)
        assertEquals((start + 451) * 1000, health.lastSync)
        repeat(2) {
            migration.importInto(health, reader)
            val loaded = BandReader(old, health) { true }.read(day, zone)
            assertEquals(BandAccess.CONNECTED, loaded.access)
            assertEquals(7L, loaded.local!!.count)
            assertEquals(50, loaded.days.first().steps)
            assertEquals(27, loaded.days.first().energyKcal)
            assertEquals(200, loaded.days.first().sleepMinutes)
            assertEquals(66, loaded.days.first().latestHr)
            assertEquals(50, health.load(day, 1).day.metrics["steps"])
        }
    }

    @Test
    fun invalidArchiveCanBeRetriedWithoutDamagingTheFirstCopy() {
        seedOld()
        incoming(true)
        assertTrue(runCatching { migration.importInto(health, reader) }.isFailure)
        assertTrue(archive.exists())
        assertFalse(ctx.getSharedPreferences("device", 0).contains("address"))
        assertEquals(40, reader.read(day, zone).days.first().steps)
        incoming()
        migration.importInto(health, reader)
        assertEquals(50, reader.read(day, zone).days.first().steps)
    }
}
