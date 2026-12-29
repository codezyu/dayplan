package com.codezyu.band.ui

import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.codezyu.band.*
import com.codezyu.band.ble.*
import kotlinx.coroutines.*
import java.time.LocalTime

enum class Page(val title:String) {
    HEALTH("健康"),SLEEP("睡眠"),DEVICE("设备"),PAIR("添加手环"),METRIC(""),
    ALARMS("闹钟"),FACES("表盘"),MONITOR("健康监测"),WEAR("佩戴与提醒"),
    FORWARD("通知转发"),WEATHER("天气同步"),DATA("数据管理"),SYNC("同步方式"),ABOUT("关于手环模块")
}

internal fun BandState.statusFor(page:Page):Pair<String,Boolean>{
    val s=this
    val waiting=edits.pending.size
    val notice=installNotice()
    if(notice!=null && (page==Page.FACES || notice.inProgress ||
            (page==Page.DEVICE && notice.detail!=null && message==notice.detail))){
        val percent=notice.percent?.let { " · $it%" }.orEmpty()
        return "${notice.title}$percent  ${notice.hint}" to (notice.detail!=null)
    }
    val errors=edits.failures.filterKeys { label ->
        when(page){
            Page.FACES -> label.endsWith("表盘")
            Page.ALARMS -> label.endsWith("闹钟")
            else -> false
        }
    }
    val message=when {
        waiting>0 -> {
            val status=if(s.busy && !s.holdingLink)s.message else "已排队，等待连接手环"
            "$status · 待确认 $waiting 项。可离开页面。"
        }
        s.busy -> s.message
        errors.isNotEmpty() -> errors.entries.last().let { "上次${it.key}未确认，${it.value}" }
        page==Page.FACES && "表盘" !in s.message -> ""
        page==Page.ALARMS && "闹钟" !in s.message -> ""
        else -> s.message
    }
    val failed=waiting==0 && !s.busy && (s.failed || errors.isNotEmpty())
    return message to failed
}

@Composable fun Status(s:BandState,page:Page=Page.DEVICE){
    val waiting=s.edits.pending.size
    val (message,failed)=s.statusFor(page)
    if(s.verifying || (failed && message.isControlDenial())) return
    if(message.isNotEmpty() || s.busy){
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(if(failed)scheme.errorContainer else scheme.surface)
            .padding(14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            if (waiting>0 || (s.busy && !s.holdingLink) || s.scanning) CircularProgressIndicator(Modifier.size(17.dp),strokeWidth=2.dp)
            else Icon(if(failed)Icons.Rounded.ErrorOutline else Icons.Rounded.Info,null,Modifier.size(18.dp),if(failed)scheme.onErrorContainer else accent)
            val expandable=failed && "28/0" in message && '\n' in message
            if(expandable) {
                var expanded by remember(message){mutableStateOf(false)}
                Column(Modifier.weight(1f)) {
                    Caption(message.substringBefore('\n'),color=scheme.onErrorContainer)
                    TextButton({expanded=!expanded}){Text(if(expanded)"收起" else "传输详情")}
                    if(expanded) SelectionContainer { Caption(message.substringAfter('\n'),color=scheme.onErrorContainer) }
                }
            } else Caption(message,color=if(failed)scheme.onErrorContainer else ink)
        }
    }
}

