package com.codezyu.dayplan

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun OutdoorSettings(vm: Assistant, activity: MainActivity) {
    val state by vm.app.outside.state.collectAsState()
    Tile {
        RowSwitch(
            "室外环境建议",
            state.enabled,
            "仅在日序前台用大致位置，以 0.1° 网格向 Open-Meteo 查询天气和空气质量。坐标不保存、不发给 AI。环境数值可在 AI 设置中关闭共享。",
        ) {
            activity.setOutdoor(it)
        }
        if (state.enabled) {
            Item(
                if (state.loading) "正在更新…" else "更新环境数据",
                state.message.ifBlank { state.report?.let { "上次更新 " + it.fetchedTime } ?: "等待更新" },
                DayIcons.WbSunny,
                onClick =
                    if (state.loading) null
                    else {
                        { activity.refreshOutdoor() }
                    },
            )
        }
    }
}

@Composable
internal fun OutdoorPanel(vm: Assistant, board: DailyBoard) {
    val state by vm.app.outside.state.collectAsState()
    if (!state.enabled) return
    val x = board.outside
    val advice = board.body.outside
    val links = LocalUriHandler.current
    SectionTitle("室外环境") { TextButton(onClick = { vm.show(Panel.SOURCES) }) { Text("数据来源") } }
    Tile {
        if (x == null) {
            Item(
                "等待环境数据",
                state.message.ifBlank { "没有当前时段的数据，点此重新获取。" },
                DayIcons.WbSunny,
                onClick = { vm.show(Panel.SOURCES) },
            )
        } else {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        x.temperature?.let { "${it.roundToInt()}°C" } ?: "气温未知",
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        advice?.label ?: "室外预报",
                        color = palette.primary,
                        modifier = Modifier.weight(1f),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Label(
                    listOfNotNull(
                            x.apparent?.let { "体感 ${it.roundToInt()}°C" },
                            x.humidity?.let { "湿度 $it%" },
                            x.wind?.let {
                                "${x.windFrom?:"风速"} ${String.format(Locale.ROOT,"%.1f",it)} m/s"
                            },
                            x.gust?.let { "阵风 ${it.roundToInt()} m/s" },
                        )
                        .joinToString("  ·  ")
                        .ifBlank { "暂无天气预报" }
                )
                HorizontalDivider(color = palette.outlineVariant)
                Text(
                    x.aqi?.let { "美标 AQI $it · ${x.airLabel}" } ?: "空气质量指数暂缺",
                    fontWeight = FontWeight.Medium,
                )
                if (x.pm25 != null || x.pm10 != null)
                    Label(
                        listOfNotNull(
                                x.pm25?.let { "PM2.5  $it μg/m³" },
                                x.pm10?.let { "PM10  $it μg/m³" },
                            )
                            .joinToString("  ·  ")
                    )
                Text(advice?.advice ?: "等待 AI 结合你的安排分析。", fontSize = 15.sp, lineHeight = 22.sp)
                state.report?.let { Label("本小时室外预报 · ${it.fetchedTime} 获取。室内情况未知。") }
                if (state.message.isNotBlank()) Label(state.message)
                TextButton(
                    onClick = { links.openUri("https://open-meteo.com/en/docs/air-quality-api") },
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text("Open-Meteo · CAMS 空气质量预报", fontSize = 12.sp)
                }
            }
        }
    }
}
