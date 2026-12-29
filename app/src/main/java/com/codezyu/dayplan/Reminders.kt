package com.codezyu.dayplan

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.launch

private const val CHANNEL = "schedule"
private const val REMIND = "com.codezyu.dayplan.REMIND"
private const val FEEDBACK = "com.codezyu.dayplan.FEEDBACK"
private const val TIMER_END = "com.codezyu.dayplan.TIMER_END"
private const val TIMER_DONE = "com.codezyu.dayplan.TIMER_DONE"
private const val TIMER_STOP = "com.codezyu.dayplan.TIMER_STOP"
private const val TIMER_START = "com.codezyu.dayplan.TIMER_START"
internal const val WATER_ENTRY = "com.codezyu.dayplan.WATER_ENTRY"
private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

class Reminders(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    fun precise() = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()

    private fun pending(date: String = "", id: String = "", exerciseAt: Int? = null) =
        PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, PlannerReceiver::class.java)
                .setAction(REMIND)
                .putExtra("date", date)
                .putExtra("exerciseAt", exerciseAt ?: -1)
                .putExtra("id", id),
            FLAGS,
        )

    fun schedule(
        profile: Profile,
        plan: Plan,
        responses: Map<String, Response>,
        now: LocalDateTime,
        checkAt: Int? = null,
        exerciseAt: Int? = null,
    ) {
        if (!profile.reminders) return cancel()
        val cue = plan.cues(profile, responses).firstOrNull { plan.date.atMinute(it.at) > now }
        val deadline =
            nextAlarmMinute(
                now.offsetFrom(plan.date),
                cue?.at ?: profile.wake + DAY,
                checkAt,
                exerciseAt,
            )
        val target = plan.date.atMinute(deadline)
        val time = target.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val intent =
            pending(
                plan.date.toString(),
                if (deadline == cue?.at) cue.id
                else if (deadline == profile.wake + DAY) "morning" else "body-check",
                exerciseAt?.takeIf { it == deadline },
            )
        arm(AlarmManager.RTC_WAKEUP, time, intent)
    }

    private fun arm(type: Int, time: Long, intent: PendingIntent) {
        if (precise()) {
            try {
                alarms.setExactAndAllowWhileIdle(type, time, intent)
                return
            } catch (_: SecurityException) {
                /* Permission changed during scheduling. */
            }
        }
        alarms.setAndAllowWhileIdle(type, time, intent)
    }

    internal fun scheduleTimer(elapsed: Long?) {
        val event =
            PendingIntent.getBroadcast(
                context,
                30,
                Intent(context, PlannerReceiver::class.java).setAction(TIMER_END),
                FLAGS,
            )
        if (elapsed == null) alarms.cancel(event)
        else arm(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsed, event)
    }

    internal fun dismissTimer(timer: ActionTimer) {
        (context.applicationContext as? DayApp)?.wrist?.connection?.cancelReminder(timer.slot)
        notifications.cancel(timer.slot)
    }

    internal fun timerFinished(timer: ActionTimer) {
        val time = LocalDateTime.now()
        val cue =
            Cue(
                time.toLocalTime().minuteOfDay(),
                timer.key,
                "${timer.label}时间到",
                "可以收尾了，做完后点「已完成」。",
            )
        send(time.toLocalDate(), cue, null, timer)
    }

    fun dismiss() {
        (context.applicationContext as? DayApp)?.wrist?.connection?.cancelReminder(1)
        notifications.cancel(1)
    }

    fun cancel() {
        alarms.cancel(pending())
        dismiss()
    }

    fun available(): Boolean =
        notifications.areNotificationsEnabled() &&
            notifications.getNotificationChannel(CHANNEL)?.importance !=
                NotificationManager.IMPORTANCE_NONE

    /** Manual end-to-end check. It must not replace a scheduled item or acknowledge any action. */
    fun test(): Boolean {
        val now = LocalDateTime.now()
        return post(
            now.toLocalDate(),
            Cue(now.toLocalTime().minuteOfDay(), "test", "日序转发测试", "这是一条测试提醒，无需操作。"),
        )
    }

    fun post(date: LocalDate, cue: Cue, profile: Profile? = null): Boolean =
        send(date, cue, profile, null)

    private fun send(date: LocalDate, cue: Cue, profile: Profile?, timer: ActionTimer?): Boolean {
        if (
            Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
        )
            return false
        if (!available()) return false
        val test = cue.id == "test"
        val quickWaterMl = profile?.quickWaterMl
        val slot = timer?.slot ?: if (test) 2 else 1
        val posted = System.currentTimeMillis()
        val lifetime = if (test) 120_000L else 600_000L
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "日程提醒", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val entry =
            PendingIntent.getActivity(
                context,
                timer?.slot ?: if (test) 2 else 0,
                context.reminderIntent(cue.apps, profile),
                FLAGS,
            )
        val builder =
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notice)
                .setContentTitle(cue.at.clock() + "  " + cue.title)
                .setContentText(cue.body)
                .setStyle(Notification.BigTextStyle().bigText(cue.body))
                .setContentIntent(entry)
                .setAutoCancel(true)
                .setWhen(posted)
                .setTimeoutAfter(lifetime)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
        val care = cue.id.startsWith("care-")
        fun timerButton(action: String, label: String, key: String) {
            val command =
                Intent(context, PlannerReceiver::class.java)
                    .setAction(action)
                    .putExtra("date", date.toString())
                    .putExtra("id", key)
            builder.addAction(
                Notification.Action.Builder(
                        null,
                        label,
                        PendingIntent.getBroadcast(context, slot, command, FLAGS),
                    )
                    .build()
            )
        }
        if (timer != null) {
            timerButton(TIMER_DONE, "已完成", timer.key)
            timerButton(TIMER_STOP, "未完成", timer.key)
        }
        cue.timerStep?.let { timerButton(TIMER_START, "开始计时", it) }
        if (cue.item?.fixed == false || care || cue.waterFeedbackId != null) {
            fun button(response: Response, text: String, id: String = cue.id) {
                val drinking = response == Response.DONE && id.startsWith("care-") && "WATER" in id
                if (drinking && quickWaterMl == null) {
                    val first =
                        Intent(context, MainActivity::class.java)
                            .setAction(WATER_ENTRY)
                            .addFlags(
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            )
                            .putExtra("date", date.toString())
                            .putExtra("id", id)
                    builder.addAction(
                        Notification.Action.Builder(
                                null,
                                drinkButton(null),
                                PendingIntent.getActivity(context, 20, first, FLAGS),
                            )
                            .build()
                    )
                    return
                }
                val cmd =
                    Intent(context, PlannerReceiver::class.java)
                        .setAction(FEEDBACK)
                        .putExtra("date", date.toString())
                        .putExtra("id", id)
                        .putExtra("response", response.name)
                if (drinking) cmd.putExtra("waterMl", quickWaterMl ?: 0)
                builder.addAction(
                    Notification.Action.Builder(
                            null,
                            if (drinking) drinkButton(quickWaterMl) else text,
                            PendingIntent.getBroadcast(
                                context,
                                if (id != cue.id) 19 else 10 + response.ordinal,
                                cmd,
                                FLAGS,
                            ),
                        )
                        .build()
                )
            }
            cue.waterFeedbackId?.let { button(Response.DONE, "已喝水", it) }
            if (cue.item?.fixed == false || care) {
                button(
                    Response.DONE,
                    if (care && "WATER" in cue.id) "已喝水" else if (care) "已处理" else "完成",
                )
                button(Response.LATER, if (care) "10 分钟后" else "延后 10 分钟")
                if (cue.timerStep == null) button(Response.SKIP, "跳过")
            }
        }
        notifications.notify(slot, builder.build())
        (context.applicationContext as? DayApp)
            ?.wrist
            ?.connection
            ?.offerReminder(cue.at.clock() + "  " + cue.title, cue.body, slot, posted, lifetime)
        return true
    }
}

class PlannerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as DayApp
        val result = goAsync()
        app.scope.launch {
            try {
                val now = LocalDateTime.now()
                val p = app.store.profile() ?: return@launch
                val day = planDate(now, p)
                val slot = intent.getStringExtra("id").orEmpty()
                val date = intent.getStringExtra("date")
                when (intent.action) {
                    TIMER_END -> app.timers.restore()
                    TIMER_START -> if (day.toString() == date) app.engine.startStepTimer(day, slot)
                    TIMER_DONE,
                    TIMER_STOP -> app.engine.closeStepTimer(slot, intent.action == TIMER_DONE)
                    FEEDBACK -> {
                        val action =
                            intent.getStringExtra("response")?.let { Response.valueOf(it) }
                                ?: return@launch
                        val outcome =
                            app.engine.respond(
                                LocalDate.parse(date),
                                slot,
                                action,
                                now,
                                intent.getIntExtra("waterMl", 0).takeIf { it > 0 },
                            )
                        if (outcome.error != null)
                            app.alarms.post(
                                day,
                                Cue(now.offsetFrom(day), "issue", "日程未改动", outcome.error),
                            )
                    }
                    REMIND -> {
                        if (!p.reminders) return@launch
                        if (date == day.toString() && slot != "morning") {
                            val review = intent.getIntExtra("exerciseAt", -1)
                            val afterWork = review >= 0 && now.offsetFrom(day) >= review
                            app.engine.refresh(now, alarmId = slot, waitForWrist = afterWork)
                            if (afterWork) WorkoutWorker.start(app, day, review)
                            else WorkoutWorker.joinIfPending(app, day)
                            return@launch
                        }
                        app.engine.refresh(now)
                        WorkoutWorker.joinIfPending(app, day)
                        if (slot == "morning" && now.offsetFrom(day) in p.wake until p.wake + 10) {
                            val today = app.store.read(day)?.plan ?: return@launch
                            val next = today.next(p.wake)
                            val text =
                                next?.let { "起床洗漱，${it.start.clock()} ${it.title}。" } ?: "起床洗漱。"
                            app.alarms.post(day, Cue(p.wake, "start", "今天的安排", text))
                        }
                    }
                    else -> {
                        app.timers.restore()
                        app.engine.refresh(now)
                    }
                }
            } finally {
                result.finish()
            }
        }
    }
}
