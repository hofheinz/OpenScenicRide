// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.scene

import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream

/**
 * A Mapbox Vector Tile (protobuf, version 2), as OpenFreeMap serves them: layers of features,
 * each with tags and a geometry in tile coordinates (0..[Layer.extent], y down). Only what the
 * landscape needs is decoded; unknown fields are skipped. Gzip-compressed input is unpacked.
 */
class VectorTile(val layers: List<Layer>) {

    class Layer(val name: String, val extent: Int, val features: List<Feature>)

    /**
     * A feature: [type] 1 point, 2 line, 3 polygon; [tags] by key; [geometry] as parts, each a
     * flat array x0, y0, x1, y1, … in tile coordinates (for polygons: rings, holes included;
     * fill them even-odd).
     */
    class Feature(val type: Int, val tags: Map<String, Any>, val geometry: List<IntArray>) {
        fun string(key: String): String? = tags[key] as? String
        fun number(key: String): Double? = (tags[key] as? Number)?.toDouble()
    }

    fun layer(name: String): Layer? = layers.firstOrNull { it.name == name }

    companion object {
        const val POINT = 1
        const val LINE = 2
        const val POLYGON = 3

        fun decode(raw: ByteArray, wanted: Set<String>? = null): VectorTile {
            val bytes = if (raw.size >= 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
                GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
            } else raw
            val r = Reader(bytes, 0, bytes.size)
            val layers = ArrayList<Layer>()
            while (r.more()) {
                val key = r.varint().toInt()
                if (key == (3 shl 3 or 2)) {
                    val len = r.varint().toInt()
                    decodeLayer(Reader(bytes, r.pos, r.pos + len), wanted)?.let(layers::add)
                    r.pos += len
                } else r.skip(key and 7)
            }
            return VectorTile(layers)
        }

        private fun decodeLayer(r: Reader, wanted: Set<String>?): Layer? {
            var name = ""
            var extent = 4096
            val keys = ArrayList<String>()
            val values = ArrayList<Any>()
            val featureSpans = ArrayList<IntArray>()
            while (r.more()) {
                val key = r.varint().toInt()
                when (key) {
                    1 shl 3 or 2 -> name = r.string()
                    2 shl 3 or 2 -> { val len = r.varint().toInt(); featureSpans.add(intArrayOf(r.pos, r.pos + len)); r.pos += len }
                    3 shl 3 or 2 -> keys.add(r.string())
                    4 shl 3 or 2 -> { val len = r.varint().toInt(); values.add(decodeValue(Reader(r.buf, r.pos, r.pos + len))); r.pos += len }
                    5 shl 3 -> extent = r.varint().toInt()
                    else -> r.skip(key and 7)
                }
            }
            if (wanted != null && name !in wanted) return null
            val features = featureSpans.map { (from, to) -> decodeFeature(Reader(r.buf, from, to), keys, values) }
            return Layer(name, extent, features)
        }

        private fun decodeValue(r: Reader): Any {
            var v: Any = ""
            while (r.more()) {
                val key = r.varint().toInt()
                v = when (key) {
                    1 shl 3 or 2 -> r.string()
                    2 shl 3 or 5 -> java.lang.Float.intBitsToFloat(r.fixed32())
                    3 shl 3 or 1 -> java.lang.Double.longBitsToDouble(r.fixed64())
                    4 shl 3 -> r.varint()
                    5 shl 3 -> r.varint()
                    6 shl 3 -> r.varint().let { (it ushr 1) xor -(it and 1) }
                    7 shl 3 -> r.varint() != 0L
                    else -> { r.skip(key and 7); v }
                }
            }
            return v
        }

        private fun decodeFeature(r: Reader, keys: List<String>, values: List<Any>): Feature {
            var type = 0
            val tags = HashMap<String, Any>()
            var geometry: List<IntArray> = emptyList()
            while (r.more()) {
                val key = r.varint().toInt()
                when (key) {
                    2 shl 3 or 2 -> {
                        val len = r.varint().toInt(); val end = r.pos + len
                        while (r.pos < end) {
                            val k = r.varint().toInt(); val v = r.varint().toInt()
                            if (k < keys.size && v < values.size) tags[keys[k]] = values[v]
                        }
                    }
                    3 shl 3 -> type = r.varint().toInt()
                    4 shl 3 or 2 -> {
                        val len = r.varint().toInt(); val end = r.pos + len
                        val ints = ArrayList<Int>()
                        while (r.pos < end) ints.add(r.varint().toInt())
                        geometry = decodeGeometry(ints)
                    }
                    else -> r.skip(key and 7)
                }
            }
            return Feature(type, tags, geometry)
        }

        /** MoveTo / LineTo / ClosePath commands with zigzag deltas into parts of absolute points. */
        internal fun decodeGeometry(cmds: List<Int>): List<IntArray> {
            val parts = ArrayList<IntArray>()
            var cur = IntArrayList()
            var x = 0; var y = 0
            var i = 0
            while (i < cmds.size) {
                val c = cmds[i++]
                val id = c and 7
                val count = c ushr 3
                when (id) {
                    1, 2 -> {
                        repeat(count) {
                            if (i + 1 >= cmds.size) return parts // truncated geometry
                            x += zigzag(cmds[i]); y += zigzag(cmds[i + 1]); i += 2
                            if (id == 1) { if (cur.size > 0) parts.add(cur.toArray()); cur = IntArrayList() }
                            cur.add(x); cur.add(y)
                        }
                    }
                    7 -> if (cur.size >= 2) { cur.add(cur[0]); cur.add(cur[1]) }
                    else -> return parts
                }
            }
            if (cur.size > 0) parts.add(cur.toArray())
            return parts
        }

        private fun zigzag(n: Int): Int = (n ushr 1) xor -(n and 1)
    }

    private class Reader(val buf: ByteArray, var pos: Int, val end: Int) {
        fun more() = pos < end
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val b = buf[pos++].toInt() and 0xff
                result = result or ((b and 0x7f).toLong() shl shift)
                if (b < 0x80) return result
                shift += 7
            }
        }
        fun fixed32(): Int {
            val v = (buf[pos].toInt() and 0xff) or (buf[pos + 1].toInt() and 0xff shl 8) or
                (buf[pos + 2].toInt() and 0xff shl 16) or (buf[pos + 3].toInt() and 0xff shl 24)
            pos += 4
            return v
        }
        fun fixed64(): Long {
            val lo = fixed32().toLong() and 0xffffffffL
            val hi = fixed32().toLong() and 0xffffffffL
            return lo or (hi shl 32)
        }
        fun string(): String {
            val len = varint().toInt()
            val s = String(buf, pos, len, Charsets.UTF_8)
            pos += len
            return s
        }
        fun skip(wireType: Int) {
            when (wireType) {
                0 -> varint()
                1 -> pos += 8
                2 -> { val len = varint().toInt(); pos += len }
                5 -> pos += 4
                else -> error("unsupported protobuf wire type $wireType")
            }
        }
    }
}

/** A growable int list without boxing. */
internal class IntArrayList {
    private var data = IntArray(16)
    var size = 0; private set
    fun add(v: Int) { if (size == data.size) data = data.copyOf(size * 2); data[size++] = v }
    operator fun get(i: Int) = data[i]
    fun toArray(): IntArray = data.copyOf(size)
}
