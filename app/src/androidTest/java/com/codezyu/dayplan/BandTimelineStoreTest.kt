package com.codezyu.dayplan

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BandTimelineStoreTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "timeline-${UUID.randomUUID()}.db"

    @After
    fun removeFixture() {
        ctx.deleteDatabase(name)
    }

    @Test
    fun upgradingFromVersionFourPreservesDataAndImportedRowsSurviveReopening() {
        val date = LocalDate.of(2026, 12, 27)
        ctx.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE option(name TEXT PRIMARY KEY,value TEXT NOT NULL)")
            db.execSQL("INSERT INTO option VALUES('music/$date','63000')")
            db.execSQL(
                "CREATE TABLE intake(id INTEGER PRIMARY KEY, at_ms INTEGER NOT NULL, kind TEXT NOT NULL, amount INTEGER NOT NULL)"
            )
            db.execSQL("INSERT INTO intake VALUES(1,200,'WATER',300)")
            db.version = 4
        }
        val second = 2_300_000_000L
        val read = second * 1000
        val rows =
            listOf(
                BandSample(second, "energy", 122437),
                BandSample(second, "steps", 0),
                BandSample(second + 1, "stage", second + 900, 0, 0),
                BandSample(second + 1, "stage", second + 700, 2, 3),
            )
        Store(ctx, name).use { db ->
            assertEquals(5, db.readableDatabase.version)
            assertNull(db.bandStamp())
            assertFalse(db.bandTimelineGranted)
            assertEquals(300, db.intake(0, 300).single().amount)
            db.bandTimelineGranted = true
            db.replaceBand(0, second + 2, rows.reversed().asSequence(), read, null, 0L)
        }
        Store(ctx, name).use { db ->
            assertTrue(db.bandTimelineGranted)
            assertEquals(63000L, db.musicMillis(date))
            assertEquals(BandStamp(read, null, 0L, 4), db.bandStamp())
            assertEquals(rows, db.bandSamples(second, second + 2))
            assertTrue(db.bandSamples(second + 2, second + 900).isEmpty())
        }
    }

    @Test
    fun incrementalReplaceIsIdempotentAndUsesOnlyStartTimes() {
        val before = BandSample(99, "stage", 110, 1, 2)
        val after = BandSample(200, "steps", 91)
        val step = BandSample(100, "steps", 44)
        val sleep = BandSample(199, "stage", 232, 1, 3)
        Store(ctx, name).use { db ->
            assertNull(db.bandStamp())
            db.replaceBand(
                0,
                201,
                sequenceOf(
                    before,
                    step.copy(value = 22),
                    BandSample(135, "distance", 78),
                    sleep.copy(source = 2),
                    after,
                ),
                1,
                null,
                null,
            )
            repeat(2) {
                val rows = sequenceOf(step.copy(value = 40), step, sleep.copy(phase = 1), sleep)
                db.replaceBand(100, 200, rows, 5000, 4000, 3000)
                assertEquals(listOf(step, sleep), db.bandSamples(100, 200))
                assertEquals(listOf(before, step, sleep, after), db.bandSamples(0, 201))
                assertEquals(BandStamp(5000, 4000, 3000, 4), db.bandStamp())
            }
            db.replaceBand(100, 200, emptySequence(), 6000, 4500, null)
            assertEquals(listOf(before, after), db.bandSamples(0, 201))
            assertEquals(BandStamp(6000, 4500, null, 2), db.bandStamp())
            db.replaceBand(0, 100, emptySequence(), 7000, null, null)
            assertTrue(db.bandSamples(0, 201).isEmpty())
            assertEquals(BandStamp(7000, null, null, 0), db.bandStamp())
        }
    }

    @Test
    fun interruptedStreamRollsBackRowsAndStampForBothImportModes() {
        val original = listOf(BandSample(100, "hr", 75), BandSample(110, "stage", 160, 2, 3))
        Store(ctx, name).use { db ->
            db.replaceBand(0, 200, original.asSequence(), 7000, 3000, 5000)
            for (start in listOf(100L, 0L)) {
                val stream = sequence {
                    val first = BandSample(120, "steps", 1)
                    yield(first)
                    // The first record has been inserted before the next one is requested.
                    assertEquals(listOf(first), db.bandSamples(start, 200))
                    throw InterruptedException("synthetic interruption")
                }
                try {
                    db.replaceBand(start, 200, stream, 8000, null, null)
                    fail("Expected the stream interruption to propagate")
                } catch (_: InterruptedException) {}
                assertEquals(original, db.bandSamples(0, 200))
                assertEquals(BandStamp(7000, 3000, 5000, 2), db.bandStamp())
            }
        }
    }

    @Test
    fun disconnectAndClearRemoveTheGrantAndAllImportedData() {
        val day = LocalDate.of(2026, 12, 27)
        for (clearAll in listOf(false, true)) {
            Store(ctx, name).use { db ->
                db.addMusic(day, 60000)
                db.bandTimelineGranted = true
                db.replaceBand(
                    0,
                    200,
                    sequenceOf(BandSample(110, "stage", 180, 1, 4), BandSample(150, "hr", 72)),
                    3000,
                    null,
                    null,
                )
                if (clearAll) db.clear() else db.clearBandTimeline()
            }
            Store(ctx, name).use { db ->
                assertNull(db.bandStamp())
                assertFalse(db.bandTimelineGranted)
                assertTrue(db.bandSamples(0, 200).isEmpty())
                assertEquals(if (clearAll) 0L else 60000L, db.musicMillis(day))
            }
        }
    }
}
