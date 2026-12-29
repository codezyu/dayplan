package com.codezyu.dayplan

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.media.AudioAttributes
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

internal data class MusicTime(
    val granted: Boolean,
    val connected: Boolean,
    val seconds: Int?,
    val playingSeconds: Int?,
    val backgroundSeconds: Int = 0,
    val video: VideoPosition = VideoPosition.OFF,
)

/** A single clock for all music sessions. Only per-day durations reach SQLite. */
internal class MusicClock(
    private val store: Store,
    private val visibility: PlayerVisibility = PlayerVisibility { _, _, _ -> emptyList() },
) {
    private var connected = false
    private var playingMusic = false
    private var videoApp: String? = null
    private var locked = false
    private var position = VideoPosition.OFF
    private var checkpoint: Long? = null
    private var playing = false
    private var bout = 0L
    private var pausedAt: Long? = null

    private fun updatePlayback(now: Long) {
        val active = connected && (playingMusic || position == VideoPosition.BACK)
        if (active == playing) return
        if (active) {
            if (pausedAt?.let { now - it in 0 until 600000L } != true) bout = 0
            pausedAt = null
        } else pausedAt = now
        playing = active
    }

    @Synchronized
    fun changed(
        available: Boolean,
        playing: Boolean,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        videoPlayer: String? = null,
        screenLocked: Boolean = false,
    ) {
        val at = now.toEpochMilli()
        flush(at, zone)
        connected = available
        playingMusic = playing && available
        videoApp = videoPlayer?.takeIf { available && it in biliPlayers }
        locked = screenLocked
        val pkg = videoApp
        position =
            when {
                pkg == null -> VideoPosition.OFF
                locked -> VideoPosition.BACK
                else ->
                    visibility.during(pkg, at, at).lastOrNull()?.position ?: VideoPosition.UNKNOWN
            }
        updatePlayback(at)
        if (!available) {
            pausedAt = null
            bout = 0L
        }
        checkpoint = if (available && (playingMusic || pkg != null)) at else null
    }

    // Count the union of overlapping music sessions and background video. Record the latter as
    // a subset so playback with two controllers can never add two minutes in a single minute.
    private fun flush(until: Long, zone: ZoneId) {
        var cursor = checkpoint ?: return
        if (until <= cursor) return
        val totals = linkedMapOf<LocalDate, LongArray>()
        fun count(end: Long) {
            if (!playing) {
                cursor = end
                return
            }
            while (cursor < end) {
                val date = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate()
                val stop =
                    minOf(end, date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
                val spent = stop - cursor
                val amounts = totals.getOrPut(date) { LongArray(2) }
                amounts[0] += spent
                if (position == VideoPosition.BACK) amounts[1] += spent
                bout += spent
                cursor = stop
            }
        }
        val pkg = videoApp
        if (pkg != null && !locked) {
            val events =
                visibility.during(pkg, cursor, until).ifEmpty {
                    listOf(PositionEvent(cursor, VideoPosition.UNKNOWN))
                }
            for (event in events) {
                if (event.at !in cursor..until) continue
                count(event.at)
                position = event.position
                updatePlayback(cursor)
            }
        }
        count(until)
        for ((date, amounts) in totals) store.addMusic(date, amounts[0], amounts[1])
        checkpoint = until
    }

    @Synchronized
    fun read(date: LocalDate, now: Instant, zone: ZoneId, granted: Boolean): MusicTime {
        flush(now.toEpochMilli(), zone)
        val ms = store.musicMillis(date)
        val total = if (ms > 0 || connected) (ms / 1000).toInt() else null
        return MusicTime(
            granted,
            connected,
            total,
            if (playing) (bout / 1000).toInt() else null,
            (store.backgroundMusicMillis(date) / 1000).toInt(),
            position,
        )
    }

    @Synchronized
    fun reset() {
        checkpoint = null
        playingMusic = false
        videoApp = null
        position = VideoPosition.OFF
        playing = false
        bout = 0
        pausedAt = null
    }
}

/** Enabled explicitly in Android. No notification callbacks, titles, tracks or messages. */
class MusicListener : NotificationListenerService() {
    private val app
        get() = application as DayApp

    private val sessions
        get() = getSystemService(MediaSessionManager::class.java)

    private val controllers = mutableListOf<MediaController>()
    private val callback =
        object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) = update()

            override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) = update()

            override fun onSessionDestroyed() = reload()
        }
    private val listener =
        MediaSessionManager.OnActiveSessionsChangedListener { replace(it.orEmpty()) }

    private fun replace(next: List<MediaController>) {
        controllers.forEach { it.unregisterCallback(callback) }
        controllers.clear()
        controllers.addAll(next)
        controllers.forEach { it.registerCallback(callback) }
        update()
    }

    @Suppress("DEPRECATION")
    private fun MediaController.playingMusic(): Boolean {
        if (playbackState?.state != PlaybackState.STATE_PLAYING) return false
        val audio = playbackInfo?.audioAttributes
        if (audio?.contentType == AudioAttributes.CONTENT_TYPE_MUSIC) return true
        if (audio != null && audio.contentType != AudioAttributes.CONTENT_TYPE_UNKNOWN) return false
        return runCatching {
                packageManager.getApplicationInfo(packageName, 0).category ==
                    ApplicationInfo.CATEGORY_AUDIO
            }
            .getOrDefault(false)
    }

    private data class Playback(val music: Boolean, val player: String?, val locked: Boolean)

    private var last: Playback? = null
    private val screenReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                update(
                    when (intent.action) {
                        Intent.ACTION_SCREEN_OFF -> true
                        Intent.ACTION_USER_PRESENT -> false
                        else -> null
                    }
                )
            }
        }

    private fun watchScreen(enable: Boolean) {
        if (enable)
            ContextCompat.registerReceiver(
                this,
                screenReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        else unregisterReceiver(screenReceiver)
    }

    private fun update(screenLocked: Boolean? = null) {
        val active = controllers.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        val candidate = active.firstOrNull { it.packageName in biliPlayers }?.packageName
        val hasProfile = active.isNotEmpty() && app.store.profile() != null
        val player = candidate.takeIf { hasProfile }
        val locked =
            player != null &&
                (screenLocked
                    ?: (!getSystemService(PowerManager::class.java).isInteractive ||
                        getSystemService(KeyguardManager::class.java).isKeyguardLocked))
        val state = Playback(hasProfile && active.any { it.playingMusic() }, player, locked)
        val prior = last
        if (prior == state) return
        if ((prior?.player != null) != (player != null)) watchScreen(player != null)
        last = state
        submit(state, prior != null || state.music || player != null)
    }

    private fun submit(state: Playback?, refresh: Boolean) {
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val owner = app
        owner.scope.launch(owner.playbackIO) {
            owner.music.changed(
                state != null,
                state?.music == true,
                now,
                zone,
                state?.player,
                state?.locked == true,
            )
            if (refresh) owner.scope.launch { owner.engine.refresh(readBand = false) }
        }
    }

    private fun reload() {
        try {
            replace(sessions.getActiveSessions(ComponentName(this, MusicListener::class.java)))
        } catch (_: SecurityException) {
            disconnect()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            sessions.addOnActiveSessionsChangedListener(
                listener,
                ComponentName(this, MusicListener::class.java),
            )
            reload()
        } catch (_: SecurityException) {
            disconnect()
        }
    }

    private fun disconnect() {
        sessions.removeOnActiveSessionsChangedListener(listener)
        controllers.forEach { it.unregisterCallback(callback) }
        controllers.clear()
        val prior = last ?: return
        if (prior.player != null) watchScreen(false)
        last = null
        submit(null, prior.music || prior.player != null)
    }

    override fun onListenerDisconnected() {
        disconnect()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    companion object {
        fun authorized(context: Context): Boolean {
            val component = ComponentName(context, MusicListener::class.java)
            return if (Build.VERSION.SDK_INT >= 27)
                context
                    .getSystemService(NotificationManager::class.java)
                    .isNotificationListenerAccessGranted(component)
            else
                Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                    ?.split(':')
                    ?.any { ComponentName.unflattenFromString(it) == component } == true
        }
    }
}
