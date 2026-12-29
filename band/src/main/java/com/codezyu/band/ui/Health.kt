package com.codezyu.band.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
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
import java.text.NumberFormat
import java.time.LocalDate
import kotlin.math.*

@Composable fun PairCard(open:()->Unit) {
    val dark=isSystemInDarkTheme()
    val colors=if(dark) listOf(Color(0xFF222B4F),Color(0xFF162D35)) else listOf(Color(0xFFE1E6FF),Color(0xFFDDF6F0))
    Row(Modifier.fillMaxWidth().clip(corner).background(Brush.linearGradient(colors)).clickable(onClick=open)
        .padding(start=20.dp,end=12.dp,top=13.dp,bottom=13.dp),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)) {
            Text("连接华为手环 8",fontSize=20.sp,fontWeight=FontWeight.Bold,color=ink)
            Caption("通过蓝牙同步，记录保存在本机",Modifier.padding(top=6.dp,bottom=14.dp))
            Button(onClick=open,shape=RoundedCornerShape(14.dp),contentPadding=PaddingValues(horizontal=18.dp,vertical=11.dp)){
                Icon(Icons.AutoMirrored.Rounded.BluetoothSearching,null,Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("添加手环",fontWeight=FontWeight.SemiBold)
            }
        }
        FaceIllustration(Modifier.size(94.dp,132.dp),false)
    }
}

fun number(n:Int?):String=n?.let { NumberFormat.getIntegerInstance().format(it) } ?: "—"
@Composable fun DayBar(day:LocalDate,change:(LocalDate)->Unit){
    val ctx=androidx.compose.ui.platform.LocalContext.current
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
        IconButton(onClick={change(day.minusDays(1))}){Icon(Icons.Rounded.ChevronLeft,"前一天",tint=soft)}
        TextButton(onClick={
            android.app.DatePickerDialog(ctx,{ _,year,month,d->change(LocalDate.of(year,month+1,d))},
                day.year,day.monthValue-1,day.dayOfMonth).apply{datePicker.maxDate=System.currentTimeMillis()}.show()
        }){
            Icon(Icons.Rounded.CalendarMonth,null,Modifier.size(17.dp))
            Spacer(Modifier.width(7.dp))
            Text(dateLabel(day),fontSize=15.sp)
        }
        IconButton(onClick={change(day.plusDays(1))},enabled=day<LocalDate.now()){Icon(Icons.Rounded.ChevronRight,"后一天")}
    }
}

@Composable fun Health(s:BandState, snap:Snapshot, add:()->Unit, detail:(Metric)->Unit,sleep:()->Unit) {
    val day=snap.day
    if(s.address==null) PairCard(add)
    val walk=metrics.first{it.id=="steps"}
    val green=tint(Mint)
    CardBox(Modifier.clickable { detail(walk) }){
        Row(verticalAlignment=Alignment.CenterVertically){
            Glyph(walk.icon,green,32)
            Text("步数",Modifier.padding(start=9.dp).weight(1f),color=green,fontWeight=FontWeight.Bold)
            Caption(if(day.date==LocalDate.now()) "今日累计" else "全天累计")
            Icon(Icons.Rounded.ChevronRight,null,tint=soft,modifier=Modifier.size(19.dp))
        }
        Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.padding(vertical=11.dp)){
            Column(Modifier.weight(1f)){
                Text(number(day.metrics["steps"]),fontWeight=FontWeight.Bold,fontSize=36.sp,letterSpacing=(-1).sp,color=ink)
                Caption(day.metrics["distance"]?.let { "%.2f 公里".format(it/1000.0) } ?: "距离  —")
            }
            val bins=snap.series("steps").groupBy { ((it.at-day.start)/3600).toInt() }.mapValues { it.value.sumOf(Point::value) }
            val top=max(1,bins.values.maxOrNull()?:0)
            val back=mutedBox
            Column(Modifier.weight(1.13f)){
                Canvas(Modifier.fillMaxWidth().height(58.dp)){
                    val delta=size.width/24
                    repeat(24){ hour->
                        val value=bins[hour]
                        val h=if(value==null || value==0) 5.dp.toPx() else (size.height*value/top).coerceAtLeast(5.dp.toPx())
                        drawRoundRect(if(value==null)back else green,androidx.compose.ui.geometry.Offset(hour*delta,size.height-h),
                            androidx.compose.ui.geometry.Size(delta*.62f,h),androidx.compose.ui.geometry.CornerRadius(delta*.35f))
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) { Caption("0 时");Caption("12");Caption("24") }
            }
        }
        DividerLine()
        Row(Modifier.fillMaxWidth().clickable(onClick=sleep).padding(top=12.dp),verticalAlignment=Alignment.CenterVertically){
            Icon(Icons.Rounded.Bedtime,null,Modifier.size(19.dp),tint(Sleep))
            Text("睡眠",Modifier.padding(start=9.dp).weight(1f),color=ink)
            Text(day.metrics["sleep"]?.let {duration(it/60)} ?: "暂无记录",color=soft,fontSize=14.sp)
            Icon(Icons.Rounded.ChevronRight,null,tint=soft,modifier=Modifier.size(19.dp))
        }
    }
    Section("健康指标",if(s.synced==0L)"等待同步" else "上次同步  ${syncLabel(s.synced)}")
    metrics.filterNot { it.id=="steps" || it.id=="distance" }.chunked(2).forEach { row->
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp),modifier=Modifier.height(IntrinsicSize.Min)){
            row.forEach { m ->
                val points=snap.series(m.id)
                val current=if(m.total) day.metrics[m.id] else points.lastOrNull()?.value
                val col=tint(m.color)
                Column(Modifier.weight(1f).fillMaxHeight().clip(corner).background(scheme.surface)
                    .clickable {detail(m)}.padding(15.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Icon(m.icon,null,tint=col,modifier=Modifier.size(19.dp))
                        Text(m.name,Modifier.padding(start=6.dp).weight(1f),color=col,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
                        Icon(Icons.Rounded.ChevronRight,null,tint=soft.copy(alpha=.65f),modifier=Modifier.size(16.dp))
                    }
                    Row(Modifier.padding(top=10.dp),verticalAlignment=Alignment.Bottom){
                        Text(number(current),fontSize=28.sp,color=ink,fontWeight=FontWeight.Bold)
                        Caption(m.unit,Modifier.padding(start=5.dp,bottom=4.dp))
                    }
                    Spark(points.map {it.value}.takeLast(72),col,Modifier.fillMaxWidth().height(40.dp))
                    Caption(when{
                        current==null -> "暂无记录"
                        m.total -> "全天累计"
                        else -> "最近 · "+time(points.last().at)
                    })
                }
            }
        }
    }
    CardBox(padding=0){LineItem("睡眠分析","分期、夜间心率与作息趋势",Icons.Rounded.Bedtime,tint(Sleep),click=sleep)}
}

