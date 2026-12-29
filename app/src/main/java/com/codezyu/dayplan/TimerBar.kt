package com.codezyu.dayplan

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

internal fun timerText(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0) + 999) / 1000
    fun part(n: Long) = n.toString().padStart(2, '0')
    val hours = if (seconds >= 3600) "${part(seconds/3600)}:" else ""
    return hours + part(seconds / 60 % 60) + ":" + part(seconds % 60)
}

/** Only visible countdowns need a per-second refresh. No sensors or model calls here. */
@Composable
private fun countdown(timer: ActionTimer): String {
    val owner = LocalLifecycleOwner.current
    var left by
        remember(timer) { mutableLongStateOf(timer.remaining(SystemClock.elapsedRealtime())) }
    LaunchedEffect(owner, timer) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                left = timer.remaining(SystemClock.elapsedRealtime())
                if (left == 0L) break
                delay((left - 1) % 1000 + 1)
            }
        }
    }
    return if (left == 0L) "时间到" else timerText(left)
}

@Composable
internal fun TimerBar(vm: Assistant, d: Dashboard) {
    val timers by vm.app.timers.state.collectAsStateWithLifecycle()
    if (timers.isEmpty()) return
    LazyRow(Modifier.fillMaxWidth().background(palette.primaryContainer)) {
        items(timers, key = { it.key }) { timer ->
            Row(
                Modifier.fillParentMaxWidth(if (timers.size > 1) .92f else 1f)
                    .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            timer.label,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.onPrimaryContainer,
                        )
                        Text(
                            countdown(timer),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.primary,
                        )
                    }
                    val hint =
                        when {
                            timer.ended -> null
                            !d.profile.reminders || !vm.notifications -> "开启到点通知"
                            !vm.precise -> "设置准时提醒"
                            else -> null
                        }
                    if (hint != null)
                        Text(
                            hint,
                            Modifier.clickable { vm.show(Panel.REMINDERS) },
                            fontSize = 13.sp,
                            color = palette.primary,
                        )
                    else
                        Text(
                            timer.text,
                            color = palette.onPrimaryContainer,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                }
                fun close(done: Boolean) =
                    vm.run(close = false, onSaved = { vm.refreshSources() }) {
                        vm.app.engine.closeStepTimer(timer.key, done)
                    }
                TextButton({ close(false) }, enabled = !vm.busy) {
                    Text(if (timer.ended) "未完成" else "停止")
                }
                Button(
                    { close(true) },
                    enabled = !vm.busy,
                    contentPadding = PaddingValues(horizontal = 16.dp),
                ) {
                    Text("已完成")
                }
            }
        }
    }
}

@Composable
internal fun StartTimer(vm: Assistant, d: Dashboard, step: SuggestedStep, confirm: () -> Unit) {
    val timers by vm.app.timers.state.collectAsStateWithLifecycle()
    val active = timers.firstOrNull { it.key == step.key }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (active == null) {
            FilledTonalButton(
                onClick = {
                    vm.run(close = false) {
                        vm.app.engine.startStepTimer(d.calendarToday.plan.date, step.key)
                    }
                },
                enabled = !vm.busy,
                contentPadding = PaddingValues(horizontal = 11.dp),
            ) {
                Text("开始计时", fontSize = 14.sp)
            }
        } else Text(countdown(active), fontWeight = FontWeight.SemiBold, color = palette.primary)
        IconButton(confirm, enabled = !vm.busy) {
            Icon(DayIcons.Completed, "标记完成", Modifier.size(21.dp), tint = palette.primary)
        }
    }
}
