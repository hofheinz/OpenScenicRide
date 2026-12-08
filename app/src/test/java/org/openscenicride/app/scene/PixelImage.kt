// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.scene

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A plain ARGB image for previews in JVM tests (Android's unit-test classpath has no
 * java.awt): fills triangles, writes PNG, and reads 8-bit RGB/RGBA PNGs such as terrain tiles.
 */
class PixelImage(val width: Int, val height: Int, val argb: IntArray = IntArray(width * height)) {

    /** Fills a triangle by pixel centres, opaque, in one colour (as a flat-coloured drawVertices). */
    fun fillTriangle(x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, color: Int) {
        if (!(x0.isFinite() && y0.isFinite() && x1.isFinite() && y1.isFinite() && x2.isFinite() && y2.isFinite())) return
        val top = max(0, ceil(min(y0, min(y1, y2)) - 0.5f).toInt())
        val bottom = min(height - 1, floor(max(y0, max(y1, y2)) - 0.5f).toInt())
        val c = color or 0xff000000.toInt()
        val xs = FloatArray(3); val ys = FloatArray(3)
        xs[0] = x0; xs[1] = x1; xs[2] = x2; ys[0] = y0; ys[1] = y1; ys[2] = y2
        for (y in top..bottom) {
            val sy = y + 0.5f
            var lo = Float.POSITIVE_INFINITY; var hi = Float.NEGATIVE_INFINITY
            for (k in 0 until 3) {
                val ax = xs[k]; val ay = ys[k]; val bx = xs[(k + 1) % 3]; val by = ys[(k + 1) % 3]
                if ((ay <= sy && by > sy) || (by <= sy && ay > sy)) {
                    val x = ax + (sy - ay) / (by - ay) * (bx - ax)
                    lo = min(lo, x); hi = max(hi, x)
                }
            }
            if (lo > hi) continue
            val from = max(0, ceil(lo - 0.5f).toInt()); val to = min(width - 1, floor(hi - 0.5f).toInt())
            for (x in from..to) argb[y * width + x] = c
        }
    }

    fun toPng(): ByteArray {
        val raw = ByteArrayOutputStream()
        for (y in 0 until height) {
            raw.write(0)
            for (x in 0 until width) {
                val p = argb[y * width + x]
                raw.write(p shr 16 and 0xff); raw.write(p shr 8 and 0xff); raw.write(p and 0xff)
            }
        }
        val deflater = Deflater(6).apply { setInput(raw.toByteArray()); finish() }
        val z = ByteArrayOutputStream(); val buf = ByteArray(65536)
        while (!deflater.finished()) z.write(buf, 0, deflater.deflate(buf))
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        fun chunk(type: String, data: ByteArray) {
            val d = DataOutputStream(out)
            d.writeInt(data.size)
            val td = type.toByteArray() + data
            d.write(td)
            d.writeInt(CRC32().apply { update(td) }.value.toInt())
        }
        val ihdr = ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(width); writeInt(height); write(byteArrayOf(8, 2, 0, 0, 0)) } }
        chunk("IHDR", ihdr.toByteArray()); chunk("IDAT", z.toByteArray()); chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    companion object {
        /** Reads a non-interlaced 8-bit RGB or RGBA PNG. */
        fun readPng(bytes: ByteArray): PixelImage {
            var pos = 8
            fun int(at: Int) = (bytes[at].toInt() and 0xff shl 24) or (bytes[at + 1].toInt() and 0xff shl 16) or
                (bytes[at + 2].toInt() and 0xff shl 8) or (bytes[at + 3].toInt() and 0xff)
            var w = 0; var h = 0; var channels = 3
            val idat = ByteArrayOutputStream()
            while (pos < bytes.size) {
                val len = int(pos); val type = String(bytes, pos + 4, 4)
                when (type) {
                    "IHDR" -> {
                        w = int(pos + 8); h = int(pos + 12)
                        require(bytes[pos + 16].toInt() == 8 && bytes[pos + 20].toInt() == 0) { "only 8-bit, non-interlaced PNG" }
                        channels = when (bytes[pos + 17].toInt()) { 2 -> 3; 6 -> 4; else -> error("only RGB/RGBA PNG") }
                    }
                    "IDAT" -> idat.write(bytes, pos + 8, len)
                }
                pos += 12 + len
            }
            val inflater = Inflater().apply { setInput(idat.toByteArray()) }
            val stride = w * channels
            val data = ByteArray((stride + 1) * h)
            var n = 0
            while (n < data.size && !inflater.finished()) n += inflater.inflate(data, n, data.size - n)
            val cur = ByteArray(stride); val prev = ByteArray(stride)
            val img = PixelImage(w, h)
            for (y in 0 until h) {
                val f = data[y * (stride + 1)].toInt()
                for (i in 0 until stride) {
                    val x = data[y * (stride + 1) + 1 + i].toInt() and 0xff
                    val a = if (i >= channels) cur[i - channels].toInt() and 0xff else 0
                    val b = prev[i].toInt() and 0xff
                    val c = if (i >= channels) prev[i - channels].toInt() and 0xff else 0
                    cur[i] = (when (f) {
                        0 -> x; 1 -> x + a; 2 -> x + b; 3 -> x + (a + b) / 2
                        4 -> { val p = a + b - c; val pa = Math.abs(p - a); val pb = Math.abs(p - b); val pc = Math.abs(p - c)
                            x + if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c }
                        else -> error("bad PNG filter $f")
                    } and 0xff).toByte()
                }
                for (x in 0 until w) {
                    val o = x * channels
                    img.argb[y * w + x] = (0xff shl 24) or (cur[o].toInt() and 0xff shl 16) or (cur[o + 1].toInt() and 0xff shl 8) or (cur[o + 2].toInt() and 0xff)
                }
                cur.copyInto(prev)
            }
            return img
        }
    }
}
