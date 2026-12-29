// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import com.codezyu.band.BandHost
import com.codezyu.band.ble.FacePackage
import java.io.ByteArrayOutputStream

/** Frostworks has an 82 × 17 label above the live calorie counter. Only change this label. */
internal class FaceGoals(private val app:Context) {
    private val prefs=app.getSharedPreferences("face-goals",Context.MODE_PRIVATE)
    fun defaultGoal()=(app.applicationContext as? BandHost)?.watchActivityGoal()
        ?.takeIf { it in 1..9999 }
    fun customGoal(face:FaceTheme)=prefs.getInt(face.id,0).takeIf { it>0 }
    fun save(face:FaceTheme,value:Int?) {
        prefs.edit().apply { if(value==null)remove(face.id) else putInt(face.id,value) }.apply()
    }

    fun label(source:Bitmap,goal:Int):Bitmap {
        val result=source.copy(Bitmap.Config.ARGB_8888,true)
        val canvas=Canvas(result)
        canvas.scale(source.width/194f,source.height/368f)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color=Color.rgb(11,14,19)
        canvas.drawRect(10f,307f,92f,324f,paint)
        paint.color=Color.rgb(255,219,25)
        paint.typeface=Typeface.DEFAULT_BOLD
        paint.textAlign=Paint.Align.CENTER
        paint.textSize=12f
        val text="目标 $goal KCAL"
        paint.textScaleX=minOf(1f,80f/paint.measureText(text))
        canvas.drawText(text,51f,320f,paint)
        return result
    }

    fun applyTo(pack:FacePackage,goal:Int):FacePackage {
        // The selector and phone cover have sample numbers. Never merge those into the live face.
        val background=label(requireNotNull(faceResource(pack.data,1,194,368)),goal)
        val thumb=label(requireNotNull(embeddedThumbnail(pack.data)),goal)
        val cover=pack.cover?.let { bytes->
            val sample=label(BitmapFactory.decodeByteArray(bytes,0,bytes.size),goal)
            ByteArrayOutputStream().apply { check(sample.compress(Bitmap.CompressFormat.JPEG,96,this)) }.toByteArray()
        }
        return pack.copy(data=replaceFaceImages(pack.data,thumb,background),cover=cover)
    }
}
