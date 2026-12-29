package com.codezyu.band.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.codezyu.band.BandState
import com.codezyu.band.data.*
import java.time.*
import kotlin.math.*

@Composable fun SleepPage(s:BandState,snap:Snapshot,connect:()->Unit,goal:(Int)->Unit) {
    val day=snap.day
    var editing by remember {mutableStateOf(false)}
    val record=snap.mainSleep ?: snap.sessions.maxByOrNull { it.recorded }
    var chosen by remember(snap.sessions){mutableStateOf(record)}
    val n=chosen
    val lavender=Color(0xFFE0DEFF)
    val total=day.metrics["sleep"]?.div(60)
    Column(Modifier.fillMaxWidth().clip(corner).background(Brush.linearGradient(listOf(Color(0xFF343680),Color(0xFF6656C7)))).padding(20.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Icon(Icons.Rounded.Bedtime,null,tint=lavender,modifier=Modifier.size(19.dp))
            Spacer(Modifier.width(7.dp))
            Text(if(snap.sessions.any { it.unspecified>0 })"睡眠记录区间" else "累计睡眠",color=lavender,modifier=Modifier.weight(1f))
            Text("目标 ${duration(s.goal)}",color=Color.White,fontSize=13.sp,modifier=Modifier
                .clip(CircleShape).background(Color.White.copy(alpha=.12f)).clickable { editing=true }.padding(horizontal=11.dp,vertical=7.dp))
        }
        Spacer(Modifier.height(15.dp))
        val unfinished=day.date==LocalDate.now() && s.healthIncomplete
        Text(total?.let(::duration) ?: if(unfinished)"睡眠记录待同步" else "暂无睡眠记录",color=Color.White,fontSize=if(total==null)25.sp else 32.sp,fontWeight=FontWeight.Bold)
        if(n!=null){
            val partial=snap.sessions.any{ it.unspecified>0 }
            if(!partial) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(progress={ (total!!/s.goal.toFloat()).coerceIn(0f,1f) },
                    modifier=Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),color=Color(0xFFA9F4DE),trackColor=Color.White.copy(alpha=.18f))
            }
            Spacer(Modifier.height(12.dp))
            Caption(when{
                partial -> "包含未分期区间，无法确认其中的实际睡眠时间。"
                total!!<s.goal -> "距个人目标还差 ${duration(s.goal-total)}"
                else -> "已达到个人目标"
            },color=lavender)
            day.metrics["score"]?.let { Caption("手环报告的睡眠评分  $it",color=lavender) }
        } else {
            Caption(when {
                s.address==null -> "连接手环，查看每晚的睡眠变化。"
                unfinished -> "本次同步未完成。请靠近手环后点右上角重试，历史记录仍保留。"
                else -> "醒来后可点右上角刷新，补读最近的睡眠记录。"
            },Modifier.padding(top=7.dp),lavender)
        }
    }
    if(s.address==null && n==null) PairCard(connect)
    if(n!=null){
        Section("睡眠时间轴","${snap.sessions.size} 段记录")
        CardBox{
            if(snap.sessions.size>1) {
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    snap.sessions.forEach { item->
                        FilterChip(item==n,{ chosen=item },label={Text((if(item.nap)"午睡 " else "")+time(item.start)+"–"+time(item.end))})
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Column { Caption("开始"); Text(time(n.start),fontSize=23.sp,color=ink,fontWeight=FontWeight.Bold) }
                Column(horizontalAlignment=Alignment.End) {Caption("结束");Text(time(n.end),fontSize=23.sp,color=ink,fontWeight=FontWeight.Bold)}
            }
            Spacer(Modifier.height(14.dp))
            SleepChart(n)
            Spacer(Modifier.height(16.dp))
            val observed=n.phases.sumOf { (it.end-it.start).toInt() }
            for((kind,items) in n.phases.groupBy {it.kind}.toSortedMap()){
                val amount=items.sumOf { (it.end-it.start).toInt() }
                Row(Modifier.padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.size(9.dp).background(phaseColors[kind],CircleShape))
                    Text(phaseNames[kind],Modifier.padding(start=8.dp).weight(1f),color=ink,fontSize=14.sp)
                    Text(duration(amount/60),color=ink,fontWeight=FontWeight.Medium,fontSize=15.sp)
                    Spacer(Modifier.width(12.dp))
                    Caption("${(100.0*amount/observed).roundToInt()}%")
                }
            }
            if(n.phases.any { it.kind==4 }) Caption("清醒 ${n.phases.count{it.kind==4}} 次，共 ${duration(n.awake/60)}")
            if(n.gapSeconds>0) Caption("记录空档 ${duration((n.gapSeconds/60).toInt())}，已从时长中扣除。")
            if(n.unspecified>0) Caption("手环只给出了部分区间的起止时间。未分期部分以灰色呈现。",Modifier.padding(top=8.dp))
            else Caption("各阶段按有记录的时长占比显示，累计睡眠已扣除明确的清醒时段。",Modifier.padding(top=8.dp))
        }
        for(m in metrics.take(2)){
            val points=snap.series(m.id,n.start,n.end)
            Section("睡眠期间的${m.name}")
            CardBox{
                PointChart(points,m,n.start,n.end)
                if(points.isNotEmpty()){
                    val values=points.map {it.value}
                    Caption("最低 ${values.min()}  ·  平均 ${values.average().roundToInt()}  ·  最高 ${values.max()} ${m.unit}")
                }
            }
        }
    }else{
        CardBox {
            Text("关于睡眠分期",fontSize=16.sp,fontWeight=FontWeight.Bold,color=ink)
            Caption("手环固件可能仅提供睡眠起止时间。Band 只展示实际收到的阶段，不推测深睡或快速眼动时长。",Modifier.padding(top=8.dp))
        }
    }
    Section("睡眠趋势","按醒来日期统计")
    History(snap,"sleep",Sleep,"")
    val recent=snap.days.takeLast(30).mapNotNull { it.metrics["sleep"]?.div(60) }
    if(recent.size>=2){
        val mean=recent.average()
        val sd=sqrt(recent.sumOf { (it-mean).pow(2) }/recent.size).roundToInt()
        CardBox{
            Text("近 30 天记录时长波动",color=ink,fontWeight=FontWeight.Bold)
            Text("$sd 分钟",color=tint(Sleep),fontSize=26.sp,fontWeight=FontWeight.Bold)
            Caption("按 ${recent.size} 天的睡眠记录时长计算标准差，数值越小表示时长越接近。区间记录可能包括清醒时间。")
        }
    }
    if(editing){
        var target by remember {mutableIntStateOf(s.goal)}
        AlertDialog(onDismissRequest={editing=false},title={Text("个人睡眠目标")},text={
            Column{
                Text(duration(target),fontSize=24.sp,fontWeight=FontWeight.Bold)
                Slider(target.toFloat(),{ target=(it/15).roundToInt()*15 },valueRange=240f..720f,steps=31)
                Caption("用于对照记录时长，可随时调整。")
            }
        },confirmButton={TextButton({goal(target);editing=false}){Text("保存")}},dismissButton={TextButton({editing=false}){Text("取消")}})
    }
}
