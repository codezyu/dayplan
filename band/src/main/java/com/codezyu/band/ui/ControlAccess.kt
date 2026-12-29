package com.codezyu.band.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.codezyu.band.Band
import com.codezyu.band.BandState
import com.codezyu.band.ble.BandOwner
import com.codezyu.band.ble.isControlDenial
import kotlinx.coroutines.launch

/** One place to recover the same restriction from alarms, faces, locate and reminders. */
@Composable fun ControlAccess(band:Band,s:BandState,always:Boolean=false) {
    if(s.address==null || (!always && !s.needsControlAccess && !s.verifying && s.verification==null)) return
    val scope=rememberCoroutineScope()
    var dialog by remember(s.address){ mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    val denied=s.needsControlAccess
    val result=s.verification
    val reason=s.controlError ?: s.edits.failures.values.lastOrNull { it.isControlDenial() }
    CardBox(padding=0) {
        if(denied || result!=null || s.verifying) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    Glyph(if(denied) Icons.Rounded.Lock else Icons.Rounded.Watch)
                    Text(when {
                        s.verifying -> "正在检查控制权限"
                        denied -> "手环控制受限"
                        else -> "手环控制检查"
                    },color=ink,fontWeight=FontWeight.SemiBold,fontSize=17.sp)
                }
                if(s.verifying) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Caption(s.message)
                } else {
                    if(result!=null) Caption(result,color=ink)
                    if(denied) Caption(when {
                        result==null -> "将使用现有配对重连，分别读取闹钟和表盘，不改动手环上的数据。"
                        !s.acceptsOwner -> "手环未报告账号核对功能。请保留配对，已同步的记录仍可查看。"
                        s.ownerSaved -> "请核对原账号和手环上的提示。若提示账号不一致，请取消，保留手环数据。"
                        else -> "健康同步和设备控制分别授权。可保留现有配对。仅在确认原账号时核对 ID。"
                    })
                    Primary(when {
                        result==null -> "检查控制权限"
                        denied -> "重连并检查"
                        else -> "重新检查"
                    },!s.occupied) { scope.launch { band.verifyControls() } }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        if(denied && s.acceptsOwner) TextButton({dialog=true},enabled=!s.occupied){Text("核对原账号")}
                        if(reason!=null || s.ownerSaved)
                            TextButton({details=!details}){Text(if(details)"收起" else "详情")}
                        if(!denied) TextButton({band.dismissVerification()}){Text("完成")}
                    }
                    if(details) {
                        if(reason!=null && (result==null || !reason.isControlDenial()))
                            Caption(if(reason.isControlDenial()) "手环返回无权限（100004）" else reason)
                        Caption("原账号核对 · "+when {
                            s.features.isEmpty() -> "设备能力未读取"
                            s.acceptsOwner -> "手环支持"
                            else -> "手环未报告支持"
                        })
                        if(s.ownerSaved) OwnerCommands(band,s){dialog=true}
                    }
                }
            }
        } else {
            LineItem("手环控制权限",if(s.ownerSaved)"已保存原账号 ID" else "闹钟、表盘或查找手环有问题时检查",
                Icons.Rounded.Lock,enabled=!s.occupied,click={scope.launch { band.verifyControls() }})
        }
    }
    if(dialog) OwnerDialog(s,{dialog=false}) { owner->
        dialog=false
        scope.launch { band.verifyControls(owner) }
    }
}

@Composable private fun OwnerCommands(band:Band,s:BandState,change:()->Unit) {
    val scope=rememberCoroutineScope()
    if(!s.needsControlAccess) TextButton(change,enabled=!s.occupied){Text("更改原账号 ID")}
    TextButton({scope.launch { band.removeOwner() }},enabled=!s.occupied){Text("仅移除本机保存的账号 ID")}
}

@Composable private fun OwnerDialog(s:BandState,dismiss:()->Unit,confirm:(BandOwner)->Unit) {
    // Never put an owner identifier in saved UI state, logs or the task queue.
    var number by remember { mutableStateOf("") }
    var help by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    var agreements by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest=dismiss,title={Text("核对原华为账号")},text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Caption("请使用这只手环上次绑定华为运动健康时的账号。仅填写 17 位数字 ID，无需手机号、密码或验证码。")
            OutlinedTextField(number,{value->
                val digits=value.trim()
                if(digits.length<=17 && digits.all { it in '0'..'9' }){
                    number=digits
                    checked=false
                }
            },label={Text("原账号 ID")},singleLine=true,modifier=Modifier.fillMaxWidth(),
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            TextButton({help=!help}){Text(if(help)"收起说明" else "如何找到这 17 位数字？")}
            if(help) Caption("电脑用原账号登录 cloud.huawei.com。Chrome 按 ⌘⌥I（Windows 按 F12），在「应用 → Cookie → cloud.huawei.com」查看 userId。只在这里填写数字，请勿复制整段 Cookie。记不起原账号时先找回账号，不要猜测。")
            Caption("填错 ID 可能触发手环重置。无法确认原账号或手环提示不一致时，请取消，切勿重置。",color=scheme.error)
            CheckLine("已核对是原账号，同意发给本手环验证。通过后仅在本机加密保存，以便重连。",checked){checked=it}
            if(s.has(1,0x30)) CheckLine("可选 · 我已同意华为用户许可、设备信息管理及软件更新服务声明，允许向手环确认。",agreements){agreements=it}
        }
    },confirmButton={TextButton({ confirm(BandOwner(number,agreements)) },
        enabled=checked && BandOwner.valid(number) && !s.occupied){Text("连接并检查")}},
        dismissButton={TextButton(dismiss){Text("取消")}})
}

@Composable private fun CheckLine(label:String,checked:Boolean,change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!checked) },verticalAlignment=Alignment.CenterVertically) {
        Checkbox(checked,change)
        Caption(label,Modifier.weight(1f),ink)
    }
}
