package com.codezyu.band.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import com.codezyu.band.data.*
import com.codezyu.band.ble.BandError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class PhotoEdit(val photo:Bitmap,val layers:PhotoLayers)

@Composable internal fun FaceGallery(library:FaceLibrary,goal:Int?,enabled:Boolean,chooseFile:()->Unit,
                                    preview:(FaceTheme,FaceCover)->Unit){
    val catalog=library.catalog
    val photos=library.photos
    val scope=rememberCoroutineScope()
    var saved by remember { mutableStateOf<List<FaceTheme>>(emptyList()) }
    var online by remember { mutableStateOf<List<FaceTheme>>(emptyList()) }
    var browse by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var progress by remember { mutableStateOf("正在读取表盘…") }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    fun localFaces():List<FaceTheme>{
        val faces=catalog.local()
        return if(faces.any{it.supportsGoal}) faces.filterNot{it.fixedEdition} else faces
    }
    var link by remember { mutableStateOf<String?>(null) }
    var edit by remember { mutableStateOf<PhotoEdit?>(null) }
    val busy=progress.isNotEmpty()
    val available=enabled && !busy
    val all=if(browse==true)online else saved
    val theme=all.find { it.id==selected } ?: all.firstOrNull()
    val local=saved.find { it.id==theme?.id }
    val update=online.find { it.id==local?.id && it.differsFrom(local) }
    val list=rememberLazyListState()
    fun task(label:String,failure:String,action:suspend ()->Unit){
        if(progress.isNotBlank())return
        error=""
        status=""
        progress=label
        scope.launch {
            try { action() }
            catch(e:CancellationException){ throw e }
            catch(e:Exception){ error=if(e is BandError)e.message ?: failure else failure }
            finally { progress="" }
        }
    }
    fun checkUpdates(){
        task("正在检查更新…","暂时连不上 GitHub，已下载的表盘仍可使用。"){
            online=withContext(Dispatchers.IO){catalog.refresh()}
            val count=online.count { next->saved.any { it.id==next.id && it.differsFrom(next) } }
            status=when {
                count>0 -> "$count 款表盘可更新"
                saved.isEmpty() -> "可下载 ${online.size} 款表盘"
                else -> "已下载的目录表盘均为最新版"
            }
        }
    }
    LaunchedEffect(library){
        saved=withContext(Dispatchers.IO){localFaces()}
        online=withContext(Dispatchers.IO){catalog.cached()}
        if(browse==null) browse=saved.isEmpty()
        progress=""
        if(browse==true && online.isEmpty())checkUpdates()
    }
    LaunchedEffect(browse,theme?.id) {
        val index=all.indexOfFirst { it.id==theme?.id }
        if(index>=0 && list.layoutInfo.visibleItemsInfo.none { it.index==index })list.scrollToItem(index)
    }
    suspend fun show(face:FaceTheme){
        val cover=withContext(Dispatchers.IO){ library.openPreview(face.uri,face.title) }
        preview(face,cover)
    }
    fun download(source:FaceTheme?=null,address:String="",replaceFixed:Boolean=false){
        val linkImport=source==null && !replaceFixed
        task(if(linkImport)"正在下载链接中的表盘…" else "正在下载「${source?.title ?: "雪雾工厂"}」…",
             if(linkImport)"下载失败，请确认链接能直接下载完整的 .hwt 文件。" else "表盘未下载完成，请重试。"){
            val downloaded=withContext(Dispatchers.IO) {
                when{
                    replaceFixed -> catalog.refresh().first { it.id=="Frostworks" }.also(catalog::download)
                    source!=null -> source.also(catalog::download)
                    else -> catalog.importLink(address)
                }
            }
            saved=withContext(Dispatchers.IO){localFaces()}
            if(replaceFixed)online=withContext(Dispatchers.IO){catalog.cached()}
            selected=downloaded.id
            browse=false
            status="已保存到手机，可离线安装。"
            show(downloaded)
        }
    }
    fun changePhoto(action:()->Unit){
        task("正在保存背景…","背景保存失败，请重试。"){
            withContext(Dispatchers.IO){action()}
            revision++
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){ uri->
        if(uri!=null && local!=null) task("正在打开照片…","无法打开照片，请重新选择。"){
            edit=withContext(Dispatchers.IO){PhotoEdit(photos.readPhoto(uri),photos.layers(local))}
        }
    }
    CardBox(padding=14){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("表盘库",Modifier.weight(1f),fontSize=18.sp,fontWeight=FontWeight.Bold,color=ink)
            TextButton(::checkUpdates,enabled=!busy){
                Icon(Icons.Rounded.Refresh,null,Modifier.size(17.dp))
                Text(" 检查更新")
            }
        }
        Segments(listOf(false to "我的表盘",true to "在线表盘"),browse==true){next->
            if(!busy && next!=browse){
                browse=next
                status=""
                error=""
                if(next && online.isEmpty())checkUpdates()
            }
        }
        if(theme!=null){
            LazyRow(Modifier.fillMaxWidth().selectableGroup().padding(top=13.dp),state=list,
                horizontalArrangement=Arrangement.spacedBy(8.dp)){
                items(all,key={it.id}){face->
                    val cached=saved.firstOrNull { it.id==face.id }
                    val lights=goal.takeIf { cached?.supportsGoal==true }
                    val image by produceState<Bitmap?>(null,face,cached,revision,lights){
                        value=withContext(Dispatchers.IO){runCatching {
                            if(cached!=null && !face.differsFrom(cached)) {
                                val cover=library.openPreview(cached.uri,cached.title)
                                if(lights!=null)cover.lighting?.sample(lights,lights*4/5) ?: cover.image else cover.image
                            }
                            else catalog.thumbnail(face)?.let { BitmapFactory.decodeByteArray(it,0,it.size) }
                        }.getOrNull()}
                    }
                    val active=face.id==theme.id
                    val shape=RoundedCornerShape(16.dp)
                    Column(Modifier.width(96.dp).clip(shape)
                        .background(if(active)accent.copy(alpha=.08f) else Color.Transparent)
                        .border(1.5.dp,if(active)accent else Color.Transparent,shape)
                        .selectable(active,enabled=!busy,role=Role.RadioButton){
                            selected=face.id
                            error=""
                            status=""
                        }.padding(horizontal=6.dp,vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Box(Modifier.fillMaxWidth().aspectRatio(194f/368f).clip(RoundedCornerShape(17))
                            .background(mutedBox),contentAlignment=Alignment.Center){
                            val bitmap=image
                            if(bitmap!=null) Image(bitmap.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
                            else Icon(Icons.Rounded.WatchLater,null,tint=soft)
                        }
                        Text(face.title,Modifier.padding(top=7.dp),fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis,
                            fontWeight=if(active)FontWeight.Bold else FontWeight.Medium,color=if(active)accent else ink)
                        if(cached!=null && online.any { it.id==face.id && it.differsFrom(cached) })
                            Caption("可更新",color=accent)
                        else if(cached!=null && browse==true) Caption("已下载")
                    }
                }
            }
            val info=if(theme.supportsGoal && goal!=null) "目标 $goal 千卡 · 预览灯光阶段，安装后生效"
            else listOfNotNull(theme.version.takeIf { it.isNotBlank() }?.let { "v$it" },
                "${(theme.bytes+1023)/1024} KB",theme.about.takeIf { it.isNotBlank() }).joinToString(" · ")
            Caption(info,Modifier.padding(vertical=10.dp))
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                if(local?.fixedEdition==true){
                    Button({download(replaceFixed=true)},Modifier.weight(1f),enabled=available){Text("下载可调目标版")}
                }else if(local!=null){
                    if(local.editable && update==null) OutlinedButton({picker.launch(arrayOf("image/*"))},
                        Modifier.weight(1f),enabled=available){Text("更换背景")}
                    val open={task("正在打开表盘…","请重新下载这款表盘。"){show(local)}}
                    if(update!=null)OutlinedButton(open,Modifier.weight(1f),enabled=!busy){Text("预览旧版")}
                    else Button(open,Modifier.weight(1f),enabled=!busy){Text("预览表盘")}
                }
                if(local==null || update!=null)
                    Button({download(update ?: theme)},Modifier.weight(1f),enabled=available){
                        Text(if(update!=null)"更新到 ${update.version}" else "下载表盘")
                    }
            }
            if(local?.editable==true && remember(local,revision){photos.hasPhoto(local)})
                TextButton({changePhoto{photos.restore(local)}},Modifier.fillMaxWidth(),enabled=available){Text("恢复默认背景")}
        }else if(!busy && browse==false){
            Caption("还没有下载表盘。去「在线表盘」挑一款，或从链接下载。",Modifier.padding(vertical=14.dp))
        }
        if(busy){
            LinearProgressIndicator(Modifier.padding(top=12.dp).fillMaxWidth())
            Caption(progress,Modifier.padding(top=8.dp))
        }else if(error.isNotEmpty())Caption(error,Modifier.padding(top=10.dp),color=scheme.error)
        else if(status.isNotEmpty()) Caption(status,Modifier.padding(top=10.dp),color=accent)
        DividerLine()
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
            TextButton({link=""},enabled=available){Icon(Icons.Rounded.Link,null,Modifier.size(18.dp));Text(" 从链接下载")}
            TextButton(chooseFile,enabled=available){Icon(Icons.Rounded.FolderOpen,null,Modifier.size(18.dp));Text(" 本地文件")}
        }
    }
    link?.let { url->
        AlertDialog(onDismissRequest={link=null},title={Text("从链接下载表盘")},text={
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
                Caption("粘贴华为手环 8 的 .hwt 下载地址或 GitHub 文件链接，下载后可预览。")
                OutlinedTextField(url,{link=it},label={Text("HTTPS 链接")},modifier=Modifier.fillMaxWidth(),maxLines=4)
            }
        },confirmButton={TextButton({link=null;download(address=url.trim())},enabled=url.isNotBlank()){Text("下载")}},
            dismissButton={TextButton({link=null}){Text("取消")}})
    }
    if(local!=null) edit?.let { editing->
        CropDialog(editing,{edit=null}) { crop->
            edit=null
            changePhoto { photos.save(local,editing.photo,crop) }
        }
    }
}

