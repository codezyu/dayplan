package com.codezyu.dayplan

import android.content.Context
import androidx.work.*
import com.codezyu.band.ble.HealthRefresh
import com.codezyu.band.ble.permitted
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keep the existing worker name for previously enqueued jobs. A scheduled AI turn can outlive the
 * broadcast. Only the after-work review calls for a fresh wrist reading.
 */
class WorkoutWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as DayApp
        val now = LocalDateTime.now()
        val day = now.toLocalDate()
        if (day.toString() != inputData.getString("day")) return Result.success()
        val profile = app.store.profile() ?: return Result.success()
        val settings = app.store.aiSettings()
        val record = app.store.read(day) ?: return Result.success()
        if (!settings.enabled || !profile.reminders || !app.store.hasKey()) return Result.success()
        if (inputData.getBoolean("joinAnalysis", false)) {
            // Join the request started by the receiver. After process death rebuild from
            // current settings and facts; the input token reuses a saved answer if present.
            if (app.engine.analysis.state.value.date == null) app.engine.refresh(readBand = false)
        } else {
            val window = record.plan.afterWork(profile, record.changes) ?: return Result.success()
            if (
                !settings.health ||
                    window.reviewAt != inputData.getInt("minute", -1) ||
                    window.request(now.offsetFrom(day)) == null
            )
                return Result.success()
            val watch = app.wrist
            if (app.permitted(false))
                watch.sync(background = true, reason = HealthRefresh.SCHEDULED)
            app.engine.refresh()
        }
        withTimeoutOrNull(210_000L) { app.engine.analysis.state.first { !it.pending } }
        return Result.success()
    }

    companion object {
        internal fun joinIfPending(app: DayApp, day: LocalDate) {
            if (!app.engine.analysis.state.value.pending) return
            val job =
                OneTimeWorkRequestBuilder<WorkoutWorker>()
                    .setInputData(workDataOf("day" to day.toString(), "joinAnalysis" to true))
                    .build()
            WorkManager.getInstance(app)
                .enqueueUniqueWork("dayplan-analysis-$day", ExistingWorkPolicy.KEEP, job)
        }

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
