package com.codezyu.dayplan

import android.app.AppOpsManager
import android.app.usage.UsageEvents.Event
import android.app.usage.UsageEventsQuery
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.time.Instant
import java.time.ZoneId

internal val biliPlayers =
    setOf(
        "tv.danmaku.bili",
        "tv.danmaku.bilibilihd",
        "com.bilibili.app.in",
        "com.bilibili.app.blue",
    )

internal enum class VideoPosition {
    OFF,
    UNKNOWN,
    FRONT,
    BACK,
}

internal data class PositionEvent(val at: Long, val position: VideoPosition)

internal fun interface PlayerVisibility {
    fun during(player: String, from: Long, until: Long): List<PositionEvent>
}

/**
 * Read transitions only while the supported player reports playback. No foreground app list is
 * stored. A pause of the Android activity alone never starts the play clock.
 */
internal class BiliVisibility(private val context: Context) : PlayerVisibility {
    private var last: String? = null
    private var checked = 0L
    private var current = VideoPosition.UNKNOWN

    @Suppress("DEPRECATION")
    override fun during(player: String, from: Long, until: Long): List<PositionEvent> {
        if (player !in biliPlayers) return emptyList()
        val ops = context.getSystemService(AppOpsManager::class.java)
        if (
            ops.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            ) != AppOpsManager.MODE_ALLOWED
        ) {
            last = null
            return emptyList()
        }
        val resume = player == last && checked <= from && checked > 0
        val since =
            if (resume) checked
            else {
                val zone = ZoneId.systemDefault()
                Instant.ofEpochMilli(from)
                    .atZone(zone)
                    .toLocalDate()
                    .minusDays(1)
                    .atStartOfDay(zone)
                    .toInstant()
                    .toEpochMilli()
            }
        val manager = context.getSystemService(UsageStatsManager::class.java)
        val events =
            try {
                if (Build.VERSION.SDK_INT >= 35)
                    manager.queryEvents(
                        UsageEventsQuery.Builder(since, until + 1)
                            .setPackageNames(player)
                            .setEventTypes(Event.ACTIVITY_RESUMED, Event.ACTIVITY_PAUSED)
                            .build()
                    )
                else manager.queryEvents(since, until + 1)
            } catch (_: RuntimeException) {
                null
            }
        if (events == null) {
            last = null
            return emptyList()
        }
        var initial = if (resume) current else VideoPosition.UNKNOWN
        val changes = mutableListOf<PositionEvent>()
        val row = Event()
        while (events.getNextEvent(row)) {
            val position =
                when (row.eventType) {
                    Event.ACTIVITY_RESUMED -> VideoPosition.FRONT
                    Event.ACTIVITY_PAUSED -> VideoPosition.BACK
                    else -> continue
                }
            if (row.packageName != player) continue
            if (row.timeStamp <= from) initial = position
            else if (row.timeStamp <= until) changes.add(PositionEvent(row.timeStamp, position))
        }
        last = player
        checked = until
        current = changes.lastOrNull()?.position ?: initial
        return listOf(PositionEvent(from, initial)) + changes
    }
}

internal fun Int.playTime(): String =
    when {
        this == 0 -> "0 分钟"
        this < 60 -> "不足 1 分钟"
        else -> (this / 60).duration()
    }

internal fun MusicTime.playbackText(): Reading {
    val total = seconds?.takeIf { it > 0 }
    val active = playingSeconds
    val summary =
        when {
            video == VideoPosition.BACK -> "B 站后台播放中"
            active != null -> if (active < 60) "正在播放" else "播放中 · ${active.playTime()}"
            total != null -> if (total < 60) "播放不足 1 分钟" else "已播放 ${total.playTime()}"
            video == VideoPosition.UNKNOWN -> "前后台未区分"
            video == VideoPosition.FRONT -> "B 站前台播放"
            !granted -> "播放未接入"
            !connected -> "播放监听未连接"
            else -> "未识别到播放"
        }
    val detail =
        buildList {
                if (total != null)
                    add(if (total < 60) "今日已识别播放不足 1 分钟" else "今日已识别播放 ${total.playTime()}")
                if (backgroundSeconds > 0) add("其中 B 站后台播放 ${backgroundSeconds.playTime()}")
                if (active != null) add(if (active < 60) "本段不足 1 分钟" else "本段 ${active.playTime()}")
                when (video) {
                    VideoPosition.BACK -> add("B 站在后台或锁屏播放")
                    VideoPosition.FRONT -> add("B 站在前台，普通视频不计入后台聆听")
                    VideoPosition.UNKNOWN -> add("检测到 B 站播放，暂时无法区分前后台")
                    else -> Unit
                }
                if (!granted) add("音乐播放时长未授权")
                else if (!connected) add("系统媒体会话尚未连接")
                else if (total == null && active == null && video == VideoPosition.OFF)
                    add("今天还没有识别到音乐或后台播放")
            }
            .joinToString("。")
    return Reading(summary, detail + "。播放记录不能确认是否佩戴耳机、实际收听或音量。", total == null && active == null)
}

/** Only aggregated time and coverage go into the model turn. No media or app identifiers. */
internal fun MusicTime.exposureFact(): String {
    val known = seconds
    val audio =
        when {
            known == null -> "未取得播放时长"
            known == 0 && playingSeconds == null -> "尚未识别到可计时的播放"
            known < 60 -> "已识别播放不足 1 分钟"
            else -> "今日已识别播放 ${known.playTime()}"
        }
    return buildList {
            add(audio)
            if (backgroundSeconds > 0) add("其中后台媒体 ${backgroundSeconds.playTime()}，已计入合计")
            if (playingSeconds != null)
                add(
                    if (playingSeconds < 60) "当前播放不足 1 分钟"
                    else "当前连续播放 ${playingSeconds.playTime()}"
                )
            if (!granted || !connected) add("当前监听未接入，播放记录可能不全")
            else if (video == VideoPosition.UNKNOWN) add("有媒体会话，前后台未确认")
            add("不能确认是否实际收听、佩戴耳机或音量")
        }
        .joinToString("。")
}
