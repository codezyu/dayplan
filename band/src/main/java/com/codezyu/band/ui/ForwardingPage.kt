@file:Suppress("DEPRECATION")
package com.codezyu.band.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.codezyu.band.Band
import com.codezyu.band.alerts.BandListener
import com.codezyu.band.alerts.BandConnection
import com.codezyu.band.alerts.ConnectionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator

private data class Source(val name:String,val id:String)

private fun candidates(context:Context):List<Source> {
    val pm=context.packageManager
    val launcher=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val order=Collator.getInstance()
    return pm.queryIntentActivities(launcher,0)
        .filter { it.activityInfo.packageName!=context.packageName }
        .distinctBy { it.activityInfo.packageName }
        .map { Source(it.loadLabel(pm).toString(),it.activityInfo.packageName) }
        .sortedWith { a,b->order.compare(a.name,b.name) }
}

private fun permissionPage(ctx:Context) {
    if(Build.VERSION.SDK_INT>=30) {
        val component=ComponentName(ctx,BandListener::class.java)
        val details=Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,component.flattenToString())
        if(runCatching {ctx.startActivity(details)}.isSuccess) return
    }
    ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
}

@Composable fun ForwardingPage(band:Band) {
    val ctx=LocalContext.current
    val relay=band.connection
    val state by relay.state.collectAsStateWithLifecycle()
    val bandState by band.state.collectAsStateWithLifecycle()
    val options=state.options
    val apps by produceState<List<Source>?>(null,ctx){
        value=withContext(Dispatchers.IO){candidates(ctx.applicationContext)}
    }
    var search by remember {mutableStateOf("")}
    val matches=remember(apps,search) {
        apps.orEmpty().filter { it.name.contains(search,true) || it.id.contains(search,true) }
    }
    LazyColumn(Modifier.fillMaxWidth(),contentPadding=PaddingValues(bottom=24.dp)){
        item {
            Column(Modifier.padding(bottom=12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                CardBox(padding=0) {
                    LineItem("日序提醒", if(bandState.address==null)"配对后可用" else state.localStatus,
                        Icons.Rounded.Watch,tail={
                            Switch(state.localReminders,relay::setLocalReminders,enabled=bandState.address!=null)
                        })
                    if(state.localReminders) {
                        DividerLine()
                        LineItem("显示日序提醒正文",if(state.localBody)"显示行动短句" else "仅显示应用名",Icons.Rounded.Textsms,
                            tail={Switch(state.localBody,relay::setLocalBody)})
                    }
                }
                Caption("将日序的日程与行动短句直接发到手环，无需通知使用权。")
                Section("其他应用")
                ForwardingControls(relay,state,bandState.address!=null)
                Section("允许转发的应用","已选 ${options.packages.size} 个")
                OutlinedTextField(search,{search=it},Modifier.fillMaxWidth(),singleLine=true,
                    leadingIcon={Icon(Icons.Rounded.Search,null)},placeholder={Text("搜索应用")})
                if(apps==null) Caption("正在读取应用列表…")
                else if(matches.isEmpty()) Caption("没有匹配的应用")
            }
        }
        itemsIndexed(matches,key={_,item->item.id}){ i,item->
            val top=if(i==0)23.dp else 0.dp
            val bottom=if(i==matches.lastIndex)23.dp else 0.dp
            val shape=RoundedCornerShape(top,top,bottom,bottom)
            Column(Modifier.fillMaxWidth().clip(shape).background(scheme.surface)){
                if(i>0)DividerLine()
                val on=item.id in options.packages
                fun switch(){
                    val now=relay.state.value.options
                    val list=if(item.id in now.packages)now.packages-item.id else now.packages+item.id
                    relay.configure(now.copy(packages=list))
                }
                LineItem(item.name,item.id,click=::switch,tail={ Checkbox(on, {switch()}) })
            }
        }
        item {
            Caption("只转发所选应用的新通知。手机系统或应用已隐藏的内容可能无法显示。",Modifier.padding(top=12.dp))
        }
    }
}

@Composable private fun ForwardingControls(relay:BandConnection,state:ConnectionState,paired:Boolean) {
    val ctx=LocalContext.current
    val options=state.options
    CardBox(padding=0){
        LineItem("转发其他应用通知",if(paired)state.description else "请先连接华为手环 8",
            Icons.Rounded.NotificationsActive,tail={
                Switch(options.enabled,{ enabled->
                    relay.configure(options.copy(enabled=enabled))
                    if(enabled && !state.access) permissionPage(ctx)
                },enabled=paired || options.enabled)
            })
        DividerLine()
        LineItem("显示通知正文",if(options.showContent) "在手环上显示标题和正文" else "仅显示应用名和新通知提示",
            Icons.Rounded.Textsms,tail={
                Switch(options.showContent,{relay.configure(options.copy(showContent=it))})
            })
        if(options.enabled || state.access) {
            DividerLine()
            LineItem("系统通知使用权",if(state.access)"已授权，点按管理" else "尚未授权，点按前往系统设置",
                Icons.Rounded.Settings,click={permissionPage(ctx)})
        }
    }
    Caption("通知只经蓝牙发送，不保存、不上传。转发时需要保持连接，关闭转发后按「同步方式」中的设置连接。")
    if(options.enabled && !state.access) Caption("请在系统设置中允许「日序 · 其他应用转发到手环」读取通知。",color=accent)
}
