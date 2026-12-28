package com.codezyu.dayplan

import android.app.AppOpsManager
import android.app.usage.UsageEvents.Event
import android.app.usage.UsageEventsQuery
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class ScreenUse(
    val authorized: Boolean = false,
    val periods: List<Pair<Int, Int>>? = null,
)

/** Only lock and screen transitions are used. Never read package or activity names. */
internal class ScreenIntervals(private val start: Long, private val until: Long) {
    private var lit = false
    private var locked = false
    private var since: Long? = null
    private val segments = mutableListOf<Pair<Int, Int>>()

    private fun end(time: Long) {
        val begin = since ?: return
        since = null
        val left = begin.coerceAtLeast(start)
        val right = time.coerceAtMost(until)
        if (right > left)
            segments.add(((left - start) / 1000).toInt() to ((right - start) / 1000).toInt())
    }

    fun accept(type: Int, at: Long) {
        when (type) {
            Event.SCREEN_INTERACTIVE -> lit = true
            Event.SCREEN_NON_INTERACTIVE -> lit = false
            Event.KEYGUARD_SHOWN -> locked = true
            Event.KEYGUARD_HIDDEN -> {
                locked = false
                lit = true
            }
            // Android can deliver SCREEN_INTERACTIVE just before DEVICE_STARTUP.
            // Close the old interval at shutdown and keep the new screen-on event.
            Event.DEVICE_SHUTDOWN -> {
                lit = false
                locked = false
            }
            else -> return
        }
        if (!lit || locked) end(at) else if (since == null) since = at
    }

    fun finish(): List<Pair<Int, Int>> {
        end(until)
        return segments
    }
}

internal object ScreenReader {
    @Suppress("DEPRECATION")
    fun read(context: Context, date: LocalDate, now: Instant, zone: ZoneId): ScreenUse {
        if (Build.VERSION.SDK_INT < 28) return ScreenUse()
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode =
            ops.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            )
        if (mode != AppOpsManager.MODE_ALLOWED) return ScreenUse()
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val until = now.toEpochMilli()
        return try {
            val service = context.getSystemService(UsageStatsManager::class.java)
            // Read yesterday's last transition as well, to handle an unlocked phone at midnight.
            val since = date.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val filtered =
                if (Build.VERSION.SDK_INT >= 35) {
                    runCatching {
                            service.queryEvents(
                                UsageEventsQuery.Builder(since, until + 1)
                                    .setEventTypes(
                                        Event.SCREEN_INTERACTIVE,
                                        Event.SCREEN_NON_INTERACTIVE,
                                        Event.KEYGUARD_SHOWN,
                                        Event.KEYGUARD_HIDDEN,
                                        Event.DEVICE_SHUTDOWN,
                                    )
                                    .build()
                            )
                        }
                        .getOrNull()
                } else null
            val events = filtered ?: service.queryEvents(since, until + 1) ?: return ScreenUse(true)
            val event = Event()
            val intervals = ScreenIntervals(start, until)
            while (events.getNextEvent(event)) intervals.accept(event.eventType, event.timeStamp)
            ScreenUse(true, intervals.finish())
        } catch (_: RuntimeException) {
            ScreenUse(true)
        }
    }
}
