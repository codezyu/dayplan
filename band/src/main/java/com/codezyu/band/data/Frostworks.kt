// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band.data

import java.io.ByteArrayOutputStream

/** Build the lamp layers in the phone when installing the downloaded Frostworks template. */
internal class Frostworks(val original: FaceBinary) {
    companion object {
        // The positions and original resource IDs below belong to this artwork only.
        const val TEMPLATE = "273045a70d07bdb6124e23ebe23f9b62961f1447be51fb6a0db9060fb00cc5fd"
        const val OLD_FIXED = "5c0ddbe70fd28a7f968ad27be260eb4c2985f577f1e9c33f802a60d84c75726d"
        const val WIDTH = 194
        const val HEIGHT = 368
        private val positions = listOf(
            intArrayOf(12,264,182,37), intArrayOf(34,218,160,74), intArrayOf(57,169,137,115),
            intArrayOf(79,178,115,93), intArrayOf(0,126,194,123), intArrayOf(0,106,176,83),
            intArrayOf(0,91,158,55), intArrayOf(106,141,88,153), intArrayOf(0,145,94,124),
            intArrayOf(0,182,28,84), intArrayOf(0,78,149,7), intArrayOf(0,78,150,7),
            intArrayOf(0,78,151,7)
        )
    }

    val idle = original.pixels(1, WIDTH, HEIGHT).apply {
        // The old horizontal progress meter used the firmware's step-derived ratio.
        fill(0xff0b0e13.toInt(), 301 * WIDTH, 306 * WIDTH)
    }
    private val exposure = IntArray(idle.size)

    init {
        // Only original light pixels participate. Windows keep their shadows and snow.
        positions.forEachIndexed { i, (x,y,w,h) ->
            val src = original.pixels(12 + i, w, h)
            for (p in src.indices) {
                val color = src[p]
                if (color ushr 24 == 0) continue
                val px = x + p % w
                val py = y + p / w
                val bank = LampBank.entries.firstOrNull { it.contains(px, py) } ?: continue
                val index = py * WIDTH + px
                exposure[index] = strength(bank, px, py, idle[index], color)
            }
        }
        // The tip is the existing mast light. Preserve the mast between it and the windows.
        for (y in 76..88) for (x in 148..153) {
            val distance = (x - 150) * (x - 150) * 3 + (y - 81) * (y - 81)
            exposure[y * WIDTH + x] = (430 - distance * 9).coerceAtLeast(0)
        }
    }

    private fun channel(c: Int, bit: Int) = c ushr bit and 255

    private fun strength(bank: LampBank, x: Int, y: Int, base: Int, lamp: Int): Int {
        val strength = maxOf(
            channel(lamp,16) - channel(base,16),
            channel(lamp,8) - channel(base,8),
            channel(base,0) - channel(lamp,0)
        ).coerceIn(0, 160)
        val falloff = when (bank) {
            LampBank.TOWER -> {
                val distance = minOf(kotlin.math.abs(y-186), kotlin.math.abs(y-156), kotlin.math.abs(y-129))
                (11 - distance).coerceIn(0, 6)
            }
            LampBank.GATE -> {
                val center = if (y < 245) 115 else 113
                val vertical = minOf(kotlin.math.abs(y-236), kotlin.math.abs(y-250))
                (7 - kotlin.math.abs(x-center) - vertical / 2).coerceIn(0,6)
            }
            else -> 6
        }
        val edge = minOf(x - bank.x + 1, bank.x + bank.w - x)
        return strength * minOf(edge, 3) * falloff / 8
    }

