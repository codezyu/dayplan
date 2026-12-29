package com.codezyu.band.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import com.codezyu.band.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class Template(val cover:FaceCover,val custom:Boolean)
private data class PhotoEdit(val photo:Bitmap,val layers:PhotoLayers)

@Composable internal fun BuiltInGallery(library:FaceLibrary,enabled:Boolean,preview:(FaceCover,Uri)->Unit){
    var selected by rememberSaveable { mutableStateOf(BuiltInFace.FROSTWORKS) }
    var revision by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var edit by remember { mutableStateOf<PhotoEdit?>(null) }
    val scope=rememberCoroutineScope()
    val photos=library.photos
    val options by produceState<Map<BuiltInFace,Template>>(emptyMap(),library,revision){
        value=withContext(Dispatchers.IO) {
            BuiltInFace.entries.associateWith { face->
                Template(library.read(face.uri).preview(face.title),photos.hasPhoto(face))
            }
        }
        busy=false
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){ uri->
        if(uri!=null) scope.launch {
            error=""
            busy=true
            val image=withContext(Dispatchers.IO){runCatching { PhotoEdit(photos.readPhoto(uri),photos.layers(selected)) }}
            image.onSuccess { edit=it }.onFailure { error="无法打开照片，请重新选择。" }
            busy=false
        }
    }
    fun changePhoto(block:()->Unit){
        busy=true
        error=""
        scope.launch {
            val result=withContext(Dispatchers.IO){runCatching(block)}
            if(result.isSuccess) revision++ else {
                busy=false
                error="无法保存背景，请重新选择。"
            }
        }
    }
    Section("内置表盘","左右滑动 · ${BuiltInFace.entries.size} 款")
    CardBox(padding=12){
        if(options.isEmpty() || busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement=Arrangement.spacedBy(6.dp)){
            for(face in BuiltInFace.entries){
                val template=options[face] ?: continue
                val active=selected==face
                val shape=RoundedCornerShape(16.dp)
                Column(Modifier.width(94.dp).clip(shape)
                    .background(if(active)accent.copy(alpha=.09f) else Color.Transparent)
                    .border(1.5.dp,if(active)accent else Color.Transparent,shape)
                    .selectable(active,enabled=!busy,role=Role.RadioButton){
                        selected=face
                        error=""
                    }.padding(horizontal=5.dp,vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    template.cover.image?.let {
                        Image(it.asImageBitmap(),null,Modifier.widthIn(max=116.dp).fillMaxWidth()
                            .aspectRatio(194f/368f).clip(RoundedCornerShape(17)),contentScale=ContentScale.FillBounds)
                    }
                    Text(face.title,Modifier.padding(top=7.dp),fontSize=13.sp,
                        fontWeight=if(active)FontWeight.Bold else FontWeight.Medium,color=if(active)accent else ink)
                }
            }
        }
        val choice=options[selected]
        val feature=when(selected){
            BuiltInFace.FROSTWORKS -> "随当天热量进度点亮传送桥、厂房和塔顶。"
            BuiltInFace.GLOW_POOL -> "按手环时间切换，21 点全红，次日 7 点恢复。"
            else -> "消耗千卡 · 心率 · 手环电量 · 气温"
        }
        Caption(feature,Modifier.padding(start=4.dp,top=12.dp,bottom=8.dp))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            if(selected.editable) OutlinedButton({picker.launch(arrayOf("image/*"))},
                Modifier.weight(1f),enabled=enabled && !busy){ Text("更换背景") }
            Button({choice?.let {preview(it.cover,selected.uri)}},Modifier.weight(1f),enabled=choice!=null && !busy){
                Text("预览表盘")
            }
        }
        if(choice?.custom==true) TextButton({changePhoto{photos.restore(selected)}},
            Modifier.fillMaxWidth(),enabled=enabled && !busy){Text("恢复默认背景")}
        if(error.isNotBlank()) Caption(error,color=scheme.error)
    }
    edit?.let { editing->
        CropDialog(editing,{edit=null}) { crop->
            edit=null
            changePhoto { photos.save(selected,editing.photo,crop) }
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