@Composable fun Device(band:Band,s:BandState,go:(Page)->Unit,sync:()->Unit){
    var confirmForget by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val connection by band.connection.state.collectAsStateWithLifecycle()
    val weather by band.weather.state.collectAsStateWithLifecycle()
    val scope=rememberCoroutineScope()
    if(s.address==null) PairCard{go(Page.PAIR)}
    else {
        CardBox {
            Row(verticalAlignment=Alignment.CenterVertically){
                FaceIllustration(Modifier.size(82.dp,116.dp),s.connected)
                Column(Modifier.weight(1f).padding(start=14.dp)){
                    Text(s.name,fontWeight=FontWeight.Bold,color=ink,fontSize=19.sp)
                    Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.padding(vertical=6.dp)){
                        Box(Modifier.size(8.dp).background(if(s.connected)tint(Mint) else soft,CircleShape))
                        Caption("  "+when {
                            connection.forwarding -> "已连接 · 通知转发中"
                            s.connected -> "已连接"
                            !connection.maintain -> "已配对 · 按需连接"
                            else -> connection.linkStatus.ifBlank { "等待连接" }
                        })
                        s.power?.let {Caption("   电量 $it%",color=tint(Mint))}
                    }
                    Caption("上次同步  ${syncLabel(s.synced)}")
                    if(expanded) {
                        s.firmware?.let {Caption("固件  $it")}
                        Caption(s.address)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Primary(if(s.holdingLink)"手环已连接" else if(s.occupied)"正在通信…" else "立即同步",!s.occupied,Icons.Rounded.Sync,sync)
        }
    }
    Status(s)
    ControlAccess(band,s)
    if(s.address!=null){
        Section("手环控制")
        CardBox(padding=0){
            LineItem("健康监测","心率、血氧、压力与科学睡眠",Icons.Rounded.MonitorHeart,tint(metrics.first().color),click={go(Page.MONITOR)})
            DividerLine()
            LineItem("佩戴与提醒","抬腕亮屏、久坐提醒、勿扰",Icons.Rounded.Watch,click={go(Page.WEAR)})
            DividerLine()
            LineItem("闹钟",icon=Icons.Rounded.Alarm,color=tint(Color(0xFFD48325)),click={go(Page.ALARMS)})
            DividerLine()
            LineItem("表盘",icon=Icons.Rounded.WatchLater,color=tint(Mint),click={go(Page.FACES)})
            if(s.find){
                DividerLine()
                LineItem("查找手环","让手环振动约 5 秒",Icons.Rounded.Vibration,enabled=!s.occupied,click={scope.launch { band.findBand() }})
            }
        }
    }
    Section("连接与同步")
    CardBox(padding=0){
        if(s.address==null){
            LineItem("表盘","在线下载、我的表盘与本地文件",Icons.Rounded.WatchLater,tint(Mint),click={go(Page.FACES)})
            DividerLine()
        }
        LineItem("通知转发",if(connection.localReminders) "日序提醒 · ${connection.localStatus}" else connection.description,Icons.Rounded.NotificationsActive,tint(Color(0xFFD48325)),click={go(Page.FORWARD)})
        DividerLine()
        LineItem("天气同步",weather.summary,Icons.Rounded.WbSunny,tint(Color(0xFF397CD7)),click={go(Page.WEATHER)})
        DividerLine()
        val mode=if(connection.maintain) "保持连接" else "按需连接"
        val period=if(s.period==0)"关闭定时同步" else "约每 ${s.period} 小时同步"
        LineItem("同步方式","$mode · $period",Icons.Rounded.Sync,click={go(Page.SYNC)})
    }
    TextButton({expanded=!expanded},Modifier.fillMaxWidth()) { Text(if(expanded)"收起设备详情" else "设备详情、权限与数据管理") }
    if(expanded) {
        if(!s.needsControlAccess && !s.verifying && s.verification==null) ControlAccess(band,s,always=true)
        CardBox(padding=0){
            LineItem("数据管理","导出、备份和恢复",Icons.Rounded.Storage,tint(Mint),click={go(Page.DATA)})
            DividerLine()
            LineItem("关于手环模块",icon=Icons.Rounded.Info,color=soft,click={go(Page.ABOUT)})
        }
    }
    if(s.address!=null && expanded){
        TextButton({confirmForget=true},enabled=!s.occupied,modifier=Modifier.fillMaxWidth()){Text("移除本机配对",color=scheme.error)}
    }
    if(confirmForget) Confirmation("移除本机配对？","将删除本机的连接凭据，保留健康记录。此操作不会重置手环。重新连接时可能需要在手环端重新配对。","移除",{confirmForget=false}){band.forget()}
}

@Composable fun Confirmation(title:String,message:String,ok:String,cancel:()->Unit,confirm:()->Unit) {
    AlertDialog(onDismissRequest=cancel,title={Text(title)},text={Text(message)},confirmButton={
        TextButton({cancel();confirm()}){Text(ok)}
    },dismissButton={TextButton(cancel){Text("取消")}})
}

@Composable fun PairPage(s:BandState,scan:()->Unit,pair:(Peripheral)->Unit){
    CardBox{
        Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){ FaceIllustration(Modifier.size(120.dp,164.dp),false) }
        Text("华为手环 8",fontSize=21.sp,fontWeight=FontWeight.Bold,color=ink)
        Caption("打开手机蓝牙，点亮手环并将它靠近手机。请在手环上确认首次配对。",Modifier.padding(vertical=12.dp))
        Primary(if(s.scanning)"正在搜索…" else "搜索附近手环", !s.scanning && !s.busy,Icons.AutoMirrored.Rounded.BluetoothSearching,scan)
    }
    Status(s)
    if(s.found.isNotEmpty()){
        CardBox(padding=0){
            s.found.forEachIndexed { i,d ->
                if(i>0)DividerLine()
                LineItem(d.name,d.address+(d.rssi?.let { "   $it dBm" } ?: " · 系统已配对"),Icons.Rounded.Watch,
                    enabled=!s.busy,click={pair(d)})
            }
        }
    }
    CardBox {
        Text("已绑定了其他应用？",color=ink,fontWeight=FontWeight.SemiBold)
        Caption("先停止其他运动应用的蓝牙连接。部分固件需要先在手环上选择连接新手机。Band 不会重置手环，也不会读取华为账号。",Modifier.padding(top=8.dp))
        Caption("恢复出厂设置会清除手环上的数据，请勿为了搜索设备直接重置。",Modifier.padding(top=6.dp))
    }
}

@Composable fun SyncPage(band:Band,s:BandState) {
    val mode by band.connection.state.collectAsStateWithLifecycle()
    CardBox(padding=0){
        val hint=when {
            mode.keepConnected -> "配对后在后台保持蓝牙连接，断开时自动重连"
            mode.wantsNotices -> "转发通知期间保持连接，关闭转发后按需连接"
            else -> "按需连接，完成同步或设置后断开"
        }
        LineItem("保持连接",hint,tail={
            Switch(mode.keepConnected,band.connection::keepConnected)
        })
        DividerLine()
        LineItem("打开时同步","回到日序时按需增量读取，15 分钟内不重复自动同步",tail={
            Switch(s.onOpen,{band.options(onOpen=it)})
        })
    }
    Section("定时同步")
    CardBox(padding=0){
        listOf(0,1,2,4,8,12,24).forEachIndexed {i,n->
            if(i>0) DividerLine()
            LineItem(if(n==0)"关闭" else "每 $n 小时",click={band.options(period=n)},tail={
                if(n==s.period) Icon(Icons.Rounded.CheckCircle,"已选",tint=accent)
            })
        }
    }
    Caption("保持连接与同步频率相互独立。开启通知转发期间需要保持连接。系统省电策略可能影响后台连接和定时同步。",Modifier.padding(horizontal=5.dp))
}

@Composable fun DataPage(band:Band,s:BandState) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var status by remember {mutableStateOf("")}
    var running by remember {mutableStateOf(false)}
    var restore by remember {mutableStateOf<Uri?>(null)}
    var format by remember {mutableStateOf("sqlite")}
    fun transfer(done:String,op:()->Unit){
        scope.launch{
            running=true;status="正在处理…"
            try { withContext(Dispatchers.IO){ op() }; status=done }
            catch(e:Exception){ status="操作失败，请检查文件格式和存储位置。" }
            finally { running=false }
        }
    }
    val create=rememberLauncherForActivityResult(CreateDocument("application/octet-stream")){ uri->
        if(uri!=null)transfer("已导出 ${format.uppercase()}"){band.store.export(uri,format)}
    }
    val read=rememberLauncherForActivityResult(OpenDocument()){ restore=it }
    val ready=!s.busy && !running
    Section("健康记录")
    CardBox(padding=0){
        for((type,label) in listOf("sqlite" to "备份 SQLite 数据库","json" to "导出 JSON","csv" to "导出 CSV")){
            LineItem(label,icon=Icons.Rounded.FileDownload,enabled=ready,click={
                format=type;create.launch("Band-${java.time.LocalDate.now()}.$type")
            })
            DividerLine()
        }
        LineItem("恢复 SQLite 备份",icon=Icons.Rounded.Restore,enabled=ready,click={read.launch(arrayOf("*/*"))})
    }
    if(status.isNotBlank())Caption(status,color=accent)
    Caption("导出包含健康与睡眠记录，不包含蓝牙配对凭据。文件由你选择保存位置，保存在本地即可离线使用。")
    restore?.let { uri->
        Confirmation("恢复记录？","将以备份中的健康和睡眠记录替换当前本地记录。设备配对保持不变。","恢复",{restore=null}){
            transfer("已恢复健康记录"){ band.store.restore(uri);band.feedback("已恢复健康记录") }
        }
    }
}

