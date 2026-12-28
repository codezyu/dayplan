package com.codezyu.dayplan

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

private fun MainActivity.openSetting(intent: Intent, fallback: String) {
    runCatching { startActivity(intent) }.onFailure { open(Intent(fallback)) }
}

@Composable
fun SourcesScreen(vm: Assistant, d: Dashboard, activity: MainActivity) {
    val board = vm.board
    val api = Build.VERSION.SDK_INT
    PanelPage("状态数据来源", vm) {
        Label("按需开启。未授权的项目保留未知。发给模型的摘要范围在「档案 → OpenCode Go」管理。")
        SectionTitle("天气与空气质量")
        OutdoorSettings(vm, activity)
        SectionTitle("手环与健康记录")
        Tile { Item("Band 健康记录", d.band.label, DayIcons.Watch, onClick = { vm.show(Panel.BAND) }) }
        Label(
            if (d.band.local != null) "从本机分时记录分析。最新一次采样不代表此刻的身体状态。"
            else if (d.band.access == BandAccess.CONNECTED) "仅有摘要授权。点上方 Band 可授权同步分时记录。"
            else "优先读取 Band 已同步的睡眠、心率、压力和活动。最近有步数不等于持续走动，日序无法读取手环的久坐提醒事件。"
        )
        val granted = board?.platform?.granted ?: 0
        val available = HealthPlatform.available(activity)
        Tile {
            Item(
                "Android 健康平台",
                when {
                    !available -> "此设备暂不支持"
                    granted > 0 -> "已允许 $granted 项"
                    else -> "可选 · 读取已有记录"
                },
                DayIcons.Vitality,
            ) {
                if (available)
                    TextButton(
                        onClick = {
                            if (granted == 0) activity.askHealth()
                            else if (Build.VERSION.SDK_INT >= 34)
                                activity.openSetting(
                                    Intent(
                                            android.health.connect.HealthConnectManager
                                                .ACTION_MANAGE_HEALTH_PERMISSIONS
                                        )
                                        .putExtra(Intent.EXTRA_PACKAGE_NAME, activity.packageName),
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                )
                        }
                    ) {
                        Text(if (granted > 0) "管理" else "授权")
                    }
            }
        }
        Label("授权后，日序在前台读取饮水、食物能量、步数、心率、运动时段及热量消耗。平台需要有其他应用写入的记录。开启 AI 后仅分享获准的摘要。")
        SectionTitle("用屏与音乐")
        Tile {
            Item(
                "手机使用时间",
                when {
                    api < 28 -> "需 Android 9 或以上"
                    board?.screen?.authorized == true -> "已允许使用情况访问"
                    else -> "使用情况访问权限"
                },
                DayIcons.Phone,
            ) {
                if (api >= 28)
                    TextButton(
                        onClick = {
                            activity.openSetting(
                                Intent(
                                    Settings.ACTION_USAGE_ACCESS_SETTINGS,
                                    Uri.parse("package:${activity.packageName}"),
                                ),
                                Settings.ACTION_USAGE_ACCESS_SETTINGS,
                            )
                        }
                    ) {
                        Text("去设置")
                    }
            }
        }
        Label("用系统亮屏、解锁、锁屏和息屏事件估算手机时长。不保存应用名单、浏览内容或屏幕画面。电脑时间按已过去的工作时段推算。")
        Tile {
            Item(
                "音乐播放时长",
                when {
                    board?.music?.connected == true -> "已连接播放会话"
                    board?.music?.granted == true -> "已授权，等待系统连接"
                    else -> "需单独开启通知使用权"
                },
                DayIcons.Music,
            ) {
                TextButton(
                    onClick = {
                        val intent =
                            if (Build.VERSION.SDK_INT >= 30)
                                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                                    .putExtra(
                                        Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                        ComponentName(activity, MusicListener::class.java)
                                            .flattenToString(),
                                    )
                            else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        activity.openSetting(intent, Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    }
                ) {
                    Text("去设置")
                }
            }
        }
        Label(
            "Android 的通知使用权范围较广。日序只订阅播放器的播放与暂停状态，不读取通知正文、不记录歌名，也不使用麦克风。仅汇总授权后可识别的音乐会话，不支持的播放器可能漏计。"
        )
        Label("可以随时在系统设置中关闭这些权限。饮水提醒和活动偏好可在“生活偏好”调整。")
        Tile { Item("生活偏好", "年龄、饮水与活动", DayIcons.Tune, onClick = { vm.show(Panel.RULES) }) }
    }
}
