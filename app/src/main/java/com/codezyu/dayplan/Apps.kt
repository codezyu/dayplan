package com.codezyu.dayplan

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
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

internal fun privatePanel(action: String) =
    when (action) {
        "open" -> Panel.OPEN
        "stop" -> Panel.STOP
        else -> null
    }

internal fun Context.privateIntent(pkg: String, stop: Boolean): Intent? =
    if (stop) Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
    else packageManager.getLaunchIntentForPackage(pkg)

internal fun Context.singlePrivateIntent(target: Panel?, profile: Profile?): Intent? {
    if (target != Panel.OPEN && target != Panel.STOP) return null
    val only = profile?.privateApps?.singleOrNull() ?: return null
    return privateIntent(only, target == Panel.STOP)
}

/** Only an explicit tap opens an application or its system settings. */
internal fun Context.reminderIntent(action: String, profile: Profile?): Intent {
    singlePrivateIntent(privatePanel(action), profile)?.let {
        return it
    }
    return Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .putExtra("apps", action)
}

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
        PanelPage(if (stop) "关闭私人应用" else "集中看消息", vm) {
            Label(if (stop) "选择应用，在系统详情中确认停止。办公应用不会列在这里。" else "选择要查看的应用，结束时日序会提醒关闭。")
            val privateItems = apps?.filter { it.id in d.profile.privateApps }
            if (privateItems == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (privateItems.isEmpty()) Label("目前没有可以操作的私人应用。")
            else
                Tile {
                    for (item in privateItems) Item(
                        item.title,
                        end = if (stop) "去停止" else "打开",
                        onClick = { activity.openApp(item.id, stop) },
                    )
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
            IconButton(onClick = vm::closePanel) { Icon(Icons.Rounded.Close, "关闭") }
            Text("应用管理", fontWeight = FontWeight.Bold, fontSize = 21.sp)
        }
        Label("集中看消息时提醒打开，结束时提醒关闭。办公应用始终保留。")
        if (d.profile.privateApps.isNotEmpty() && p == d.profile) {
            val now = vm.now.offsetFrom(d.today.plan.date)
            val cue =
                d.today.plan.cues(p, d.responses).firstOrNull {
                    it.at > now && it.apps.isNotEmpty()
                }
            if (!p.reminders || !vm.notifications)
                TextButton({ vm.show(Panel.REMINDERS) }) { Text("开启手机提醒") }
            else cue?.let { Label("下一条 · ${it.at.clock()}  ${it.title}", color = palette.primary) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ activity.privateAction(Panel.OPEN) }, Modifier.weight(1f)) {
                    Text("打开查看")
                }
                OutlinedButton({ activity.privateAction(Panel.STOP) }, Modifier.weight(1f)) {
                    Text("去关闭")
                }
            }
        }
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
