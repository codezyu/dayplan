package com.codezyu.dayplan

import android.content.Context
import android.content.pm.PackageManager
import android.health.connect.*
import android.health.connect.datatypes.ActiveCaloriesBurnedRecord
import android.health.connect.datatypes.AggregationType
import android.health.connect.datatypes.ExerciseSessionRecord
import android.health.connect.datatypes.HeartRateRecord
import android.health.connect.datatypes.HydrationRecord
import android.health.connect.datatypes.NutritionRecord
import android.health.connect.datatypes.StepsRecord
import android.health.connect.datatypes.TotalCaloriesBurnedRecord
import android.os.Build
import android.os.Bundle
import android.os.OutcomeReceiver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.suspendCancellableCoroutine

internal enum class IntakeKind(val label: String, val unit: String) {
    WATER("饮水", "毫升"),
    FOOD("能量摄入", "千卡"),
}

internal data class IntakeLog(
    val ms: Long,
    val kind: IntakeKind,
    val amount: Int,
    val id: Long? = null,
    val fromJournal: Boolean = false,
    val estimatedHigh: Int? = null,
    val unquantified: Boolean = false,
    val fromReminder: Boolean = false,
)

internal data class PulseSample(val ms: Long, val bpm: Int, val source: String)

internal data class Workout(val start: Long, val end: Long)

internal data class PlatformTotals(
    val available: Boolean = false,
    val granted: Int = 0,
    val entries: List<IntakeLog> = emptyList(),
    val activeKcal: Int? = null,
    val totalKcal: Int? = null,
    val steps: Int? = null,
    val recentSteps: Int? = null,
    val pulse: PulseSample? = null,
    val workouts: List<Workout>? = null,
)

internal object HealthPlatform {
    fun available(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 34 &&
            runCatching { context.getSystemService(HealthConnectManager::class.java) != null }
                .getOrDefault(false)

    @RequiresApi(34)
    fun permissions() =
        arrayOf(
            HealthPermissions.READ_HYDRATION,
            HealthPermissions.READ_NUTRITION,
            HealthPermissions.READ_TOTAL_CALORIES_BURNED,
            HealthPermissions.READ_ACTIVE_CALORIES_BURNED,
            HealthPermissions.READ_STEPS,
            HealthPermissions.READ_HEART_RATE,
            HealthPermissions.READ_EXERCISE,
        )

    suspend fun read(
        context: Context,
        date: LocalDate,
        now: Instant,
        zone: ZoneId,
    ): PlatformTotals {
        if (Build.VERSION.SDK_INT < 34 || !available(context)) return PlatformTotals()
        val granted =
            permissions().filter {
                context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
            }
        if (granted.isEmpty()) return PlatformTotals(available = true)
        return PlatformReader(context, granted).read(date, now, zone)
    }
}

@RequiresApi(34)
private class PlatformReader(private val context: Context, private val granted: List<String>) {
    private val manager = context.getSystemService(HealthConnectManager::class.java)

    private suspend fun <T : Any> await(
        call: (OutcomeReceiver<T, HealthConnectException>) -> Unit
    ): T? = suspendCancellableCoroutine { continuation ->
        val receiver =
            object : OutcomeReceiver<T, HealthConnectException> {
                override fun onResult(result: T) {
                    continuation.resume(result)
                }

                override fun onError(error: HealthConnectException) {
                    continuation.resume(null)
                }
            }
        try {
            call(receiver)
        } catch (_: RuntimeException) {
            continuation.resume(null)
        }
    }

    private fun window(from: Instant, to: Instant) =
        TimeInstantRangeFilter.Builder().setStartTime(from).setEndTime(to).build()

    private suspend fun <T : Any> total(type: AggregationType<T>, period: TimeRangeFilter): T? {
        val req = AggregateRecordsRequest.Builder<T>(period).addAggregationType(type).build()
        val response =
            await<AggregateRecordsResponse<T>> { manager.aggregate(req, context.mainExecutor, it) }
        return response?.get(type)
    }

