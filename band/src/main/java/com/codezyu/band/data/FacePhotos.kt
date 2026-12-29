// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import com.codezyu.band.ble.FacePackage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Coordinates are relative to the source photo, shared by the crop editor and the final bitmap. */
internal data class FaceCrop(val zoom:Float=1f,val x:Float=.5f,val y:Float=.5f) {
    fun area(photo:Bitmap):Rect {
        val ratio=194f/368
        val width=minOf(photo.width, (photo.height*ratio).roundToInt())/zoom
        val w=width.roundToInt().coerceAtLeast(1)
        val h=(width/ratio).roundToInt().coerceIn(1,photo.height)
        val left=(x*photo.width-w/2f).roundToInt().coerceIn(0,photo.width-w)
        val top=(y*photo.height-h/2f).roundToInt().coerceIn(0,photo.height-h)
        return Rect(left,top,left+w,top+h)
    }
}

internal data class PhotoLayers(val marks:Bitmap,val sample:Bitmap)

internal class FacePhotos(private val context:Context,private val catalog:FaceCatalog) {
    private val dir=File(context.noBackupFilesDir,"face-photos")
    private fun imageFile(face:FaceTheme)=AtomicFile(File(dir,"${face.id}.png"))
    fun hasPhoto(face:FaceTheme)=imageFile(face).baseFile.isFile
    fun restore(face:FaceTheme)=imageFile(face).delete()

    fun readPhoto(uri:Uri):Bitmap {
        val resolver=context.contentResolver
        if(Build.VERSION.SDK_INT>=28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver,uri)){ decoder,info,_->
                decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                val longest=maxOf(info.size.width,info.size.height)
                if(longest>2048)decoder.setTargetSampleSize((longest+2047)/2048)
            }
        }
        fun open()=requireNotNull(resolver.openInputStream(uri))
        val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        open().use {BitmapFactory.decodeStream(it,null,options)}
        options.inJustDecodeBounds=false
        options.inSampleSize=1
        while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize>2048) options.inSampleSize*=2
        val photo=requireNotNull(open().use {BitmapFactory.decodeStream(it,null,options)})
        val orientation=runCatching { open().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,1) } }.getOrDefault(1)
        val matrix=Matrix().apply {
            when(orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f,1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f,-1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f);postScale(-1f,1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(270f);postScale(-1f,1f) }
                else -> return photo
            }
        }
        return Bitmap.createBitmap(photo,0,0,photo.width,photo.height,matrix,true)
    }

    fun layers(face:FaceTheme):PhotoLayers {
        fun read(name:String)=catalog.extra(face,"$name.png").let { requireNotNull(BitmapFactory.decodeByteArray(it,0,it.size)) }
        return PhotoLayers(read("overlay"),read("sample"))
    }

    // Save only the selected crop. A queued installation needs neither the original URI nor gallery access.
    fun save(face:FaceTheme,photo:Bitmap,crop:FaceCrop) {
        require(face.editable)
        val target=Bitmap.createBitmap(506,960,Bitmap.Config.ARGB_8888)
        Canvas(target).drawBitmap(photo,crop.area(photo),Rect(0,0,506,960),Paint(Paint.FILTER_BITMAP_FLAG))
        dir.mkdirs()
        val file=imageFile(face)
        val stream=file.startWrite()
        try {
            check(target.compress(Bitmap.CompressFormat.PNG,100,stream))
            file.finishWrite(stream)
        } catch(e:Exception){
            file.failWrite(stream)
            throw e
        }
    }

    fun applyTo(face:FaceTheme,pack:FacePackage):FacePackage {
        if(!hasPhoto(face))return pack
        val options=BitmapFactory.Options().apply {inMutable=true}
        val photo=imageFile(face).openRead().use { requireNotNull(BitmapFactory.decodeStream(it,null,options)) }
        val layers=layers(face)
        val canvas=Canvas(photo)
        canvas.drawBitmap(layers.marks,0f,0f,null)
        val background=Bitmap.createScaledBitmap(photo,194,368,true)
        // Example numbers belong only on the phone cover and band selector. Live fields stay in the layout.
        canvas.drawBitmap(layers.sample,0f,0f,null)
        val thumb=Bitmap.createScaledBitmap(photo,126,238,true)
        val cover=ByteArrayOutputStream().apply {check(photo.compress(Bitmap.CompressFormat.JPEG,96,this))}.toByteArray()
        return pack.copy(data=replaceFaceImages(pack.data,thumb,background),cover=cover)
    }
}

// HWHD07 v2 stores little-endian pairs of RGB565 pixels. Escape a literal RLE marker too.
private fun Bitmap.resource565():ByteArray {
    val pixels=IntArray(width*height)
    getPixels(pixels,0,width,0,0,width,height)
    fun rgb(c:Int)=((c ushr 8) and 0xf800) or ((c ushr 5) and 0x07e0) or ((c ushr 3) and 31)
    fun pair(i:Int)=rgb(pixels[i]) or (rgb(pixels[i+1]) shl 16)
    val out=ByteBuffer.allocate(8+pixels.size*6).order(ByteOrder.LITTLE_ENDIAN)
    out.putShort(0x2345).putShort(0xf565.toShort()).putShort(width.toShort()).putShort(height.toShort())
    var i=0
    while(i<pixels.size){
        val value=pair(i)
        var end=i+2
        while(end<pixels.size && pair(end)==value)end+=2
        val count=(end-i)/2
        if(count>=4 || value==0x23456789) out.putInt(0x23456789).putInt(value).putInt(count)
        else repeat(count){out.putInt(value)}
        i=end
    }
    return out.array().copyOf(out.position())
}

/** Only for Band's own templates, whose first two image resources are the selector and background. */
internal fun replaceFaceImages(template:ByteArray,thumbnail:Bitmap,background:Bitmap):ByteArray {
    val src=ByteBuffer.wrap(template).order(ByteOrder.LITTLE_ENDIAN)
    val table=16+(src.getShort(2).toInt() and 0xffff)
    val data=table+src.getInt(4)
    val first=src.getInt(table)
    val tail=src.getInt(table+16)
    val small=thumbnail.resource565()
    val large=background.resource565()
    val delta=first+small.size+large.size-tail
    val output=ByteBuffer.allocate(template.size+delta).order(ByteOrder.LITTLE_ENDIAN)
    output.put(template,0,data+first).put(small).put(large)
    output.put(template,data+tail,template.size-data-tail)
    output.putInt(8,src.getInt(8)+delta)
    output.putInt(table+4,small.size)
    output.putInt(table+8,first+small.size)
    output.putInt(table+12,large.size)
    for(entry in table+16 until data step 8)output.putInt(entry,src.getInt(entry)+delta)
    return output.array()
}
