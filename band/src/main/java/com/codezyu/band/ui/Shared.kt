package com.codezyu.band.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

val Indigo=Color(0xFF5964E7)
val Mint=Color(0xFF148769)
val Sleep=Color(0xFF6454D7)
val scheme @Composable get() = MaterialTheme.colorScheme
val soft @Composable get() = scheme.onSurfaceVariant
val ink @Composable get() = scheme.onSurface
val accent @Composable get() = scheme.primary
val corner=RoundedCornerShape(23.dp)
val mutedBox @Composable get() = scheme.surfaceVariant
fun time(epoch:Long) = Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
fun duration(minutes:Int) = when {
    minutes >= 60 && minutes % 60 == 0 -> "${minutes/60} 小时"
    minutes >= 60 -> "${minutes/60} 小时 ${minutes%60} 分"
    else -> "$minutes 分钟"
}
fun clock(value:LocalTime) = value.format(DateTimeFormatter.ofPattern("HH:mm"))
fun dateLabel(day:LocalDate) = day.format(DateTimeFormatter.ofPattern(if(day.year==LocalDate.now().year) "M月d日 EEEE" else "yyyy年M月d日",Locale.CHINA))
fun syncLabel(t:Long):String {
    if(t<=0L) return "尚未同步"
    val date=Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault())
    val fmt=if(date.toLocalDate()==LocalDate.now()) "今天 HH:mm" else "M月d日 HH:mm"
    return date.format(DateTimeFormatter.ofPattern(fmt))
}

@Composable fun BandTheme(content:@Composable ()->Unit){
    val colors=if(isSystemInDarkTheme()) darkColorScheme(
        primary=Color(0xFFABB5FF),onPrimary=Color(0xFF172151),background=Color(0xFF0D1018),
        surface=Color(0xFF191D28),onSurface=Color(0xFFF3F5FE),onSurfaceVariant=Color(0xFFA6AEC1),
        surfaceVariant=Color(0xFF282F3F),outlineVariant=Color(0xFF2B3242))
    else lightColorScheme(primary=Color(0xFF4858CF),onPrimary=Color.White,background=Color(0xFFF2F4F8),
        surface=Color.White,onSurface=Color(0xFF151D31),onSurfaceVariant=Color(0xFF677186),
        surfaceVariant=Color(0xFFEDF0F7),outlineVariant=Color(0xFFE8ECF3))
    MaterialTheme(colorScheme=colors,content=content)
}

@Composable fun tint(color:Color) = if(isSystemInDarkTheme()) lerp(color,Color.White,.28f) else color

