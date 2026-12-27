package com.codezyu.dayplan

import android.database.MatrixCursor
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BandTimelineTest {
    private val date = LocalDate.of(2026, 12, 27)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val t = date.atTime(17, 0).atZone(zone).toEpochSecond()
    private val readMs = (t + 240) * 1000

    private fun batch(totalSteps: Long = 3814L) =
        MatrixCursor(arrayOf("t", "metric", "v", "source", "phase")).apply {
            extras =
                Bundle().apply {
                    putBoolean(TIMELINE, true)
                    putLong("last_sync_ms", readMs - 1000)
                    putLong("last_activity_check_ms", readMs - 2000)
                }
            fun point(at: Long, key: String, value: Long) =
                addRow(arrayOf<Any?>(at, key, value, null, null))
            point(t, "energy", 40000)
            point(t + 60, "energy", 41000)
            point(t + 120, "energy", 41437)
            point(t, "total_energy", 3020)
            point(t, "steps", 262)
            point(t + 120, "total_steps", totalSteps)
            point(t, "hr", 68)
            addRow(arrayOf<Any?>(t - 12 * 3600, "stage", t - 11 * 3600, 2, 1))
        }

    private fun database(body: (() -> Store) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "band-import-${UUID.randomUUID()}.db"
        try {
            body { Store(context, name) }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun grantOnceImportOnceAndReadAfterProcessRestartWithoutProvider() = database { open ->
        var requests = 0
        open().use { store ->
            val timeline =
                BandTimeline(store) { start, end ->
                    requests++
                    assertEquals(0L, start)
                    assertEquals(t + 241, end)
                    batch()
                }
            assertFalse(timeline.sync(true, readMs))
            assertEquals(0, requests)
            store.bandTimelineGranted = true
            assertTrue(timeline.sync(true, readMs))
            assertEquals(1, requests)
        }
        open().use { store ->
            assertTrue(store.bandTimelineGranted)
            val local = BandTimeline(store) { _, _ -> error("No IPC during local analysis") }
            val data = local.read(date, zone)
            assertEquals(8L, data.local!!.count)
            assertEquals(readMs - 2000, data.local!!.activityCheckMs)
            val day = data.days.first()
            assertEquals(3814, day.steps)
            assertEquals(122, day.energyKcal)
            assertEquals(68, day.latestHr)
            assertEquals(60, day.sleepMinutes)
            assertNull(local.read(date.plusDays(1), zone).days.first().steps)
            assertEquals(3814, local.read(date.plusDays(1), zone).days[1].steps)
        }
    }

    @Test
    fun replacementTimeoutAndRevocationAreDifferent() = database { open ->
        open().use { store ->
            store.bandTimelineGranted = true
            var next = 0
            val timeline =
                BandTimeline(store) { start, _ ->
                    when (next++) {
                        0 -> batch()
                        1 -> {
                            assertTrue(start > 0L)
                            batch(3999L)
                        }
                        2 -> null
                        3 -> MatrixCursor(arrayOf("date", "steps"))
                        else -> throw SecurityException("Grant revoked")
                    }
                }
            assertTrue(timeline.sync(true, readMs))
            assertTrue(timeline.sync(false, readMs + 2000))
            assertEquals(3999, timeline.read(date, zone).days.first().steps)
            assertEquals(8L, store.bandStamp()!!.count)
            repeat(2) {
                assertFalse(timeline.sync(true, readMs + 3000))
                val saved = timeline.read(date, zone)
                assertTrue(saved.local!!.failed)
                assertEquals(3999, saved.days.first().steps)
                assertEquals(readMs + 2000, store.bandStamp()!!.readAtMs)
            }
            assertFalse(timeline.sync(false, readMs + 4000))
            assertFalse(store.bandTimelineGranted)
            assertNull(store.bandStamp())
            assertTrue(store.bandSamples(0, t + 500).isEmpty())
        }
    }
}
