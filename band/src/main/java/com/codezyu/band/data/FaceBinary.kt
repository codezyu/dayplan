// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band.data

import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val RUN = 0x23456789
private const val RGB565 = 0xf565
private const val ARGB = 0x8888

/** HWHD07 v2. Pictures are zero-based here, one-based in layout references. */
internal class FaceBinary(private val bytes: ByteArray) {
    private val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val table = 16 + (header.getShort(2).toInt() and 0xffff)
    val count = header.getInt(4) / 8
    private val data = table + header.getInt(4)
    val layout get() = bytes.copyOfRange(16, table)
    private fun offset(i: Int) = data + header.getInt(table + i * 8)
    private fun size(i: Int) = header.getInt(table + i * 8 + 4)

    init { require(header.getShort(0).toInt() == 2) }

    fun resource(i: Int): ByteArray = bytes.copyOfRange(offset(i), offset(i) + size(i))

    fun pixels(i: Int, width: Int, height: Int): IntArray {
        require(i in 0 until count)
        val src = ByteBuffer.wrap(bytes, offset(i), size(i)).order(ByteOrder.LITTLE_ENDIAN)
        fun short() = src.short.toInt() and 0xffff
        require(short() == 0x2345)
        val format = short()
        require((format == RGB565 || format == ARGB) && short() == width && short() == height)
        val pixels = IntArray(width * height)
        var at = 0
        fun color(v: Int): Int {
            val red = (v ushr 11 and 31) * 255 / 31
            val green = (v ushr 5 and 63) * 255 / 63
            val blue = (v and 31) * 255 / 31
            return (0xff shl 24) or (red shl 16) or (green shl 8) or blue
        }
        while (src.remaining() >= 4) {
            var word = src.int
            var length = 1
            if (word == RUN) {
                word = src.int
                length = src.int
            }
            repeat(length) {
                if (format == ARGB) pixels[at++] = word
                else {
                    pixels[at++] = color(word)
                    pixels[at++] = color(word ushr 16)
                }
            }
        }
        require(at == pixels.size)
        return pixels
    }

    fun build(layout: ByteArray, pictures: List<ByteArray>): ByteArray {
        val preamble = offset(0) - data
        val length = preamble + pictures.sumOf { it.size }
        val index = 16 + layout.size
        val start = index + pictures.size * 8
        val out = ByteBuffer.allocate(start + length).order(ByteOrder.LITTLE_ENDIAN)
        out.putShort(2).putShort(layout.size.toShort()).putInt(pictures.size * 8)
            .putInt(length).putInt(header.getInt(12)).put(layout)
        out.position(start)
        out.put(bytes, data, preamble)
        pictures.forEachIndexed { i, picture ->
            out.putInt(index + i * 8, out.position() - start)
            out.putInt(index + i * 8 + 4, picture.size)
            out.put(picture)
        }
        return out.array()
    }
}

/** RLE operates on 32-bit words, including pairs of RGB565 pixels. */
internal fun facePicture(width: Int, height: Int, pixels: IntArray, opaque: Boolean): ByteArray {
    val step = if (opaque) 2 else 1
    fun rgb(c: Int) = ((c ushr 8) and 0xf800) or ((c ushr 5) and 0x07e0) or ((c ushr 3) and 31)
    fun word(i: Int) = if (opaque) rgb(pixels[i]) or (rgb(pixels[i + 1]) shl 16) else pixels[i]
    val out = ByteBuffer.allocate(8 + pixels.size / step * 12).order(ByteOrder.LITTLE_ENDIAN)
    out.putShort(0x2345).putShort((if (opaque) RGB565 else ARGB).toShort())
        .putShort(width.toShort()).putShort(height.toShort())
    var start = 0
    while (start < pixels.size) {
        val value = word(start)
        var end = start + step
        while (end < pixels.size && word(end) == value) end += step
        val length = (end - start) / step
        if (length >= 4 || value == RUN) out.putInt(RUN).putInt(value).putInt(length)
        else repeat(length) { out.putInt(value) }
        start = end
    }
    return out.array().copyOf(out.position())
}
