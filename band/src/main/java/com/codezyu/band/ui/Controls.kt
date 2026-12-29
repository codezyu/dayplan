package com.codezyu.band.ui

import android.app.TimePickerDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.codezyu.band.*
import com.codezyu.band.ble.*
import java.time.LocalTime

@Composable private fun PickTime(time:LocalTime,label:String,change:(LocalTime)->Unit) {
    val ctx=LocalContext.current
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Text(label,Modifier.weight(1f))
        TextButton({TimePickerDialog(ctx,{_,hour,minute-> change(LocalTime.of(hour,minute))},time.hour,time.minute,true).show()}) {
            Text(clock(time),fontSize=20.sp,fontWeight=FontWeight.Bold)
        }
    }
}

private val thresholds=mapOf(
    Setting.HIGH to listOf(100,110,120,130,140,150),
    Setting.LOW to listOf(40,45,50),
    Setting.OXYGEN to listOf(75,80,85,90),
    Setting.INACTIVE to listOf(30,45,60,90,120)
)
private val defaults=mapOf(Setting.HIGH to 120, Setting.LOW to 45, Setting.OXYGEN to 90, Setting.INACTIVE to 60)
private fun Setting.unit()=when(this){ Setting.OXYGEN -> "%"; Setting.INACTIVE -> "分钟"; else -> "次/分" }
private fun description(key:Setting,value:SettingValue?):String{
    if(value==null) return "点按设置"
    if(key==Setting.WRIST) return if(value.enabled)"左手" else "右手"
    if(!value.enabled) return "关闭"
    return when(key){
        Setting.DND -> "每天 ${clock(value.from)} – ${clock(value.to)}"
        Setting.INACTIVE -> "${clock(value.from)} – ${clock(value.to)}  ·  ${value.number} 分钟"
        in thresholds -> "${value.number} ${key.unit()}"
        else -> "开启"
    }
}

@Composable fun Controls(band:Band,s:BandState,monitor:Boolean){
    var editing by remember {mutableStateOf<Setting?>(null)}
    Status(s)
    ControlAccess(band,s)
    val health=listOf(Setting.SLEEP,Setting.HEART,Setting.REALTIME,Setting.SPO,Setting.STRESS,Setting.HIGH,Setting.LOW,Setting.OXYGEN)
    val list=if(monitor) health else listOf(Setting.LIFT,Setting.ROTATE,Setting.WRIST,Setting.INACTIVE,Setting.DND)
    Section("手环设置")
    CardBox(padding=0){
        list.forEachIndexed { i,k->
            val supported=s.has(k)
            val pending=s.edits.latest(k)
            val failure=s.edits.failures[k.label]
            if(i>0)DividerLine()
            LineItem(k.label,when{
                s.features.isEmpty() -> "请先同步，读取手环支持的功能"
                !supported -> "当前固件未报告支持"
                pending!=null -> description(k,pending.value)+if(s.edits.active==pending) " · 正在写入" else " · 等待写入"
                failure?.isControlDenial()==true -> "请先检查手环控制权限"
                failure!=null -> "未确认 · $failure"
                else -> description(k,s.controls[k])
            },enabled=supported,click=if(supported){{editing=k}}else null)
        }
    }
    Caption("保存后可离开页面，设置会依次写入。手环端的改动可能无法自动读回。")
    if(!monitor){
        Section("在手环上设置")
        CardBox(padding=0){
            LineItem("亮度、熄屏时间和常亮显示","手环 → 设置 → 显示和亮度",Icons.Rounded.Brightness6)
            DividerLine()
            LineItem("振动强度","手环 → 设置 → 声音和振动（或振动强度）",Icons.Rounded.Vibration)
            DividerLine()
            LineItem("时间","每次连接时自动校准",Icons.Rounded.Schedule)
        }
    } else {
        Caption("科学睡眠的分期取决于固件。实时心率模式会增加手环耗电。异常提醒阈值按个人需要设置，不用于诊断。")
    }
    editing?.let { key->
        val old=s.edits.latest(key)?.value ?: s.controls[key]
        var v by remember(key) {mutableStateOf(old ?: if(key==Setting.DND) SettingValue(true,0,LocalTime.of(22,0),LocalTime.of(7,0)) else SettingValue(true,defaults[key]?:0))}
        AlertDialog(onDismissRequest={editing=null},title={Text(key.label)},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Segments(if(key==Setting.WRIST)listOf(true to "左手",false to "右手") else listOf(true to "开启",false to "关闭"),v.enabled){v=v.copy(enabled=it)}
                if(v.enabled && key in thresholds){
                    Caption("设置数值（${key.unit()}）")
                    val opts=thresholds.getValue(key)
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        opts.forEach { number->
                            FilterChip(v.number==number,{ v=v.copy(number=number) },label={Text("$number")})
                        }
                    }
                }
                if(v.enabled && key in listOf(Setting.INACTIVE,Setting.DND)){
                    PickTime(v.from,"每天开始"){v=v.copy(from=it)}
                    PickTime(v.to,"结束"){v=v.copy(to=it)}
                }
                if(key==Setting.HIGH || key==Setting.LOW) Caption("这是非活动状态下的心率提醒，运动心率上限单独设置。")
                if(key==Setting.STRESS) Caption("开启前需要已同步的手环压力校准数据。")
                if(key==Setting.DND) Caption("写入后会替换手环上的第一条勿扰时段。")
                if(key==Setting.REALTIME) Caption("更密集的测量可能缩短手环续航。")
            }
        },confirmButton={TextButton({editing=null;band.enqueue(DeviceEdit.Write(key,v))}){ Text("保存并写入") }},
            dismissButton={TextButton({editing=null}){Text("取消")}})
    }
}

