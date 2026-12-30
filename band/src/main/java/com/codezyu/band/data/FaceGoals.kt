// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import com.codezyu.band.BandHost
import com.codezyu.band.ble.BandError
import com.codezyu.band.ble.FacePackage
import java.io.ByteArrayOutputStream

internal data class FaceGoal(val profile: Int?, val custom: Int?) {
    val effective get() = custom ?: profile
}

/** The original catalogue key also covers the same HWT opened locally or by link. */
internal class FaceGoals(private val app: Context) {
    private val prefs = app.getSharedPreferences("face-goals", Context.MODE_PRIVATE)
    fun defaultGoal() = (app.applicationContext as? BandHost)?.watchActivityGoal()?.takeIf { it in 1..9999 }
    fun customGoal() = prefs.getInt("Frostworks", 0).takeIf { it > 0 }
    fun selection() = FaceGoal(defaultGoal(),customGoal())
    fun save(value: Int?) {
        prefs.edit().apply {
            if (value == null) remove("Frostworks") else putInt("Frostworks", value)
        }.apply()
    }

    fun applyTo(pack: FacePackage, goal: Int): FacePackage {
        if (pack.data.faceDigest() != Frostworks.TEMPLATE) throw BandError("请重新打开「雪雾工厂」并确认目标")
        return FrostPreview(Frostworks(FaceBinary(pack.data))).install(pack, goal)
    }
}

internal class FrostPreview(private val face: Frostworks) {
    private fun label(bitmap: Bitmap, goal: Int) {
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(11,14,19)
        canvas.drawRect(10f,307f,92f,324f,paint)
        paint.color = Color.rgb(255,219,25)
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 12f
        val text = "目标 $goal KCAL"
        paint.textScaleX = minOf(1f,80f/paint.measureText(text))
        canvas.drawText(text,51f,320f,paint)
    }

    private fun background(pixels: IntArray, goal: Int): Bitmap {
        val image = Bitmap.createBitmap(194,368,Bitmap.Config.ARGB_8888)
        image.setPixels(pixels,0,194,0,0,194,368)
        label(image,goal)
        return image
    }

    // Sample readings are painted only on the preview, never on the live background.
    fun sample(goal: Int, kcal: Int): Bitmap {
        val image = background(face.frame(goal,kcal),goal)
        val canvas = Canvas(image)
        fun picture(id: Int, x: Int, y: Int, w: Int, h: Int) {
            val pixels = face.original.pixels(id,w,h)
            canvas.drawBitmap(Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888),x.toFloat(),y.toFloat(),null)
        }
        picture(3,15,31,34,42)
        picture(5,53,31,34,42)
        picture(4,107,31,34,42)
        picture(10,145,31,34,42)
        canvas.save()
        canvas.clipRect(66,85,111,99)
        picture(37,66,85,55,14)
        canvas.restore()
        picture(39,15,83,107,18)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            textSize = 18f
            color = Color.rgb(13,19,23)
        }
        canvas.drawText("18",137f,25f,paint)
        paint.color = Color.WHITE
        canvas.drawText("82",32f,97f,paint)
        paint.textSize = 29f
        canvas.drawText(kcal.toString(),51f,350f,paint)
        canvas.drawText("76",143f,350f,paint)
        return image
    }

    fun install(pack: FacePackage, goal: Int): FacePackage {
        val live = background(face.idle,goal)
        val example = sample(goal,goal * 4 / 5)
        val thumb = Bitmap.createScaledBitmap(example,126,238,true)
        val cover = ByteArrayOutputStream().apply {
            val large = Bitmap.createScaledBitmap(example,506,960,true)
            check(large.compress(Bitmap.CompressFormat.JPEG,96,this))
        }.toByteArray()
        val data = face.compile(goal,thumb.resource565(),live.resource565())
        return pack.copy(data=data,cover=cover)
    }
}
