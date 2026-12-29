package com.codezyu.band.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.codezyu.band.data.*
import kotlin.math.*
import java.time.format.DateTimeFormatter

private fun DrawScope.curve(dots:List<Offset>,color:Color,fill:Boolean,width:Float){
    if(dots.isEmpty()) return
    if(dots.size==1){
        drawCircle(color,width*1.6f,dots.first())
        return
    }
    val line=Path().apply {
        moveTo(dots.first().x,dots.first().y)
        for(p in dots.drop(1)) lineTo(p.x,p.y)
    }
    if(fill) {
        val area=Path().apply{
            addPath(line)
            lineTo(dots.last().x,size.height)
            lineTo(dots.first().x,size.height)
            close()
        }
        drawPath(area,Brush.verticalGradient(listOf(color.copy(alpha=.23f),color.copy(alpha=.01f))))
    }
    drawPath(line,color,style=Stroke(width=width,cap=StrokeCap.Round,join=StrokeJoin.Round))
}

@Composable fun Spark(values: List<Int>,color:Color,mod:Modifier) {
    Canvas(mod){
        if(values.isEmpty()) {
            drawLine(color.copy(alpha=.35f),Offset(0f,size.height*.68f),Offset(size.width,size.height*.68f),
                strokeWidth=1.5.dp.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(),5.dp.toPx())))
        } else {
            val lo=values.min()
            val span=max(1,values.max()-lo)
            val gap=(size.width-8f)/max(1,values.size-1)
            val dots=values.mapIndexed{i,y->Offset(4+i*gap,size.height*(.8f-.6f*(y-lo)/span))}
            curve(dots,color,true,1.8.dp.toPx())
        }
    }
}

data class Datum(val x:Long,val value:Int,val label:String)
@Composable fun Chart(rows:List<Datum>, color:Color, start:Long, end:Long, unit:String, bars:Boolean=false, height:Int=150,
                      gap:Long=Long.MAX_VALUE, format:(Int)->String={ it.toString() }) {
    if(rows.isEmpty()){
        Box(Modifier.fillMaxWidth().height(86.dp).background(mutedBox.copy(alpha=.55f),RoundedCornerShape(15.dp)),
            contentAlignment=Alignment.Center){ Caption("此时段暂无记录") }
        return
    }
    val border=scheme.outlineVariant
    val range=(end-start).coerceAtLeast(1)
    var pick by remember(rows) { mutableIntStateOf(rows.lastIndex) }
    var scale by remember(rows) { mutableFloatStateOf(1f) }
    var origin by remember(rows) { mutableDoubleStateOf(0.0) }
    val selected=rows[pick]
    val lo=if(bars) 0 else rows.minOf {it.value}
    val hi=rows.maxOf {it.value}
    val span=max(hi-lo,1)
    fun fraction(t:Long)=(t-start).toDouble()/range
    val visible=rows.filter { fraction(it.x) in origin..(origin+1.0/scale) }
    Row(verticalAlignment=Alignment.CenterVertically){
        Caption(selected.label,Modifier.weight(1f))
        Text(format(selected.value)+" "+unit,fontWeight=FontWeight.Bold,color=color,fontSize=16.sp)
    }
    Canvas(Modifier.padding(vertical=10.dp).fillMaxWidth().height(height.dp)
        .pointerInput(rows,start,end){
            awaitEachGesture {
                val down=awaitFirstDown(requireUnconsumed=false)
                fun select(x:Float) {
                    val at=origin+x/size.width/scale
                    pick=rows.indices.minByOrNull { abs(fraction(rows[it].x)-at) } ?: 0
                }
                select(down.position.x)
                var pinch=false
                do {
                    val event=awaitPointerEvent()
                    val count=event.changes.count { it.pressed }
                    if(count>1 || pinch){
                        pinch=true
                        val zoom=event.calculateZoom()
                        val center=event.calculateCentroid(useCurrent=false)
                        if(center.isSpecified && zoom.isFinite()){
                            val old=scale
                            scale=(scale*zoom).coerceIn(1f,10f)
                            val ratio=center.x/size.width
                            origin=(origin+ratio/old-ratio/scale-event.calculatePan().x/size.width/scale).coerceIn(0.0,1.0-1.0/scale)
                            select(center.x)
                        }
                        event.changes.forEach {it.consume()}
                    } else if(count==1){
                        val c=event.changes.first()
                        val d=c.position-down.position
                        if(abs(d.y)>abs(d.x) && abs(d.y)>viewConfiguration.touchSlop) break
                        if(abs(d.x)>viewConfiguration.touchSlop){ c.consume();select(c.position.x) }
                    }
                }while(event.changes.any { it.pressed && (!it.isConsumed || pinch || it.position!=it.previousPosition) })
            }
        }){
        val w=size.width
        val h=size.height
        repeat(5) { val y=it*h/4;drawLine(border,Offset(0f,y),Offset(w,y),1.dp.toPx()) }
        fun pos(d:Datum):Offset {
            val x=((fraction(d.x)-origin)*scale).toFloat()
            val y=if(lo==hi && !bars).5f else .94f-.86f*(d.value-lo)/span
            return Offset(6f+(w-12)*x,h*y)
        }
        if(bars){
            val step=(w*scale/range.coerceAtLeast(1)*if(range>500)86400 else 1).coerceAtMost(w)
            val width=(step*.58f).coerceIn(1.3f,20.dp.toPx())
            for(d in visible){
                val p=pos(d)
                if(d.value>0) drawRoundRect(color.copy(alpha=if(selected==d)1f else .58f),
                    Offset((p.x-width/2).coerceIn(0f,w-width),p.y),Size(width,h-p.y),CornerRadius(width/3))
            }
        }else{
            var segment=mutableListOf<Offset>()
            for((i,d) in visible.withIndex()){
                if(i>0 && d.x-visible[i-1].x>gap){
                    curve(segment,color,true,2.dp.toPx());segment=mutableListOf()
                }
                segment.add(pos(d))
            }
            curve(segment,color,true,2.dp.toPx())
        }
        val mark=pos(selected)
        if(mark.x in 0f..w){
            drawLine(color.copy(alpha=.35f),Offset(mark.x,0f),Offset(mark.x,h),1.dp.toPx())
            drawCircle(Color.White,5.dp.toPx(),mark)
            drawCircle(color,3.2.dp.toPx(),mark)
        }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Caption(visible.firstOrNull()?.label ?: "")
        Caption(if(scale>1) "×%.1f".format(scale) else "滑动查看 · 双指缩放")
        Caption(visible.lastOrNull()?.label ?: "")
    }
}

