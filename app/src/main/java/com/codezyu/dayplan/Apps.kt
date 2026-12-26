package com.codezyu.dayplan

import android.content.Intent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import java.time.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class AppEntry(val id: String, val title: String)

@Composable
fun Apps(vm: Assistant, activity: MainActivity, d: Dashboard) {
    var p by remember { mutableStateOf(d.profile) }
    val editing = vm.panel == Panel.APPS
    val apps by
        produceState<List<AppEntry>?>(null) {
            value =
                withContext(Dispatchers.IO) {
                    val pm = activity.packageManager
                    pm.queryIntentActivities(
                            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                            0,
                        )
                        .filter {
                            it.activityInfo.packageName != activity.packageName &&
                                it.activityInfo.packageName != "com.codezyu.band"
                        }
                        .map { AppEntry(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
                        .distinctBy { it.id }
                        .sortedBy { it.title.lowercase() }
                }
        }
    var search by rememberSaveable { mutableStateOf("") }
    var filter by remember { mutableIntStateOf(0) }
    if (!editing) {
        val stop = vm.panel == Panel.STOP
        PanelPage(if (stop) "停止私人应用" else "集中看消息", vm) {
            Label("点“打开”主动查看。点“去停止”进入系统应用详情，再由你确认结束运行。办公应用不会出现在这里。")
            apps
                ?.filter { it.id in d.profile.privateApps }
                ?.forEach { item ->
                    Tile {
                        Item(item.title) {
                            TextButton(onClick = { activity.openApp(item.id, false) }) {
                                Text("打开")
                            }
                            TextButton(onClick = { activity.openApp(item.id, true) }) {
                                Text("去停止")
                            }
                        }
                    }
                }
            TextButton(onClick = { vm.show(Panel.APPS) }) { Text("编辑应用名单") }
        }
        return
    }
    Column(
        Modifier.fillMaxSize().imePadding().padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.show(null) }) { Icon(Icons.Rounded.Close, "关闭") }
            Text("应用管理", fontWeight = FontWeight.Bold, fontSize = 21.sp)
        }
        Label("选中私人应用后，日序会安排集中查看和停止提醒。办公应用始终保留。未选择的应用不受影响。")
        Segments(listOf("私人 · ${p.privateApps.size}", "办公 · ${p.officeApps.size}"), filter) {
            filter = it
        }
        OutlinedTextField(
            search,
            { search = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("搜索应用") },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            shape = RoundedCornerShape(16.dp),
        )
        val list =
            apps.orEmpty().filter {
                it.title.contains(search, true) || it.id.contains(search, true)
            }
        if (apps == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(
            Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).background(palette.surface)
        ) {
            items(list, key = { it.id }) { item ->
                val office = item.id in p.officeApps
                val checked = if (filter == 0) item.id in p.privateApps else office
                val locked = filter == 0 && office
                fun change() {
                    if (locked) return
                    p =
                        if (filter == 0)
                            p.copy(
                                managed = if (checked) p.managed - item.id else p.managed + item.id
                            )
                        else
                            p.copy(
                                managed = p.managed - item.id,
                                officeApps =
                                    if (checked) p.officeApps - item.id else p.officeApps + item.id,
                            )
                }
                Item(
                    item.title,
                    if (locked) "办公应用，已保留" else "",
                    onClick =
                        if (locked) null
                        else {
                            { change() }
                        },
                ) {
                    Checkbox(checked, { change() }, enabled = !locked)
                }
            }
            if (list.isEmpty() && apps != null) item { Label("没有匹配的应用", Modifier.padding(20.dp)) }
        }
        vm.error?.let { Label(it, color = palette.error) }
        WideButton("保存名单", !vm.busy) { vm.run { vm.app.engine.setProfile(p) } }
    }
}
