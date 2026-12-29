package com.codezyu.band.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Xml
import com.codezyu.band.ble.*
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class FaceCover(val title:String,val image:Bitmap?,val screen:String?=null,val version:String?=null)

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
    val b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    fun short()=b.short.toInt() and 0xffff
    if(short()!=2) return null
    val table=16+short()
    val length=b.int
    if(length<8*(indexInTable+1)) return null
    b.position(table+8*indexInTable)
    val start=table+length+b.int
    val end=start+b.int
    b.limit(end)
    b.position(start)
    if(short()!=0x2345) return null
    val format=short()
    val w=short()
    val h=short()
    if(w!=wantedWidth || h!=wantedHeight || format !in listOf(0xf565,0x8888)) return null
    val pixels=IntArray(w*h)
    var index=0
    fun rgb565(word:Int):Int {
        val red=(word shr 11) and 31
        val green=(word shr 5) and 63
        val blue=word and 31
        return android.graphics.Color.rgb(red*255/31,green*255/63,blue*255/31)
    }
    while(b.remaining()>=4){
        var word=b.int
        var count=1
        if(word==0x23456789) {
            word=b.int
            count=b.int
        }
        repeat(count){
            if(format==0x8888) pixels[index++]=word
            else {
                pixels[index++]=rgb565(word)
                pixels[index++]=rgb565(word ushr 16)
            }
        }
    }
    if(index!=pixels.size || pixels.all { (it and 0xffffff)==0 }) return null
    Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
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
        if(uri.scheme=="face" || uri.scheme=="asset"){
            val key=uri.schemeSpecificPart.removePrefix("Band-").removeSuffix(".hwt")
            val (theme,pack)=catalog.read(key)
            return when {
                theme.editable -> photos.applyTo(theme,pack)
                theme.supportsGoal && goal!=null -> goals.applyTo(pack,goal)
                else -> pack
            }
        }
        val input=app.contentResolver.openInputStream(uri) ?: throw BandError("无法读取表盘")
        return input.use(::readFacePackage)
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