@Composable fun CardBox(mod:Modifier=Modifier, padding:Int=18, content:@Composable ColumnScope.()->Unit){
    Column(mod.fillMaxWidth().clip(corner).background(scheme.surface).padding(padding.dp),content=content)
}
@Composable fun Section(label:String, note:String=""){
    Row(Modifier.fillMaxWidth().padding(start=3.dp,top=7.dp,end=3.dp,bottom=1.dp),verticalAlignment=Alignment.CenterVertically){
        Text(label,fontWeight=FontWeight.Bold,fontSize=18.sp,color=ink,modifier=Modifier.weight(1f))
        if(note.isNotEmpty()) Caption(note)
    }
}
@Composable fun Caption(text:String,mod:Modifier=Modifier,color:Color=soft){
    Text(text,color=color,fontSize=13.sp,lineHeight=20.sp,modifier=mod)
}
@Composable fun Title(text:String,mod:Modifier=Modifier){
    Text(text,modifier=mod,color=ink,fontSize=27.sp,letterSpacing=(-0.7).sp,fontWeight=FontWeight.Bold)
}
@Composable fun Glyph(icon:ImageVector,color:Color=accent,size:Int=36){
    Box(Modifier.size(size.dp).background(color.copy(alpha=.1f),RoundedCornerShape((size*.33).dp)),contentAlignment=Alignment.Center){
        Icon(icon,null,Modifier.size((size*.59).dp),tint=color)
    }
}
@Composable fun LineItem(title:String, subtitle:String?=null, icon:ImageVector?=null, color:Color=accent,
                         enabled:Boolean=true,click:(()->Unit)?=null, tail:(@Composable ()->Unit)?=null){
    Row(Modifier.fillMaxWidth().then(if(click!=null)Modifier.clickable(enabled=enabled,onClick=click)else Modifier)
        .padding(horizontal=16.dp,vertical=14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        if(icon!=null) Glyph(icon,color,34)
        Column(Modifier.weight(1f)){
            Text(title,fontSize=16.sp,lineHeight=22.sp,color=if(enabled)ink else soft,fontWeight=FontWeight.Medium)
            if(!subtitle.isNullOrEmpty()) Caption(subtitle,Modifier.padding(top=2.dp))
        }
        if(tail!=null) tail() else if(click!=null) Icon(Icons.Rounded.ChevronRight,null,tint=soft.copy(alpha=.65f))
    }
}
@Composable fun DividerLine() { HorizontalDivider(Modifier.padding(horizontal=16.dp),color=scheme.outlineVariant,thickness=.7.dp) }

@Composable fun Primary(label:String, enabled:Boolean=true, icon:ImageVector?=null, onClick:()->Unit){
    Button(onClick,Modifier.fillMaxWidth().heightIn(min=50.dp),enabled=enabled,shape=RoundedCornerShape(16.dp)){
        if(icon!=null){Icon(icon,null,Modifier.size(19.dp));Spacer(Modifier.width(8.dp))}
        Text(label,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
    }
}
@Composable fun <T> Segments(options:List<Pair<T,String>>,selected:T,change:(T)->Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(mutedBox).padding(3.dp)){
        options.forEach { (key,label)->
            Box(Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                .background(if(key==selected)scheme.surface else Color.Transparent)
                .clickable { change(key) }.padding(vertical=9.dp),contentAlignment=Alignment.Center){
                Text(label,fontSize=13.sp,color=if(key==selected)accent else soft,
                    fontWeight=if(key==selected)FontWeight.Bold else FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable fun FaceIllustration(mod:Modifier,connected:Boolean) {
    // The face is a Band mark, not a fabricated health reading.
    Canvas(mod){
        val w=size.width;val h=size.height
        rotate(16f){
            fun capsule(ww:Float,hh:Float,c:Brush,dx:Float=0f){
                drawRoundRect(c,Offset((w-ww)/2+dx,(h-hh)/2),Size(ww,hh),CornerRadius(ww*.37f))
            }
            capsule(w*.39f,h*.99f,Brush.horizontalGradient(listOf(Color(0xFF434A68),Color(0xFF8990AE),Color(0xFF444866))))
            capsule(w*.56f,h*.68f,Brush.linearGradient(listOf(Color(0xFFB4BCD1),Color(0xFF48516F),Color(0xFF9FA9C7))))
            capsule(w*.51f,h*.65f,Brush.verticalGradient(listOf(Color(0xFF202742),Color(0xFF080D1B))))
            val colors=listOf(Color(0xFF7D8CFF),Color(0xFF48DFB7),Color(0xFFFF787F))
            colors.forEachIndexed { i,c->
                val r=w*(.178f-i*.045f)
                drawArc(c,-90f,if (connected) 305f-i*51f else 295f-i*55f,false,
                    Offset(w/2-r,h*.47f-r),Size(r*2,r*2),style=Stroke(w*.032f,cap=StrokeCap.Round))
            }
            drawLine(Color(0xFFB3BEFF),Offset(w*.43f,h*.655f),Offset(w*.57f,h*.655f),w*.028f,StrokeCap.Round)
        }
    }
}

data class Metric(val id:String,val name:String,val unit:String,val color:Color,val icon:ImageVector,
                  val hint:String,val total:Boolean=false)
// The database retains Band 8's per-minute cal. Daily metrics already contain kcal.
internal fun sampleValue(metric:String,value:Int):String =
    if(metric=="energy") java.math.BigDecimal.valueOf(value.toLong(),3).stripTrailingZeros().toPlainString()
    else value.toString()

val metrics=listOf(
    Metric("hr","心率","次/分",Color(0xFFE0445C),Icons.Rounded.Favorite,"显示同步到的心率记录，非实时测量。"),
    Metric("spo2","血氧","%",Color(0xFF2078DC),Icons.Rounded.WaterDrop,"仅显示手环实际记录的血氧值。"),
    Metric("rest","静息心率","次/分",Color(0xFFCF466F),Icons.Rounded.MonitorHeart,"采用手环上报的静息心率，不以夜间最低心率代替。"),
    Metric("stress","压力","",Color(0xFF9751D4),Icons.Rounded.SelfImprovement,"来自已完成校准的手环记录。"),
    Metric("hrv","夜间 HRV","毫秒",Color(0xFF4864D7),Icons.Rounded.GraphicEq,"仅在固件返回夜间平均 HRV 时显示。"),
    Metric("energy","消耗","千卡",Color(0xFFDE711D),Icons.Rounded.LocalFireDepartment,"按手环已同步的分时记录合计，1000 卡等于 1 千卡。",true),
    Metric("steps","步数","步",Mint,Icons.AutoMirrored.Rounded.DirectionsWalk,"按本地日期汇总活动页，合并设备报告的当日累计值。",true),
    Metric("distance","距离","米",Color(0xFF14838D),Icons.Rounded.Route,"采用手环记录的活动距离。",true)
)