@Composable private fun Stats(items:List<Pair<String,String>>){
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        for((label,value) in items){
            Column(Modifier.weight(1f)) {
                Caption(label)
                Text(value,color=ink,fontWeight=FontWeight.Bold,fontSize=18.sp)
            }
        }
    }
}

@Composable fun History(snap:Snapshot,key:String,col:Color,unit:String){
    var count by remember(key) {mutableIntStateOf(7)}
    val days=snap.days.takeLast(count)
    val values=days.mapNotNull { it.metrics[key] }
    val fmt:(Int)->String=if(key=="sleep") ({duration(it/60)}) else ({number(it)})
    CardBox{
        Segments(listOf(7 to "7 天",30 to "30 天",90 to "90 天",365 to "1 年"),count){count=it}
        Spacer(Modifier.height(16.dp))
        HistoryChart(days,key,tint(col),unit,fmt)
        if(values.isNotEmpty()){
            Spacer(Modifier.height(16.dp))
            Text("平均  ${fmt(values.average().roundToInt())} $unit",fontWeight=FontWeight.Bold,color=ink)
            Caption("统计 ${values.size} 个有记录的日期，缺失日期不计入平均值。")
        }
    }
}

@Composable fun MetricDetail(snap:Snapshot,m:Metric){
    val points=snap.series(m.id)
    val values=points.map { it.value }
    val color=tint(m.color)
    val end=snap.day.date.plusDays(1).start()
    CardBox{
        Row(verticalAlignment=Alignment.CenterVertically){
            Glyph(m.icon,color)
            Text(if(m.total)"  累计" else "  最近记录",color=color,fontWeight=FontWeight.Bold)
        }
        Row(verticalAlignment=Alignment.Bottom){
            Text(number(if(m.total)snap.day.metrics[m.id] else values.lastOrNull()),fontWeight=FontWeight.Bold,color=ink,fontSize=38.sp)
            Caption(m.unit,Modifier.padding(start=7.dp,bottom=7.dp))
        }
        Spacer(Modifier.height(12.dp))
        PointChart(points,m,snap.day.start,end)
        if(!m.total && values.isNotEmpty()){
            Spacer(Modifier.height(14.dp))
            Stats(listOf("最低" to values.min().toString(),"平均" to values.average().roundToInt().toString(),"最高" to values.max().toString()))
        }
        Caption(m.hint,Modifier.padding(top=12.dp))
    }
    Section("历史趋势")
    History(snap,m.id,m.color,m.unit)
    val baseline=snap.days.dropLast(1).takeLast(30).mapNotNull { it.metrics[m.id] }
    if(baseline.isNotEmpty()){
        val avg=baseline.average().roundToInt()
        CardBox{
            Caption("个人参考 · 过去 30 天中的 ${baseline.size} 天")
            Text("均值  $avg ${m.unit}",color=ink,fontWeight=FontWeight.SemiBold,fontSize=18.sp)
            snap.day.metrics[m.id]?.let {
                val delta=it-avg
                Caption("本日${if(m.total)"合计" else "平均"} ${if(delta==0)"与参考均值相同" else if(delta>0)"高出 $delta ${m.unit}" else "低于均值 ${-delta} ${m.unit}"}")
            }
        }
    }
    var limit by remember(snap.day.date,m){mutableIntStateOf(15)}
    Section("原始记录","${points.size} 条")
    CardBox(padding=0){
        if(points.isEmpty()) Caption("当天没有分时记录",Modifier.padding(18.dp))
        points.asReversed().take(limit).forEach { p->
            Row(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=10.dp),horizontalArrangement=Arrangement.SpaceBetween){
                Caption(time(p.at)); Text("${sampleValue(m.id,p.value)} ${m.unit}",color=ink)
            }
        }
        if(limit<points.size) TextButton(onClick={limit+=30},modifier=Modifier.fillMaxWidth()){Text("显示更多")}
    }
}