@Composable fun HistoryChart(days:List<Day>,key:String,color:Color,unit:String,format:(Int)->String={ it.toString() }){
    val dateFmt=DateTimeFormatter.ofPattern(if(days.size>90)"yy/MM/dd" else "M/d")
    val rows=days.mapIndexedNotNull { i,d -> d.metrics[key]?.let { Datum(i.toLong(),it,d.date.format(dateFmt)) } }
    Chart(rows,color,0,(days.size-1).toLong(),unit,true,135,format=format)
}
@Composable fun PointChart(points:List<Point>,m:Metric,a:Long,b:Long) {
    val rows=if(m.total) {
        points.groupBy { (it.at-a)/3600 }.map { (hour,group)->
            val t=a+hour*3600
            Datum(t+1800,group.sumOf { it.value },time(t))
        }
    } else points.map { Datum(it.at,it.value,time(it.at)) }
    Chart(rows,tint(m.color),a,b,m.unit,bars=m.total,gap=45*60L,format={sampleValue(m.id,it)})
}

val phaseNames=listOf("未分期","浅睡","快速眼动","深睡","清醒","午睡")
val phaseColors=listOf(Color(0xFF96A2BC),Color(0xFF6B97FF),Color(0xFF58C7CE),Color(0xFF6553DB),Color(0xFFF68B69),Color(0xFF8D7CEA))

@Composable fun SleepChart(n:Night){
    val lanes=if(n.phases.all {it.kind==0}) listOf(0) else listOf(4,2,1,3,0,5).filter { k -> k in 1..4 || n.phases.any {it.kind==k} }
    val span=max(1L,n.end-n.start)
    val bg=mutedBox
    var pick by remember(n){mutableStateOf(n.phases.first())}
    Row(verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.width(61.dp)) { lanes.forEach { k->
            Box(Modifier.height(38.dp),contentAlignment=Alignment.CenterStart){ Text(phaseNames[k],color=soft,fontSize=12.sp) }
        }}
        Canvas(Modifier.weight(1f).height((38*lanes.size).dp).pointerInput(n){
            awaitEachGesture {
                var touch=awaitFirstDown(requireUnconsumed=false)
                val initial=touch.position
                while(touch.pressed){
                    val diff=touch.position-initial
                    if(abs(diff.y)>abs(diff.x) && abs(diff.y)>viewConfiguration.touchSlop) break
                    val instant=n.start+(touch.position.x/size.width*span).toLong()
                    n.phases.find { instant in it.start until it.end }?.let { pick=it }
                    if(abs(diff.x)>viewConfiguration.touchSlop)touch.consume()
                    touch=awaitPointerEvent().changes.first()
                    if(touch.isConsumed) break
                }
            }
        }){
            val h=size.height/lanes.size
            fun x(at:Long)=size.width*(at-n.start)/span
            lanes.indices.forEach { i->drawRoundRect(bg.copy(alpha=.65f),Offset(0f,i*h+2.dp.toPx()),Size(size.width,h-4.dp.toPx()),CornerRadius(7.dp.toPx())) }
            for(p in n.phases){
                val y=lanes.indexOf(p.kind)*h
                drawRoundRect(phaseColors[p.kind],Offset(x(p.start),y+5.dp.toPx()),Size(max(2f,x(p.end)-x(p.start)),h-10.dp.toPx()),CornerRadius(5.dp.toPx()))
            }
            val mark=(x(pick.start)+x(pick.end))/2
            drawLine(phaseColors[pick.kind],Offset(mark,0f),Offset(mark,size.height),1.1.dp.toPx())
        }
    }
    Row(Modifier.fillMaxWidth().padding(start=61.dp,top=4.dp),horizontalArrangement=Arrangement.SpaceBetween){
        Caption(time(n.start));Caption(time(n.end))
    }
    Caption("${time(pick.start)} – ${time(pick.end)}    ${phaseNames[pick.kind]} · ${duration(((pick.end-pick.start)/60).toInt())}",Modifier.padding(top=10.dp),tint(phaseColors[pick.kind]))
}
