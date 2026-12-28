package com.codezyu.dayplan

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class DayApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val knowledge by lazy {
        Knowledge(assets.open("knowledge.json").bufferedReader().use { it.readText() })
    }
    val estimator by lazy { DailyEstimator() }
    val planner by lazy { Planner() }
    val store by lazy { Store(this) }
    internal val outside by lazy { OutdoorMonitor(this) }
    internal val music by lazy { MusicClock(store) }
    internal val body by lazy { BodyMonitor(this) }
    val band by lazy { BandReader(this, store) }
    val alarms by lazy { Reminders(this) }
    val engine by lazy { Engine(this) }
}
