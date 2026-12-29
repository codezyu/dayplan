package com.codezyu.dayplan

import android.content.Context
import androidx.work.*
import com.codezyu.band.ble.HealthRefresh
import com.codezyu.band.ble.permitted
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** A single scheduled review can outlive the alarm receiver. No periodic exercise polling. */
class WorkoutWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as DayApp
        val now = LocalDateTime.now()
        val day = now.toLocalDate()
        if (day.toString() != inputData.getString("day")) return Result.success()
        val profile = app.store.profile() ?: return Result.success()
        val settings = app.store.aiSettings()
        val record = app.store.read(day) ?: return Result.success()
        val window = record.plan.afterWork(profile, record.changes) ?: return Result.success()
        if (
            !settings.enabled ||
                !settings.health ||
                !profile.reminders ||
                !app.store.hasKey() ||
                window.reviewAt != inputData.getInt("minute", -1) ||
                window.request(now.offsetFrom(day)) == null
        )
            return Result.success()
        val watch = app.wrist
        if (app.permitted(false)) watch.sync(background = true, reason = HealthRefresh.SCHEDULED)
        // The sync callback may have started the same analysis already. The normal token
        // deduplicates it.
        app.engine.refresh()
        withTimeoutOrNull(210_000L) { app.engine.analysis.state.first { !it.pending } }
        return Result.success()
    }

    companion object {
        fun start(context: Context, day: LocalDate, minute: Int) {
            val task =
                OneTimeWorkRequestBuilder<WorkoutWorker>()
                    .setInputData(workDataOf("day" to day.toString(), "minute" to minute))
                    .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("after-work-$day-$minute", ExistingWorkPolicy.KEEP, task)
        }
    }
}