@Composable fun AboutPage(){
    CardBox{
        Text("日序 · 手环",fontSize=30.sp,color=accent,fontWeight=FontWeight.Bold)
        Caption("适用于华为手环 8 · 随日序更新")
        Caption("独立开源客户端，与华为没有隶属关系。无需账号及 HMS Core。健康测量仅供个人参考。",Modifier.padding(top=14.dp))
    }
    Section("数据与权限")
    CardBox{
        Caption("蓝牙权限用于搜索、连接和同步。Android 11 及以下扫描蓝牙时需要位置权限。通知转发默认关闭，开启后只通过蓝牙转发你选中应用的新通知。")
        Caption("启用天气同步后，仅在前台使用手机大致位置向 Open-Meteo 查询天气，不保存坐标。天气查询不包含健康记录或设备标识。",Modifier.padding(top=10.dp))
        Caption("手环明细保存在日序本机。开启 AI 分析后，可在「档案 → OpenCode Go」控制分享范围。更新应用请前往日序的「档案」。",Modifier.padding(top=10.dp))
    }
    Section("开源许可")
    CardBox{
        Text("GNU AGPL v3 或更高版本",color=ink,fontWeight=FontWeight.Bold)
        Caption("协议实现基于 Gadgetbridge 0.95.1 的华为模块，版权归 Gadgetbridge 贡献者及各文件所列作者所有。",Modifier.padding(vertical=10.dp))
        SelectionContainer { Caption("github.com/codezyu/dayplan\ngithub.com/codezyu/band\ncodeberg.org/Freeyourgadget/Gadgetbridge",color=accent) }
        val ctx=LocalContext.current
        var license by remember {mutableStateOf(false)}
        TextButton({license=!license}){Text(if(license)"收起许可" else "查看许可与来源")}
        if(license) Caption(remember {listOf("NOTICE.md","LICENSE").joinToString("\n\n"){ file->
            ctx.assets.open(file).bufferedReader().use{it.readText()}
        }})
    }
}