private val days=listOf("一","二","三","四","五","六","日")
private fun repeats(mask:Int)=when(mask){
    0->"仅一次"
    31->"周一至周五"
    127->"每天"
    else -> days.filterIndexed { i,_->mask and (1 shl i)!=0 }.joinToString("、",prefix="周")
}
@Composable fun AlarmPage(band:Band,s:BandState) {
    var editing by remember {mutableStateOf<AlarmSlot?>(null)}
    var remove by remember {mutableStateOf<AlarmSlot?>(null)}
    Status(s,Page.ALARMS)
    ControlAccess(band,s)
    if(s.features.isNotEmpty() && !s.has(8,1) && !s.has(8,3)){
        Caption("此固件没有报告普通闹钟设置能力。")
        return
    }
    val ready=!s.edits.alarmsBusy && !s.verifying
    LaunchedEffect(s.address) {
        if(s.connected && ready && s.alarms==null && !s.needsControlAccess)
            band.enqueue(DeviceEdit.ReadAlarms)
    }
    if(s.needsControlAccess && s.alarms==null) return
    Primary(if(s.alarms==null)"从手环读取闹钟" else "刷新闹钟",ready,Icons.Rounded.Sync){band.enqueue(DeviceEdit.ReadAlarms)}
    val list=s.alarms
    if(list==null){
        Caption("先读取已保存的闹钟，再进行调整。手环上的智能闹钟会保留。")
        return
    }
    Section("普通闹钟","${list.size} / 5")
    if(list.isEmpty())CardBox { Caption("还没有普通闹钟") }
    for(a in list){
        CardBox{
            Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f).clickable(enabled=ready){ editing=a }) {
                    Text(clock(a.time),color=ink,fontWeight=FontWeight.Bold,fontSize=30.sp)
                    Caption(a.name+" · "+repeats(a.repeat))
                }
                Switch(a.enabled,{on->band.enqueue(DeviceEdit.Alarm(a,a.copy(enabled=on)))},enabled=ready)
            }
            Row{
                TextButton({editing=a},enabled=ready){Text("修改")}
                TextButton({remove=a},enabled=ready){Text("删除",color=scheme.error)}
            }
        }
    }
    if(list.size<5)OutlinedButton({editing=AlarmSlot(0,LocalTime.of(7,0),0,"闹钟",true)},Modifier.fillMaxWidth(),enabled=ready){Text("添加闹钟")}
    editing?.let { original->
        var a by remember(original){ mutableStateOf(original) }
        AlertDialog(onDismissRequest={editing=null},title={Text(if(a.id==0)"新闹钟" else "修改闹钟")},text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(a.name,{if(it.toByteArray().size<=24)a=a.copy(name=it)},label={Text("名称")},singleLine=true)
                PickTime(a.time,"响铃时间"){a=a.copy(time=it)}
                Caption("重复 · "+repeats(a.repeat))
                days.withIndex().chunked(4).forEach { row->
                    Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        row.forEach { (i,name)->
                            FilterChip(a.repeat and (1 shl i)!=0, {a=a.copy(repeat=a.repeat xor (1 shl i))},label={Text(name)})
                        }
                    }
                }
            }
        },confirmButton={TextButton({editing=null;band.enqueue(DeviceEdit.Alarm(original.takeIf {it.id!=0},a.copy(name=a.name.ifBlank{"闹钟"})))}){Text("保存到手环")}},
            dismissButton={TextButton({editing=null}){Text("取消")}})
    }
    remove?.let { a->Confirmation("删除闹钟？",clock(a.time)+" · "+a.name,"删除",{remove=null}){band.enqueue(DeviceEdit.Alarm(a,null))} }
}