    private suspend fun <T : android.health.connect.datatypes.Record, R : Any> entries(
        type: Class<T>,
        period: TimeRangeFilter,
        convert: (T) -> R?,
    ): List<R> {
        val result = mutableListOf<R>()
        var token = -1L
        do {
            val query = ReadRecordsRequestUsingFilters.Builder(type).setTimeRangeFilter(period)
            if (token != -1L) query.setPageToken(token)
            val response =
                await<ReadRecordsResponse<T>> {
                    manager.readRecords(query.build(), context.mainExecutor, it)
                } ?: return emptyList()
            result += response.records.mapNotNull(convert)
            token = response.nextPageToken
        } while (token != -1L)
        return result
    }

    suspend fun read(date: LocalDate, now: Instant, zone: ZoneId): PlatformTotals {
        val midnight = date.atStartOfDay(zone).toInstant()
        if (now <= midnight) return PlatformTotals(true, granted.size)
        val day = window(midnight, now)
        val week = window(date.minusDays(28).atStartOfDay(zone).toInstant(), now)
        val intake = mutableListOf<IntakeLog>()
        if (HealthPermissions.READ_HYDRATION in granted) {
            intake +=
                entries(HydrationRecord::class.java, week) {
                    IntakeLog(
                        it.endTime.toEpochMilli(),
                        IntakeKind.WATER,
                        (it.volume.inLiters * 1000).roundToInt(),
                    )
                }
        }
        if (HealthPermissions.READ_NUTRITION in granted) {
            intake +=
                entries(NutritionRecord::class.java, week) { r ->
                    r.energy?.let { energy ->
                        IntakeLog(
                            r.endTime.toEpochMilli(),
                            IntakeKind.FOOD,
                            (energy.inCalories / 1000).roundToInt(),
                        )
                    }
                }
        }
        val steps = HealthPermissions.READ_STEPS in granted
        val pulse =
            if (HealthPermissions.READ_HEART_RATE in granted)
                entries(HeartRateRecord::class.java, day) { r ->
                        r.samples
                            .filter { it.time in midnight..now }
                            .maxByOrNull { it.time }
                            ?.let {
                                PulseSample(
                                    it.time.toEpochMilli(),
                                    it.beatsPerMinute.toInt(),
                                    "健康平台",
                                )
                            }
                    }
                    .maxByOrNull { it.ms }
            else null
        val workouts =
            if (HealthPermissions.READ_EXERCISE in granted)
                entries(ExerciseSessionRecord::class.java, day) { r ->
                    Workout(maxOf(r.startTime, midnight).toEpochMilli(), r.endTime.toEpochMilli())
                }
            else null
        return PlatformTotals(
            true,
            granted.size,
            intake,
            pulse = pulse,
            workouts = workouts,
            activeKcal =
                if (HealthPermissions.READ_ACTIVE_CALORIES_BURNED in granted)
                    total(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL, day)
                        ?.inCalories
                        ?.div(1000)
                        ?.roundToInt()
                else null,
            totalKcal =
                if (HealthPermissions.READ_TOTAL_CALORIES_BURNED in granted)
                    total(TotalCaloriesBurnedRecord.ENERGY_TOTAL, day)
                        ?.inCalories
                        ?.div(1000)
                        ?.roundToInt()
                else null,
            steps = if (steps) total(StepsRecord.STEPS_COUNT_TOTAL, day)?.toInt() else null,
            recentSteps =
                if (steps)
                    total(
                            StepsRecord.STEPS_COUNT_TOTAL,
                            window(maxOf(midnight, now.minusSeconds(15 * 60)), now),
                        )
                        ?.toInt()
                else null,
        )
    }
}

class HealthPolicyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            DayTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        Logo()
                        Text("健康数据用途", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "在你授权后，日序会在前台读取 Android 健康平台的饮水、营养能量、步数、心率、运动时段、活动消耗与总消耗。用于区分运动与休息、对比近期记录，安排休息和用餐。"
                        )
                        Text(
                            "日序只读取数据。若开启 AI 综合分析，会按你在「档案 → OpenCode Go」勾选的范围发送运动、心率或摄入摘要。可以在 Android 健康平台撤销读取权限，在日序中删除本人补记。"
                        )
                        WideButton("知道了") { finish() }
                    }
                }
            }
        }
    }
}