    private fun illuminate(index: Int, percent: Int): Int {
        val base = idle[index]
        val intensity = exposure[index]
        if (intensity == 0) return base
        val tint = when {
            percent < 40 -> 0x00ceff
            percent < 68 -> 0xffb900
            percent < 100 -> 0xff5900
            else -> 0xff183d
        }
        val amount = minOf(intensity,255)
        fun mix(bit: Int): Int {
            val glow = (channel(tint,bit) + (intensity - 285).coerceAtLeast(0)).coerceAtMost(255)
            return (channel(base,bit) * (255 - amount) + glow * amount) / 255
        }
        return (0xff shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    private fun color(bank: LampBank, goal: Int, px: Int, py: Int, digit: Int, pass: LampPass, right: Boolean): Int {
        val index = py * WIDTH + px
        val k = bank.threshold(goal, py)
        return when (pass.paint(k, digit, right, (px + py) % 2 == 0)) {
            true -> {
                val minKcal = when (pass) {
                    LampPass.OUTER -> digit * if (right) 1000 else 100
                    LampPass.PAIR -> digit * 10
                    LampPass.INNER -> digit * if (right) 10 else 1
                    else -> k
                }
                illuminate(index, maxOf(k, minKcal) * 100 / goal)
            }
            false -> idle[index]
            null -> 0
        }
    }

    /** The phone, selector thumbnail and device all use the same picture decisions. */
    fun frame(goal: Int, value: Int): IntArray {
        val run = value.toString()
        val result = idle.copyOf()
        for (bank in LampBank.entries) for (pass in bank.passes(goal)) {
            val cell = if (pass.centered) run.length - pass.shift else -pass.shift
            val position = if (pass.centered) cell / 2 else cell
            if (cell < 0 || position !in run.indices) continue
            val digit = run[position].digitToInt()
            for (y in bank.y until bank.y + bank.h) for (x in bank.x until bank.x + bank.w) {
                val c = color(bank, goal, x, y, digit, pass, pass.centered && cell % 2 == 1)
                if (c != 0) result[y * WIDTH + x] = c
            }
        }
        return result
    }

    fun compile(goal: Int, thumbnail: ByteArray, background: ByteArray): ByteArray {
        val pictures = mutableListOf(thumbnail, background)
        fun copy(i: Int) = pictures.size.also { pictures += original.resource(i) }
        for (i in 2..11) copy(i) // Keep the clock's existing resource IDs.
        val blank = copy(26)
        val layers = mutableListOf<ByteArray>()
        fun layer(type: Int, body: Proto.() -> Unit) {
            layers += proto {
                uint(1, layers.size % 5)
                uint(2, type)
                block(type + 3, body)
            }
        }
        fun picture(w: Int, h: Int, opaque: Boolean, sample: (Int,Int) -> Int): Int {
            val pixels = IntArray(w*h) { sample(it % w, it / w) }
            val encoded = facePicture(w,h,pixels,opaque)
            val match = pictures.indexOfFirst { it.contentEquals(encoded) }
            if (match >= 0) return match
            pictures += encoded
            return pictures.lastIndex
        }
        for (bank in LampBank.entries) {
            bank.passes(goal).forEachIndexed { i, pass ->
                val width = if (pass.centered) bank.w * 2 else bank.w
                val digits = List(10) { d ->
                    picture(width, bank.h, i == 0) { dx,dy ->
                        val x = bank.x + dx % bank.w
                        val y = bank.y + dy
                        val c = color(bank,goal,x,y,d,pass,dx >= bank.w)
                        if (i == 0 && c == 0) idle[y * WIDTH + x] else c
                    }
                }
                layer(3) {
                    for (id in digits) image(1,id)
                    repeat(2) { image(2,blank) }
                    rect(3, bank.x + pass.shift * bank.w, bank.y + if (pass.centered) bank.h/2 else 0)
                    uint(4, if (pass.centered) 1 else 0)
                    uint(5,1)
                    block(6) {}
                }
            }
        }
        // Hide neighbouring digits behind the unmodified scenery.
        val banks = LampBank.entries.filter { it.passes(goal).isNotEmpty() }
        val mask = picture(WIDTH,225,false) { x,dy ->
            val y = 76 + dy
            if (banks.any { it.contains(x,y) }) 0 else idle[y*WIDTH+x]
        }
        layer(1) { image(1,mask); rect(2,0,76) }

        fun text(source: Int, x: Int, y: Int, w: Int, h: Int, font: Int, dark: Boolean = false) =
            layer(0) {
                rect(1,x,y,w,h)
                block(2) {
                    uint(1,if (dark) 13 else 251)
                    uint(2,if (dark) 19 else 252)
                    uint(3,if (dark) 23 else 255)
                    uint(4,255)
                }
                uint(3,font)
                uint(4,1)
                uint(5,source)
            }
        text(1,10,322,82,35,164)
        text(2,110,322,66,35,164)
        text(4,121,7,32,22,134,dark=true)
        layer(6) { image(1,copy(37)); rect(2,66,85,55,14); uint(3,163) }
        val alert = copy(38)
        val normal = copy(39)
        layer(2) {
            repeat(11) { image(1,if (it <= 2) alert else normal) }
            rect(2,15,83)
            uint(3,54)
        }
        text(9,15,80,34,23,134)

        val widgets = proto {
            block(1) {
                uint(1,3)
                uint(2,0)
                block(4) {}
                layers.chunked(5).forEachIndexed { i, batch ->
                    block(8) {
                        uint(1,i)
                        uint(2,0)
                        rect(5,0,0,WIDTH,HEIGHT)
                        batch.forEach { bytes(6,it) }
                    }
                }
            }
        }
        // Retain the original background/time groups and face titles verbatim.
        val layout = original.layout
        return original.build(layout.copyOfRange(0,250) + widgets + layout.takeLast(24).toByteArray(), pictures)
    }
}

// HWHD07 uses length-delimited messages and unsigned varints in its drawing table.
private class Proto : ByteArrayOutputStream() {
    private fun number(value: Int) {
        var v = value
        while (v >= 128) { write((v and 127) or 128); v = v ushr 7 }
        write(v)
    }
    fun uint(field: Int, value: Int) { number(field * 8); number(value) }
    fun bytes(field: Int, value: ByteArray) { number(field * 8 + 2); number(value.size); write(value) }
    fun image(field: Int, id: Int) = bytes(field, (id+1).toString().padStart(3,'0').encodeToByteArray())
    fun block(field: Int, body: Proto.() -> Unit) = bytes(field,proto(body))
    fun rect(field: Int, x: Int, y: Int, width: Int = 0, height: Int = 0) = block(field) {
        uint(1,x); uint(2,y)
        if (width != 0) { uint(3,width); uint(4,height) }
    }
}
private fun proto(body: Proto.() -> Unit) = Proto().apply(body).toByteArray()
