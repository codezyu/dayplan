package com.codezyu.dayplan

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

internal data class OutdoorState(
    val enabled: Boolean = false,
    val report: Forecast? = null,
    val loading: Boolean = false,
    val message: String = "",
)

internal class OutdoorMonitor(private val app: DayApp) {
    val state = MutableStateFlow(OutdoorState())
    @Volatile private var initialized = false
    private var retryAfter = 0L
    private var generation = 0

    fun permitted() =
        app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    @Synchronized
    private fun init() {
        if (initialized) return
        val raw = app.store.outdoorData
        state.value = OutdoorState(raw != null, raw?.let(Forecast::decode))
        initialized = true
    }

    @Synchronized
    fun enable(value: Boolean) {
        if (value && !permitted()) return
        generation++
        app.store.outdoorData = if (value) "" else null
        state.value = OutdoorState(value)
        retryAfter = 0
        initialized = true
    }

    /**
     * Background reminders read local hourly slots only. A revoked permission invalidates the
     * cache.
     */
    fun at(now: Instant): Outside? {
        if (!initialized) init()
        if (!state.value.enabled) return null
        if (!permitted()) {
            enable(false)
            return null
        }
        return state.value.report?.at(now)
    }

    /**
     * Invoked only by the visible activity, using its existing clock. No background job or GPS
     * stream.
     */
    suspend fun refresh(force: Boolean = false) =
        withContext(Dispatchers.IO) {
            val time = Instant.now()
            val current = at(time)
            val token =
                synchronized(this@OutdoorMonitor) {
                    val old = state.value
                    if (!old.enabled || old.loading) return@withContext
                    val age = time.epochSecond - (old.report?.checked ?: 0)
                    if (
                        !force &&
                            ((current != null && age in 0 until 3600) ||
                                SystemClock.elapsedRealtime() < retryAfter)
                    )
                        return@withContext
                    state.value = old.copy(loading = true, message = "正在更新室外环境…")
                    generation
                }
            try {
                val location = locate()
                val report =
                    if (location != null)
                        coroutineScope {
                            val weather = async {
                                request(Forecast.url(false, location.latitude, location.longitude))
                            }
                            val air = async {
                                request(Forecast.url(true, location.latitude, location.longitude))
                            }
                            val wx = weather.await()
                            val aq = air.await()
                            Forecast.parse(Instant.now(), wx, aq)
                        }
                    else null
                ensureActive()
                synchronized(this@OutdoorMonitor) {
                    if (generation != token || !permitted()) return@synchronized
                    if (report != null) app.store.outdoorData = report.encode()
                    val msg =
                        when {
                            location == null -> "未能定位，请检查手机位置服务。"
                            report == null -> "当前无法更新，请检查网络。"
                            else -> ""
                        }
                    retryAfter = SystemClock.elapsedRealtime() + 15 * 60_000L
                    state.update {
                        it.copy(report = report ?: it.report, message = msg, loading = false)
                    }
                }
            } finally {
                synchronized(this@OutdoorMonitor) {
                    if (generation == token && state.value.loading)
                        state.update { it.copy(loading = false, message = "") }
                }
            }
        }

    @SuppressLint("MissingPermission")
    private suspend fun locate(): Location? {
        val manager = app.getSystemService(LocationManager::class.java) ?: return null
        val providers =
            listOf("fused", LocationManager.NETWORK_PROVIDER).filter {
                runCatching { manager.isProviderEnabled(it) }.getOrDefault(false)
            }
        val recent =
            providers
                .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.elapsedRealtimeNanos }
        if (
            recent != null &&
                SystemClock.elapsedRealtimeNanos() - recent.elapsedRealtimeNanos in
                    0L..900_000_000_000L
        )
            return recent
        for (provider in providers) {
            val fix =
                withTimeoutOrNull(5500) {
                    suspendCancellableCoroutine<Location?> { continuation ->
                        val cancel = CancellationSignal()
                        continuation.invokeOnCancellation { cancel.cancel() }
                        try {
                            LocationManagerCompat.getCurrentLocation(
                                manager,
                                provider,
                                cancel,
                                ContextCompat.getMainExecutor(app),
                            ) {
                                continuation.resume(it)
                            }
                        } catch (_: RuntimeException) {
                            continuation.resume(null)
                        }
                    }
                }
            if (fix != null) return fix
        }
        return null
    }

    private fun request(address: String): JSONObject? =
        try {
            val conn = URL(address).openConnection() as HttpsURLConnection
            try {
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", "Dayplan-Android")
                if (conn.responseCode != 200) null
                else conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
}
