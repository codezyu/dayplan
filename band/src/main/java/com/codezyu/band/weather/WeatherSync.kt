package com.codezyu.band.weather

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.codezyu.band.ble.BandError
import com.codezyu.band.ble.Session
import com.codezyu.band.ble.sendWeather
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume

internal fun Context.hasWeatherLocation() =
    checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED

@SuppressLint("MissingPermission")
private suspend fun Context.weatherLocation():Location {
    val manager=getSystemService(LocationManager::class.java)
    if(!LocationManagerCompat.isLocationEnabled(manager)) throw BandError("请先打开手机的位置服务")
    val providers=listOf("fused",LocationManager.NETWORK_PROVIDER).filter {
        LocationManagerCompat.hasProvider(manager,it) && manager.isProviderEnabled(it)
    }
    val recent=providers.mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.elapsedRealtimeNanos }
    if(recent!=null && SystemClock.elapsedRealtimeNanos()-recent.elapsedRealtimeNanos<=600_000_000_000L) return recent
    for(provider in providers){
        val fix=withTimeoutOrNull(6000) {
            suspendCancellableCoroutine<Location?> { continuation->
                val cancel=CancellationSignal()
                continuation.invokeOnCancellation { cancel.cancel() }
                LocationManagerCompat.getCurrentLocation(manager,provider,cancel,ContextCompat.getMainExecutor(this@weatherLocation)){
                    continuation.resume(it)
                }
            }
        }
        if(fix!=null) return fix
    }
    throw BandError("暂时没有获取到当前位置，请检查手机定位后重试")
}

private fun fetchWeather(location:Location):Forecast {
    val url=weatherUrl(location.latitude,location.longitude)
    val connection=URL(url).openConnection() as HttpsURLConnection
    try {
        connection.connectTimeout=8000
        connection.readTimeout=8000
        connection.useCaches=false
        connection.instanceFollowRedirects=false
        connection.setRequestProperty("User-Agent","Band-Android")
        if(connection.responseCode!=200) throw IOException()
        return connection.inputStream.bufferedReader().use { parseForecast(it.readText()) }
    }finally { connection.disconnect() }
}

internal data class WeatherState(
    val enabled:Boolean=false,
    val loading:Boolean=false,
    val data:Forecast?=null,
    val message:String=""
){
    val summary get()=when {
        !enabled -> "已关闭"
        loading -> message
        data!=null -> data.summary
        else -> message.ifBlank { "随手环同步" }
    }
}

internal class WeatherSync(private val app:Context) {
    private val prefs=app.getSharedPreferences("preferences",Context.MODE_PRIVATE)
    private val current=MutableStateFlow(WeatherState(enabled=prefs.getBoolean("weather",false)))
    val state=current.asStateFlow()
    val enabled get()=state.value.enabled
    private val lookup=Mutex()

    fun enable(value:Boolean){
        prefs.edit().putBoolean("weather",value).apply()
        current.value=WeatherState(enabled=value)
    }

    fun status(message:String){
        current.update { if(it.enabled) it.copy(message=message) else it }
    }

    suspend fun load(background:Boolean):Forecast?=withContext(Dispatchers.IO) {
        if(!enabled || !lookup.tryLock()) return@withContext null
        try {
            if(!app.hasWeatherLocation()) throw BandError("请允许日序 使用大致位置")
            val shared=(app.applicationContext as? com.codezyu.band.BandHost)?.watchWeather()
            if(shared!=null) {
                val report=parseForecast(shared)
                current.update {it.copy(data=report,message="已读取本机预报")}
                return@withContext report
            }
            if(background) throw BandError("暂无本机预报，打开日序可更新天气")
            current.update { it.copy(loading=true,message="正在获取大致位置…") }
            val fix=app.weatherLocation()
            ensureActive()
            if(!enabled || !app.hasWeatherLocation()) return@withContext null
            status("正在查询天气…")
            val report=fetchWeather(fix)
            ensureActive()
            if(!enabled) return@withContext null
            current.update { if(it.enabled) it.copy(data=report,message="手机天气已更新") else it }
            report
        } catch(e:CancellationException){
            status("本次天气更新已取消")
            throw e
        } catch(e:Exception){
            status(when(e){
                is BandError -> e.message.orEmpty()
                is SecurityException -> "请检查日序的定位权限"
                else -> "天气查询失败，请检查网络后重试"
            })
            null
        } finally {
            current.update { it.copy(loading=false) }
            lookup.unlock()
        }
    }

    suspend fun push(session:Session,report:Forecast):String {
        if(!enabled) return ""
        status("正在发送到手环…")
        val result=try {
            session.sendWeather(report){enabled}
        } catch(e:CancellationException){
            status("手环未确认天气更新")
            throw e
        } catch(e:Exception){
            if(e is BandError) e.message.orEmpty() else "手环未确认天气更新"
        }
        status(result)
        return result
    }
}
