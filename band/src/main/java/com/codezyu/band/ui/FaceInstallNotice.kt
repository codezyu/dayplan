package com.codezyu.band.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.codezyu.band.*
import com.codezyu.band.ble.Face
import com.codezyu.band.ble.TransferStage
import com.codezyu.band.ble.isControlDenial

internal data class InstallNotice(
    val title:String, val hint:String, val percent:Int?=null,
    val installed:Face?=null, val detail:String?=null
){
    val inProgress get()=detail==null && installed==null
}

internal fun BandState.installNotice():InstallNotice? {
    val status=installation
    val pending=edits.pending.any { it is DeviceEdit.Install }
    if(pending && edits.active !is DeviceEdit.Install)
        return InstallNotice("安装已排队",if(connected)"手环忙完后会自动开始。" else "正在等待连接，请让手环靠近手机。")
    val error=edits.failures["安装表盘"]
    if(error!=null && !pending){
        val sent=status?.progress?.sentPercent
        val name=status?.title?.let { "「$it」" } ?: "上次表盘"
        val title=when {
            error.isControlDenial() || "拒绝" in error -> "手环拒绝了安装"
            sent==100 -> "$name 安装结果待核对"
            sent!=null && sent>0 -> "$name 传输中断 · $sent%"
            status==null -> "上次安装未确认"
            else -> "$name 未开始传输"
        }
        val hint=when {
            error.isControlDenial() -> "请先检查手环控制权限。"
            "请先在" in error || "请在系统设置" in error -> error
            "表盘包" in error || "文件" in error -> "请重新选择适配手环 8 的 .hwt 文件。"
            else -> "先刷新手环列表，确认没装上再重试。"
        }
        return InstallNotice(title,hint,detail=error)
    }
    status?.installed?.let { face->
        val hint=if(face.current)"手环正在使用这款表盘。" else "已保存到手环，点「使用」即可切换。"
        return InstallNotice("「${status.title}」已安装",hint+if(status.previewSaved)"" else "手机未能保存预览图。",installed=face)
    }
    if(!pending) return null
    if(status==null) return InstallNotice("正在准备表盘","正在读取手机上的文件。")
    val progress=status.progress
    val name="「${status.title}」"
    return when {
        progress.stage==TransferStage.PREPARING -> InstallNotice("正在准备$name","请保持手环靠近手机。")
        progress.stage==TransferStage.CHECKING -> InstallNotice("正在核对安装结果","正在从手环读取表盘列表。")
        progress.stage==TransferStage.REPLAY ->
            InstallNotice("正在传输$name","正在自动补发，请保持手环靠近手机。",progress.sentPercent)
        progress.sentPercent==100 -> InstallNotice("传输完成","等待手环返回安装结果，无需操作。")
        else -> InstallNotice("正在传输$name","请保持手环靠近手机，无需在手环上操作。",progress.sentPercent)
    }
}

@Composable internal fun FaceInstallCard(notice:InstallNotice,ready:Boolean,refresh:()->Unit,
                                         use:(Face)->Unit,dismiss:()->Unit) {
    val error=notice.detail
    val face=notice.installed
    var details by remember(error){ mutableStateOf(false) }
    CardBox(padding=16) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            when {
                error!=null -> Glyph(Icons.Rounded.Info,scheme.error)
                face!=null -> Glyph(Icons.Rounded.CheckCircle)
                notice.percent!=null -> Glyph(Icons.Rounded.WatchLater)
                else -> CircularProgressIndicator(Modifier.size(23.dp),strokeWidth=2.dp)
            }
            Text(notice.title,Modifier.weight(1f),color=ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
            if(face!=null) IconButton(dismiss){Icon(Icons.Rounded.Close,"关闭安装提示",tint=soft)}
            notice.percent?.let { Text("$it%",color=accent,fontWeight=FontWeight.Bold,fontSize=19.sp) }
        }
        notice.percent?.let {
            LinearProgressIndicator(progress={it/100f},modifier=Modifier.padding(top=12.dp)
                .fillMaxWidth().height(6.dp).clip(corner))
        }
        Caption(notice.hint,Modifier.padding(top=8.dp))
        if(face!=null && !face.current) TextButton({use(face)},enabled=ready){Text("使用")}
        if(error!=null) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(refresh,enabled=ready){Text("刷新手环列表")}
                TextButton({details=!details}){Text(if(details)"收起" else "传输详情")}
            }
            if(details) SelectionContainer { Caption(error) }
        }
    }
}
