package com.codezyu.band.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Xml
import com.codezyu.band.ble.*
import org.xmlpull.v1.XmlPullParser
import java.io.File

internal data class FaceCover(val title:String,val image:Bitmap?,val screen:String?=null,val version:String?=null,
                              val lighting:FrostPreview?=null,val fixedEdition:Boolean=false)

private fun ByteArray.description():Map<String,String> {
    val xml=Xml.newPullParser()
    xml.setInput(inputStream(),null)
    val result=mutableMapOf<String,String>()
    while(xml.next()!=XmlPullParser.END_DOCUMENT){
        if(xml.eventType==XmlPullParser.START_TAG && xml.name in listOf("title-cn","title","screen","version")){
            val name=xml.name
            val value=xml.nextText().trim()
            if(value.isNotEmpty()) result[name]=value
        }
    }
    return result
}

// HWHD07 template resources 0 and 1 hold the selector thumbnail and live background.
internal fun faceResource(data:ByteArray,indexInTable:Int,wantedWidth:Int,wantedHeight:Int):Bitmap? = runCatching {
    val pixels=FaceBinary(data).pixels(indexInTable,wantedWidth,wantedHeight)
    if(pixels.all { (it and 0xffffff)==0 }) return null
    Bitmap.createBitmap(pixels,wantedWidth,wantedHeight,Bitmap.Config.ARGB_8888)
}.getOrNull()

internal fun embeddedThumbnail(data:ByteArray)=faceResource(data,0,126,238)

internal fun FacePackage.preview(fallback:String):FaceCover {
    val fields=runCatching { description?.description() }.getOrNull().orEmpty()
    val image=cover?.let { BitmapFactory.decodeByteArray(it,0,it.size) } ?: embeddedThumbnail(data)
    return FaceCover(fields["title-cn"] ?: fields["title"] ?: fallback,image,fields["screen"],fields["version"])
}

internal class FaceLibrary(private val app:Context,
                           val catalog:FaceCatalog=FaceCatalog(File(app.noBackupFilesDir,"watchfaces"))) {
    val photos=FacePhotos(app,catalog)
    val goals=FaceGoals(app)
    private val titles=app.getSharedPreferences("face-titles",Context.MODE_PRIVATE)
    private val folder=File(app.noBackupFilesDir,"face-covers")
    private fun key(face:Face)=Uri.encode(face.name+"_"+face.version)
    private fun path(face:Face)=File(folder,key(face)+".png")

    fun stageImages(face:FaceTheme):List<Bitmap> = face.stages.indices.map { i ->
        val bytes=catalog.extra(face,"$i.webp")
        checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
    }

    fun read(uri:Uri,goal:Int?=null):FacePackage {
        val source=if(uri.scheme=="face" || uri.scheme=="asset"){
            val key=uri.schemeSpecificPart.removePrefix("Band-").removeSuffix(".hwt")
            val (theme,pack)=catalog.read(key)
            if(theme.editable) photos.applyTo(theme,pack) else pack
        }else{
            val input=app.contentResolver.openInputStream(uri) ?: throw BandError("无法读取表盘")
            input.use(::readFacePackage)
        }
        return if(goal==null) source else goals.applyTo(source,goal)
    }

    fun openPreview(uri:Uri,fallback:String):FaceCover {
        val source=read(uri)
        val cover=source.preview(fallback)
        return when(source.data.faceDigest()){
            Frostworks.TEMPLATE -> cover.copy(lighting=FrostPreview(Frostworks(FaceBinary(source.data))))
            Frostworks.OLD_FIXED -> cover.copy(fixedEdition=true)
            else -> cover
        }
    }

    fun installed(face:Face):FaceCover {
        val file=path(face)
        val title=titles.getString(key(face),null) ?: face.title ?: face.name
        return FaceCover(title,if(file.exists()) BitmapFactory.decodeFile(file.path) else null)
    }

    fun save(face:Face,cover:FaceCover){
        titles.edit().putString(key(face),cover.title).apply()
        val image=cover.image ?: return
        folder.mkdirs()
        path(face).outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
    }
    fun remove(face:Face){
        titles.edit().remove(key(face)).apply()
        path(face).delete()
    }
}
