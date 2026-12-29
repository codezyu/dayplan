package com.codezyu.band.ui

import android.net.Uri
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.codezyu.band.Band
import com.codezyu.band.BandState
import com.codezyu.band.DeviceEdit
import com.codezyu.band.ble.Face
import com.codezyu.band.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class FaceDialog(val cover:FaceCover,val uri:Uri?=null,val installed:Face?=null,val theme:FaceTheme?=null)

@Composable private fun FaceImage(cover:FaceCover,width:Int){
    val shape=RoundedCornerShape(18)
    val image=cover.image
    val modifier=Modifier.width(width.dp).aspectRatio(194f/368f).clip(shape)
    if(image!=null) Image(image.asImageBitmap(),cover.title+" 表盘预览",modifier.background(androidx.compose.ui.graphics.Color.Black))
    else Box(modifier.background(mutedBox),contentAlignment=Alignment.Center){
        Icon(Icons.Rounded.WatchLater,"无预览图",tint=soft)
    }
}

@Composable fun FacesPage(band:Band,s:BandState){
    val library=band.faceLibrary
    val scope=rememberCoroutineScope()
    var detail by remember {mutableStateOf<FaceDialog?>(null)}
    var remove by remember {mutableStateOf<Face?>(null)}
    var fileError by remember {mutableStateOf("")}
    val choose=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null) scope.launch {
            fileError=""
            val result=withContext(Dispatchers.IO) {runCatching {
                val fallback=uri.lastPathSegment?.substringAfterLast('/')?.removeSuffix(".hwt") ?: "本地表盘"
                library.read(uri).preview(fallback)
            }}
            result.onSuccess { detail=FaceDialog(it,uri) }
                .onFailure { fileError="无法读取表盘，请选择华为手环 8 的 .hwt 文件。" }
        }
    }
    val supported=s.features.isEmpty() || s.has(0x27,1) || s.has(0x27,2)
    val ready=s.address!=null && supported && !s.edits.facesBusy && !s.verifying
    val notice=s.installNotice()
    if(notice!=null){
        val installation=s.installation
        FaceInstallCard(notice,ready,{band.enqueue(DeviceEdit.ReadFaces)},
            {band.enqueue(DeviceEdit.ChangeFace(it,false))},
            {if(installation!=null)band.dismissInstallation(installation)})
        if(notice.installed!=null && installation!=null) DisposableEffect(installation){
            onDispose {band.dismissInstallation(installation)}
        }
    }else Status(s,Page.FACES)
    // The result of a previous read is not the result of a later file transfer.
    if(s.needsControlAccess || s.verifying) ControlAccess(band,s)
    FaceGallery(library,!s.edits.facesBusy,{choose.launch(arrayOf("*/*"))}){theme,item->
        fileError=""
        detail=FaceDialog(item,theme.uri,theme=theme)
    }
    if(!supported) Caption("手环未提供表盘服务。")
    LaunchedEffect(s.address) {
        if(s.connected && ready && s.faces==null && !s.needsControlAccess)
            band.enqueue(DeviceEdit.ReadFaces)
    }
    if(s.address!=null && supported && notice?.detail==null && (!s.needsControlAccess || s.faces!=null)){
        OutlinedButton({band.enqueue(DeviceEdit.ReadFaces)},Modifier.fillMaxWidth(),enabled=ready){
            Text(if(s.faces==null)"从手环读取表盘" else "刷新已安装表盘")
        }
    }
    if(fileError.isNotEmpty()) Caption(fileError,color=scheme.error)
    s.faces?.let { list->
        Section("已安装表盘","${list.size} 个")
        CardBox(padding=0){
            if(list.isEmpty()) Caption("暂无表盘",Modifier.padding(16.dp))
            list.forEachIndexed { i,face->
                if(i>0) DividerLine()
                val item by produceState(FaceCover(face.title ?: face.name,null),face){
                    value=withContext(Dispatchers.IO){library.installed(face)}
                }
                val label=if(item.title!=face.name) item.title else if(face.factory) "预置表盘" else "本地表盘"
                Row(Modifier.fillMaxWidth().clickable { detail=FaceDialog(item.copy(title=label),installed=face) }
                    .padding(horizontal=14.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(11.dp)){
                    FaceImage(item,42)
                    Column(Modifier.weight(1f)){
                        Text(label,fontSize=16.sp,color=ink,fontWeight=FontWeight.SemiBold)
                        Caption("ID ${face.name} · ${face.version}")
                        Caption(if(item.image!=null)"点按放大" else "无预览图")
                    }
                    if(face.current) Caption("当前使用",color=accent) else {
                        TextButton({band.enqueue(DeviceEdit.ChangeFace(face,false))},enabled=ready){Text("使用")}
                        if(!face.factory)IconButton({remove=face},enabled=ready){
                            Icon(Icons.Rounded.DeleteOutline,"删除表盘",tint=scheme.error)
                        }
                    }
                }
            }
        }
    }
    remove?.let { face->Confirmation("删除表盘？",face.title ?: face.name,"删除",{ remove=null }){
        band.enqueue(DeviceEdit.ChangeFace(face,true))
    }}
    detail?.let { entry->
        val face=entry.installed
        val theme=entry.theme
        var goal by remember(entry){mutableStateOf<Int?>(null)}
        var loaded by remember(entry){mutableStateOf(theme?.supportsGoal!=true)}
        val compatible=entry.cover.screen==null || entry.cover.screen=="HWHD07"
        AlertDialog(onDismissRequest={detail=null},title={Text(entry.cover.title)},text={
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),horizontalAlignment=Alignment.CenterHorizontally,
                verticalArrangement=Arrangement.spacedBy(12.dp)){
                if(entry.cover.image!=null){
                    if(theme==null || theme.stages.isEmpty()) FaceImage(entry.cover,143)
                    else StagePreview(library,theme,entry.cover,goal)
                    if(theme?.supportsGoal==true) GoalEditor(library.goals,theme){goal=it;loaded=true}
                }else Caption(if(face==null)"这个文件没有可用的预览图。" else "手环未提供预览图。切换后可在手环上查看。")
                if(face!=null) Caption("ID ${face.name} · ${face.version}")
                else if(!compatible) Caption("这个表盘的屏幕规格与华为手环 8 不符。",color=scheme.error)
                else if(s.address==null) Caption("连接手环后可安装。")
            }
        },confirmButton={
            if(entry.uri!=null) TextButton({band.queueInstall(entry.uri,goal);detail=null},enabled=ready && compatible && loaded){Text("安装到手环")}
            else if(face!=null && !face.current) TextButton({band.enqueue(DeviceEdit.ChangeFace(face,false));detail=null},enabled=ready){Text("使用")}
        },dismissButton={TextButton({detail=null}){Text("关闭")}})
    }
}