@Composable private fun CropDialog(edit:PhotoEdit,close:()->Unit,save:(FaceCrop)->Unit){
    val photo=edit.photo
    var crop by remember(edit){mutableStateOf(FaceCrop())}
    Dialog(onDismissRequest=close){
        Surface(shape=corner,color=scheme.surface){
            Column(Modifier.padding(20.dp),horizontalAlignment=Alignment.CenterHorizontally){
                Text("调整背景",fontSize=20.sp,fontWeight=FontWeight.Bold,color=ink)
                Caption("拖动取景，双指或滑动下方滑块缩放。",Modifier.padding(vertical=12.dp))
                Box(Modifier.weight(1f,fill=false).heightIn(max=368.dp).aspectRatio(194f/368f,matchHeightConstraintsFirst=true)
                    .clip(RoundedCornerShape(17)).background(Color.Black)
                    .pointerInput(edit){
                        detectTransformGestures { _,pan,zoom,_->
                            val area=crop.area(photo)
                            crop=FaceCrop((crop.zoom*zoom).coerceIn(1f,4f),
                                (area.exactCenterX()-pan.x*area.width()/size.width)/photo.width,
                                (area.exactCenterY()-pan.y*area.height()/size.height)/photo.height)
                        }
                    }){
                    val image=remember(photo){photo.asImageBitmap()}
                    Canvas(Modifier.fillMaxSize()){
                        val area=crop.area(photo)
                        drawImage(image,srcOffset=IntOffset(area.left,area.top),srcSize=IntSize(area.width(),area.height()),
                            dstSize=IntSize(size.width.roundToInt(),size.height.roundToInt()))
                    }
                    for(layer in listOf(edit.layers.marks,edit.layers.sample))
                        Image(layer.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
                }
                Slider(crop.zoom,{crop=crop.copy(zoom=it)},valueRange=1f..4f)
                Caption("数字为示例。裁好的照片只保存在本机，确认安装后才传到手环。")
                Row(Modifier.fillMaxWidth().padding(top=10.dp),horizontalArrangement=Arrangement.End){
                    TextButton(close){Text("取消")}
                    Spacer(Modifier.width(8.dp))
                    Button({save(crop)}){Text("使用照片")}
                }
            }
        }
    }
}
