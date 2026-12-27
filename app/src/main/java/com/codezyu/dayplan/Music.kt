package com.codezyu.dayplan

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.media.AudioAttributes
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

internal data class MusicTime(
    val granted: Boolean,
    val connected: Boolean,
    val seconds: Int?,
    val playingSeconds: Int?,
)

/** A single clock for all music sessions. Only per-day durations reach SQLite. */
internal class MusicClock(private val store: Store) {
    private var connected = false
    private var started: Instant? = null
    private var checkpoint: Instant? = null
    private var accruedMs = 0L
    private var pausedAt: Instant? = null

    @Synchronized
    fun changed(
        available: Boolean,
        playing: Boolean,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        connected = available
        if (playing && available && started == null) {
            if (pausedAt?.plusSeconds(10 * 60)?.isAfter(now) != true) accruedMs = 0L
            pausedAt = null
            started = now
            checkpoint = now
        } else if (!playing || !available) {
            flush(now, zone)
            started?.let {
                accruedMs += (now.toEpochMilli() - it.toEpochMilli()).coerceAtLeast(0)
                pausedAt = now
            }
            if (!available) {
                pausedAt = null
                accruedMs = 0
            }
            started = null
            checkpoint = null
        }
    }

    private fun flush(now: Instant, zone: ZoneId) {
        var at = checkpoint ?: return
        if (now <= at) return
        while (at < now) {
            val date = at.atZone(zone).toLocalDate()
            val end = minOf(now, date.plusDays(1).atStartOfDay(zone).toInstant())
            store.addMusic(date, end.toEpochMilli() - at.toEpochMilli())
            at = end
        }
        checkpoint = now
    }

    @Synchronized
    fun read(date: LocalDate, now: Instant, zone: ZoneId, granted: Boolean): MusicTime {
        flush(now, zone)
        val ms = store.musicMillis(date)
        val total = if (ms > 0 || connected) (ms / 1000).toInt() else null
        val bout =
            started?.let {
                ((accruedMs + now.toEpochMilli() - it.toEpochMilli()) / 1000)
                    .coerceAtLeast(0)
                    .toInt()
            }
        return MusicTime(granted, connected, total, bout)
    }

    @Synchronized
    fun reset() {
        accruedMs = 0
        pausedAt = null
        started = null
        checkpoint = null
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

    private var wasPlaying = false

    private fun update() {
        val playing = controllers.any { it.playingMusic() } && app.store.profile() != null
        app.music.changed(true, playing)
        if (playing != wasPlaying) {
            wasPlaying = playing
            app.scope.launch { app.engine.refresh(readBand = false) }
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
        app.music.changed(false, false)
        if (wasPlaying) {
            wasPlaying = false
            app.scope.launch { app.engine.refresh(readBand = false) }
        }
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
