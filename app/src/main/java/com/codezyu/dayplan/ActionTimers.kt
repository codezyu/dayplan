package com.codezyu.dayplan

import android.os.SystemClock
import android.provider.Settings
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Paired clocks keep a running countdown independent of wall-clock adjustments. */
internal data class TimerClock(val elapsed: Long, val epoch: Long, val boot: Int)

internal data class ActionTimer(
    val day: LocalDate,
    val key: String,
    val kind: ActionKind,
    val text: String,
    val seconds: Int,
    val end: Long,
    val wallEnd: Long,
    val boot: Int,
    val ended: Boolean = false,
) {
    val slot
        get() = 1000 + (key.hashCode() and 0x3fffffff)

    val label
        get() =
            when (kind) {
                ActionKind.SCREEN -> "离屏休息"
                ActionKind.QUIET -> "安静休息"
                ActionKind.REST -> "休息"
                ActionKind.MOVEMENT -> "活动"
                ActionKind.WORKOUT -> "运动"
                else -> "行动"
            }

    fun restored(now: TimerClock): ActionTimer {
        if (now.boot == boot) return this
        val remaining = (wallEnd - now.epoch).coerceIn(0L, seconds * 1000L)
        return copy(end = now.elapsed + remaining, boot = now.boot)
    }

    fun remaining(elapsed: Long): Long = if (ended) 0L else (end - elapsed).coerceAtLeast(0)

    fun json() =
        JSONObject()
            .put("day", day.toString())
            .put("key", key)
            .put("kind", kind.name)
            .put("text", text)
            .put("seconds", seconds)
            .put("end", end)
            .put("wallEnd", wallEnd)
            .put("boot", boot)
            .put("ended", ended)

    companion object {
        fun start(day: LocalDate, step: SuggestedStep, now: TimerClock): ActionTimer? {
            val duration = step.durationSeconds?.takeIf { it in 1..DAY * 60 } ?: return null
            val kind = step.kind ?: return null
            if (kind !in ModelContract.timedKinds && kind != ActionKind.WORKOUT) return null
            return ActionTimer(
                day,
                step.key,
                kind,
                step.text,
                duration,
                now.elapsed + duration * 1000L,
                now.epoch + duration * 1000L,
                now.boot,
            )
        }

        fun read(o: JSONObject) =
            ActionTimer(
                LocalDate.parse(o.getString("day")),
                o.getString("key"),
                ActionKind.valueOf(o.getString("kind")),
                o.getString("text"),
                o.getInt("seconds"),
                o.getLong("end"),
                o.getLong("wallEnd"),
                o.getInt("boot"),
                o.getBoolean("ended"),
            )
    }
}

/**
 * Only a tap creates a timer. The next system alarm and in-process wakeup use the same deadline.
 */
internal class ActionTimers(private val app: DayApp) {
    private val current = MutableStateFlow<List<ActionTimer>>(emptyList())
    val state = current.asStateFlow()
    private var callback: Job? = null
    private var loaded = false

    private fun clock() =
        TimerClock(
            SystemClock.elapsedRealtime(),
            System.currentTimeMillis(),
            Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1),
        )

    @Synchronized
    fun restore() {
        if (!loaded) {
            current.value = app.store.savedTimers()
            loaded = true
        }
        if (current.value.isNotEmpty()) reconcile(current.value, clock())
    }

    @Synchronized
    fun start(day: LocalDate, step: SuggestedStep): Boolean {
        if (!loaded) restore()
        if (current.value.any { it.key == step.key }) return false
        val now = clock()
        val timer = ActionTimer.start(day, step, now) ?: return false
        reconcile(current.value + timer, now)
        return true
    }

    @Synchronized
    fun remove(key: String): ActionTimer? {
        if (!loaded) restore()
        val item = current.value.firstOrNull { it.key == key } ?: return null
        app.alarms.dismissTimer(item)
        reconcile(current.value - item, clock())
        return item
    }

    @Synchronized
    fun clear() {
        if (!loaded) current.value = app.store.savedTimers()
        current.value.forEach(app.alarms::dismissTimer)
        loaded = true
        reconcile(emptyList(), clock())
    }

    private fun reconcile(items: List<ActionTimer>, now: TimerClock) {
        val fresh = mutableListOf<ActionTimer>()
        val today = Instant.ofEpochMilli(now.epoch).atZone(ZoneId.systemDefault()).toLocalDate()
        val next =
            items
                .mapNotNull {
                    val t = it.restored(now)
                    if (t.remaining(now.elapsed) > 0) t
                    else if (
                        Instant.ofEpochMilli(t.wallEnd)
                            .atZone(ZoneId.systemDefault())
                            .toLocalDate() < today
                    )
                        null
                    else if (t.ended) t else t.copy(ended = true).also(fresh::add)
                }
                .sortedBy { it.end }
        if (next != current.value) {
            app.store.saveTimers(next)
            current.value = next
        }
        callback?.cancel()
        val deadline = next.firstOrNull { !it.ended }?.end
        app.alarms.scheduleTimer(deadline)
        if (deadline != null)
            callback =
                app.scope.launch {
                    delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    restore()
                }
        if (fresh.isNotEmpty() && app.store.profile()?.reminders == true)
            fresh.forEach(app.alarms::timerFinished)
    }
}
