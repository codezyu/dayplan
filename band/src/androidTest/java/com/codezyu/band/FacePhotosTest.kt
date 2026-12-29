package com.codezyu.band

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.codezyu.band.data.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class FacePhotosTest {
    private val context=object:ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext){
        override fun getNoBackupFilesDir()=File(baseContext.cacheDir,"test-photo-template")
    }

    private class Bin(val bytes:ByteArray) {
        val header:ByteBuffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val table=16+(header.getShort(2).toInt() and 65535)
        val data=table+header.getInt(4)
        val count=header.getInt(4)/8
        init {
            assertEquals(2,header.getShort(0).toInt())
            assertEquals(bytes.size,data+header.getInt(8))
        }
        fun resource(i:Int):ByteArray {
            val start=data+header.getInt(table+i*8)
            val end=start+header.getInt(table+i*8+4)
            assertEquals(if(i+1==count)bytes.size else data+header.getInt(table+(i+1)*8),end)
            assertEquals(0x2345,header.getShort(start).toInt())
            return bytes.copyOfRange(start,end)
        }
    }

    @Test fun aTargetChangesOnlyTheLabelAndTheTwoPreviews(){
        val library=testLibrary(context)
        val face=fixtureThemes().single { it.supportsGoal }
        val original=library.read(face.uri)
        val customized=library.read(face.uri,375)
        val before=Bin(original.data)
        val after=Bin(customized.data)
        assertArrayEquals(original.data.copyOfRange(16,before.table),customized.data.copyOfRange(16,after.table))
        assertFalse(original.cover!!.contentEquals(customized.cover!!))
        assertFalse(before.resource(0).contentEquals(after.resource(0)))
        val a=faceResource(original.data,1,194,368)!!
        val b=faceResource(customized.data,1,194,368)!!
        assertFalse(a.sameAs(b))
        for(y in 0 until a.height)for(x in 0 until a.width)
            if(x !in 10..91 || y !in 307..323) assertEquals(a.getPixel(x,y),b.getPixel(x,y))
        for (i in 2 until before.count) assertArrayEquals(before.resource(i),after.resource(i))
        assertArrayEquals(original.data,library.read(face.uri).data)
        try {
            library.goals.save(face,375)
            assertEquals(375,FaceLibrary(context).goals.customGoal(face))
        } finally { library.goals.save(face,null) }
    }

    @Test fun photoChangesOnlyTheSelectedCoverThumbnailAndBackground(){
        val library=testLibrary(context)
        val photos=library.photos
        val source=Bitmap.createBitmap(900,600,Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.RED)
        Canvas(source).drawRect(450f,0f,900f,600f,Paint().apply {color=Color.GREEN})
        val templates=fixtureThemes().filter { it.editable }
        val frontierUri=fixtureThemes().first { it.id=="Frontier" }.uri
        val frontier=library.read(frontierUri)
        for(item in templates){
            photos.restore(item)
            val original=library.read(item.uri)
            val before=Bin(original.data)
            try {
                val crop=FaceCrop(zoom=2f,x=1f,y=.5f)
                assertEquals(source.width,crop.area(source).right)
                photos.save(item,source,crop)
                assertTrue(photos.hasPhoto(item))
                assertFalse(photos.hasPhoto(templates.first { it!=item }))
                val custom=FaceLibrary(context).read(item.uri)
                val after=Bin(custom.data)
                val preview=custom.preview("test")
                assertEquals(item.title,preview.title)
                assertEquals("HWHD07",preview.screen)
                assertTrue(Color.green(preview.image!!.getPixel(253,480))>245)
                assertTrue(Color.green(embeddedThumbnail(custom.data)!!.getPixel(63,119))>245)
                assertEquals(before.count,after.count)
                assertArrayEquals(original.data.copyOfRange(16,before.table),custom.data.copyOfRange(16,after.table))
                for(i in 0 until before.count) {
                    val a=before.resource(i)
                    val b=after.resource(i)
                    if(i<=1)assertFalse(a.contentEquals(b)) else assertArrayEquals(a,b)
                }
                assertArrayEquals(frontier.data,library.read(frontierUri).data)
            }finally{ photos.restore(item) }
            assertFalse(photos.hasPhoto(item))
            assertArrayEquals(original.data,library.read(item.uri).data)
        }
    }
}
