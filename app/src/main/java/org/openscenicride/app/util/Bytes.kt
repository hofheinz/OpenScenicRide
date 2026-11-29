// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.util

/** "f0 ac 9c" style hex dump, used throughout the debug log. */
fun ByteArray.toHex(): String = joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }

/** Builds a byte array from int literals so protocol tables can be written as 0xf0, 0xad, … */
fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

/** Little-endian reader for Bluetooth SIG characteristics. Every getter returns null when the data runs out. */
class ByteReader(private val data: ByteArray, private var pos: Int = 0) {
    val remaining: Int get() = data.size - pos

    fun u8(): Int? {
        if (remaining < 1) return null
        return data[pos++].toInt() and 0xFF
    }

    fun u16(): Int? {
        if (remaining < 2) return null
        val v = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
        pos += 2
        return v
    }

    fun s16(): Int? = u16()?.let { if (it >= 0x8000) it - 0x10000 else it }

    fun u24(): Int? {
        if (remaining < 3) return null
        val v = (data[pos].toInt() and 0xFF) or
            ((data[pos + 1].toInt() and 0xFF) shl 8) or
            ((data[pos + 2].toInt() and 0xFF) shl 16)
        pos += 3
        return v
    }

    fun u32(): Long? {
        if (remaining < 4) return null
        var v = 0L
        for (i in 0 until 4) v = v or ((data[pos + i].toLong() and 0xFF) shl (8 * i))
        pos += 4
        return v
    }
}
