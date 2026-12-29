package com.codezyu.dayplan

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.codezyu.band.ble.permitted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Pairing and data handoff are separate from granting AI access to the local measurements. */
@Composable
internal fun WristControls(vm: Assistant, activity: MainActivity) {
    val band = vm.app.wrist
    val state by band.state.collectAsStateWithLifecycle()
    val relay by band.connection.state.collectAsStateWithLifecycle()
    val paired = state.address != null
    var old by remember { mutableStateOf<BandTransfer?>(null) }
    LaunchedEffect(vm.sourceRevision, paired) {
        old = withContext(Dispatchers.IO) { vm.app.migration.state() }
    }
    if (!paired && old != null && old != BandTransfer.ABSENT && old != BandTransfer.DONE) {
        Tile {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("从旧 Band 迁移", style = MaterialTheme.typography.titleMedium)
                Label("接收原配对、分时健康与睡眠记录、偏好和表盘图片。旧 Band 保留数据并停止连接，之后只用日序。迁移不自动开启 AI 或其他应用的通知使用权。")
                when (old) {
                    BandTransfer.UPDATE -> {
                        Label("先在原 Band 的「设备 → 应用更新」覆盖升级到 1.0.13，再回到这里。请勿卸载原应用。")
                        WideButton("打开旧 Band", !vm.busy) {
                            val app =
                                activity.packageManager.getLaunchIntentForPackage(
                                    "com.codezyu.band"
                                )
                            activity.open(
                                app
                                    ?: Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse("https://github.com/codezyu/band/releases/latest"),
                                    )
                            )
                        }
                    }
                    BandTransfer.UNTRUSTED -> Label("未能核对原 Band 签名，无法交接配对信息。")
                    BandTransfer.RESUME -> {
                        WideButton("继续迁移", !vm.busy, activity::finishMigration)
                        TextButton(onClick = activity::migrateBand, enabled = !vm.busy) {
                            Text("重新从旧 Band 交接")
                        }
                    }
                    BandTransfer.READY -> WideButton("从 Band 迁移", !vm.busy, activity::migrateBand)
                    else -> Unit
                }
            }
        }
    }
    val permitted = activity.permitted(false)
    if (paired && permitted && state.needsControlAccess)
        com.codezyu.band.ui.ControlAccess(band, state)
    Tile {
        Item(
            if (paired) state.name else "连接华为手环 8",
            when {
                !paired -> "在日序内配对和管理手环"
                !permitted -> "连接需要附近设备权限"
                state.connected -> "已连接" + state.power?.let { " · 电量 $it%" }.orEmpty()
                else -> relay.linkStatus.ifBlank { "已配对" }
            },
            DayIcons.Watch,
            end = "设备",
            onClick = { activity.wristPage("DEVICE") },
        )
        if (paired) {
            RowSwitch("日序提醒发到手环", relay.localReminders, "经蓝牙直发，不读取其他应用的通知") {
                band.connection.setLocalReminders(it)
                if (it && !permitted) activity.connectWrist(true)
            }
            if (relay.localReminders)
                Item(
                    "提醒设置",
                    reminderRoute(vm.data?.profile?.reminders == true, vm.notifications, relay),
                    end = "测试",
                    onClick = { vm.show(Panel.REMINDERS) },
                )
        }
        Item("睡眠详情", "睡眠区间、分期及趋势", DayIcons.Bedtime, onClick = { activity.wristPage("SLEEP") })
        Item(
            "手环健康记录",
            "活动、心率、压力与其他测量",
            DayIcons.Vitality,
            onClick = { activity.wristPage("HEALTH") },
        )
    }
    if (paired) {
        WideButton(
            when {
                !permitted -> "允许附近设备并连接"
                state.occupied -> "正在与手环通信…"
                else -> "立即同步手环"
            },
            !state.occupied && !vm.busy,
        ) {
            activity.connectWrist(true)
        }
        if (
            state.message.isNotEmpty() &&
                !state.verifying &&
                !(state.failed && state.needsControlAccess)
        )
            Label(
                state.message,
                color = if (state.failed) palette.error else palette.onSurfaceVariant,
            )
        if (permitted && !state.needsControlAccess)
            com.codezyu.band.ui.ControlAccess(band, state, always = true)
    }
}
