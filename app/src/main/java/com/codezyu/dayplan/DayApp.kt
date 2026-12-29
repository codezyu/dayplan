package com.codezyu.dayplan

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.codezyu.band.Band
import com.codezyu.band.BandHost
import com.codezyu.band.ble.HealthRefresh
import com.codezyu.band.ble.permitted
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DayApp : Application(), BandHost {
    override fun onCreate() {
        super.onCreate()
        // One foreground event for the entire app. Moving between the planner and the
        // built-in band activity never starts a second read.
        ProcessLifecycleOwner.get()
            .lifecycle
            .addObserver(
                object : DefaultLifecycleObserver {
                    override fun onStart(owner: LifecycleOwner) {
                        scope.launch { timers.restore() }
                        if (!permitted(false)) return
                        wrist.connection.refresh()
                        scope.launch { wrist.sync(background = true, reason = HealthRefresh.OPEN) }
                    }
                }
            )
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val knowledge by lazy {
        Knowledge(assets.open("knowledge.json").bufferedReader().use { it.readText() })
    }
    val estimator by lazy { DailyEstimator() }
    val planner by lazy { Planner() }
    val store by lazy { Store(this) }
    internal val outside by lazy { OutdoorMonitor(this) }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal val playbackIO = Dispatchers.IO.limitedParallelism(1)
    internal val music by lazy { MusicClock(store, BiliVisibility(this)) }
    internal val body by lazy { BodyMonitor(this) }
    override val wrist by lazy { Band(this) }

    override fun protectBandOwner(value: String) = Keeper.seal(value)

    override fun readBandOwner(value: String) = Keeper.open(value)

    internal val migration by lazy { BandMigration(this) }
    internal val band by lazy {
        BandReader(store, wrist.store) { wrist.state.value.address != null }
    }

    override fun onBandHealthChanged() {
        band.invalidate()
        scope.launch { engine.refresh() }
    }

    override fun watchActivityGoal(): Int? = store.profile()?.activeKcalGoal

    override fun watchWeather(): String? {
        val now = Instant.now()
        outside.at(now) ?: return null
        return outside.state.value.report?.forBand(now)
    }

    val alarms by lazy { Reminders(this) }
    internal val timers by lazy { ActionTimers(this) }
    val engine by lazy { Engine(this) }
}
