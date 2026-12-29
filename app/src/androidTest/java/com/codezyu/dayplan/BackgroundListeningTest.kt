package com.codezyu.dayplan

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackgroundListeningTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "listening-${UUID.randomUUID()}.db"
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2025, 5, 6)
    private val base = day.atTime(11, 0).atZone(zone).toInstant()
    private val player = "tv.danmaku.bili"

    private fun at(s: Long) = base.plusSeconds(s)

    private fun timeline(vararg rows: Pair<Long, VideoPosition>): PlayerVisibility {
        val changes = rows.map { PositionEvent(at(it.first).toEpochMilli(), it.second) }
        return PlayerVisibility { id, start, end ->
            assertEquals(player, id)
            val state = changes.lastOrNull { it.at <= start }?.position ?: VideoPosition.UNKNOWN
            listOf(PositionEvent(start, state)) + changes.filter { it.at > start && it.at <= end }
        }
    }

    @After
    fun clean() {
        ctx.deleteDatabase(name)
    }

    @Test
    fun ordinaryVideoOnlyContributesDuringActualBackgroundPlayback() {
        Store(ctx, name).use { db ->
            val clock =
                MusicClock(
                    db,
                    timeline(
                        0L to VideoPosition.FRONT,
                        10L to VideoPosition.BACK,
                        100L to VideoPosition.FRONT,
                        190L to VideoPosition.BACK,
                    ),
                )
            clock.changed(true, false, base, zone, player)
            val front = clock.read(day, at(6), zone, true)
            assertEquals(VideoPosition.FRONT, front.video)
            assertNull(front.playingSeconds)
            assertEquals(0, front.seconds)
            val background = clock.read(day, at(48), zone, true)
            assertEquals(VideoPosition.BACK, background.video)
            assertEquals(38, background.playingSeconds)
            assertEquals(38, background.seconds)
            assertEquals(38, background.backgroundSeconds)
            assertTrue(background.playbackText().summary.contains("后台"))
            assertFalse(background.exposureFact().contains(player))
            assertFalse(background.exposureFact().contains("B 站"))
            // Pause. The player activity goes to the background while paused.
            clock.changed(true, false, at(130), zone)
            assertEquals(90, clock.read(day, at(240), zone, true).seconds)
            clock.changed(true, false, at(300), zone, player)
            val resumed = clock.read(day, at(320), zone, true)
            assertEquals(110, resumed.playingSeconds)
            clock.changed(true, false, at(325), zone)
            clock.changed(true, false, at(925), zone, player)
            val newBout = clock.read(day, at(935), zone, true)
            assertEquals(10, newBout.playingSeconds)
            assertEquals(125, newBout.seconds)
            assertEquals(125, newBout.backgroundSeconds)
            clock.changed(false, false, at(940), zone)
            assertNull(clock.read(day, at(1140), zone, true).playingSeconds)
        }
        Store(ctx, name).use {
            assertEquals(130000L, it.musicMillis(day))
            assertEquals(130000L, it.backgroundMusicMillis(day))
        }
    }

    @Test
    fun lockedPlaybackWithoutUsageAccessAndOverlappingPlayersOnlyCountOnce() {
        Store(ctx, name).use { db ->
            val clock = MusicClock(db)
            clock.changed(true, false, base, zone, player)
            assertEquals(VideoPosition.UNKNOWN, clock.read(day, at(2), zone, true).video)
            clock.changed(true, false, at(15), zone, player, true)
            clock.changed(true, true, at(35), zone, player, true)
            clock.changed(true, true, at(75), zone, player, true)
            clock.changed(true, true, at(95), zone)
            clock.changed(true, false, at(110), zone)
            val saved = clock.read(day, at(175), zone, true)
            assertEquals(95, saved.seconds)
            assertEquals(80, saved.backgroundSeconds)
            assertNull(saved.playingSeconds)
            assertTrue(saved.exposureFact().contains("其中后台媒体"))
            clock.changed(true, false, at(180), zone, "unrelated.video.app", true)
            assertEquals(95, clock.read(day, at(250), zone, true).seconds)
            db.clear()
            assertEquals(0, db.backgroundMusicMillis(day))
        }
    }

    @Test
    fun midnightSplitsBothTotalsAndNeverCountsThePause() {
        val midnight = day.plusDays(1).atStartOfDay(zone).toInstant()
        Store(ctx, name).use { db ->
            db.addMusic(day, 13000)
            val clock = MusicClock(db)
            clock.changed(true, false, midnight.minusSeconds(30), zone, player, true)
            clock.changed(true, false, midnight.plusSeconds(70), zone)
            assertEquals(43000, db.musicMillis(day))
            assertEquals(30000, db.backgroundMusicMillis(day))
            assertEquals(70000, db.musicMillis(day.plusDays(1)))
            assertEquals(70000, db.backgroundMusicMillis(day.plusDays(1)))
        }
    }
}