@Composable private fun StagePreview(library:FaceLibrary,theme:FaceTheme,cover:FaceCover,goal:Int?){
    val images by produceState<List<Bitmap>>(emptyList(),library,theme) {
        value=withContext(Dispatchers.IO){ library.stageImages(theme) }
    }
    var stage by remember(theme){ mutableIntStateOf(theme.initialStage) }
    val image=images.getOrNull(stage) ?: cover.image
    val shown=remember(image,goal){ if(goal!=null && image!=null) library.goals.label(image,goal) else image }
    FaceImage(cover.copy(image=shown),143)
    Segments(theme.stages.mapIndexed { i,label -> i to label },stage){stage=it}
    theme.hints.getOrNull(stage)?.let { Caption(it) }
}

@Composable private fun GoalEditor(goals:FaceGoals,theme:FaceTheme,change:(Int?)->Unit){
    var profile by remember { mutableStateOf<Int?>(null) }
    var custom by remember { mutableStateOf<Int?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(theme){
        val (default,selected)=withContext(Dispatchers.IO) { goals.defaultGoal() to goals.customGoal(theme) }
        profile=default
        custom=selected
        change(selected ?: default)
    }
    val goal=custom ?: profile
    TextButton({editing=custom?.toString().orEmpty()}) {
        Text(goal?.let { "表盘目标 · $it 千卡" } ?: "设置表盘热量目标")
        Spacer(Modifier.width(6.dp))
        Icon(Icons.Rounded.Edit,null,Modifier.size(16.dp))
    }
    Caption("目标显示在热量数字上方。灯光按手环进度变化。")
    editing?.let { value->
        val valid=value.isEmpty() || value.toIntOrNull() in 1..9999
        AlertDialog(onDismissRequest={editing=null},title={Text("表盘热量目标")},text={
            OutlinedTextField(value,{ editing=it.filter(Char::isDigit) },singleLine=true,isError=!valid,
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),suffix={Text("千卡")},
                placeholder={Text(profile?.toString() ?: "选填")},
                supportingText={ Text(when {
                    !valid -> "请输入 1 到 9999"
                    profile!=null -> "留空沿用日序目标 $profile 千卡。"
                    else -> "留空隐藏目标。"
                }) })
        },confirmButton={TextButton({
            custom=value.toIntOrNull()
            goals.save(theme,custom)
            change(custom ?: profile)
            editing=null
        },enabled=valid){Text("保存")}},dismissButton={TextButton({editing=null}){Text("取消")}})
    }
}
