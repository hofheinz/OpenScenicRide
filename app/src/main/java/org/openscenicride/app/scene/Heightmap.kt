// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.scene

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Terrain heights on a regular grid over a box: [heights] row by row from south to north, each
 * row west to east. Built from terrain tiles (see [fromTiles]); kept with a ride so the
 * landscape also works offline.
 */
class Heightmap(
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
    val cols: Int,
    val rows: Int,
    val heights: FloatArray,
) {
    init {
        require(cols >= 2 && rows >= 2 && heights.size == cols * rows)
    }

    fun at(c: Int, r: Int): Float = heights[r.coerceIn(0, rows - 1) * cols + c.coerceIn(0, cols - 1)]
    fun lonOf(c: Int) = west + (east - west) * c / (cols - 1)
    fun latOf(r: Int) = south + (north - south) * r / (rows - 1)

    /** Height (m) at a place, interpolated between the four surrounding grid points. */
    fun heightAt(lat: Double, lon: Double): Double {
        val fx = ((lon - west) / (east - west) * (cols - 1)).coerceIn(0.0, cols - 1.0)
        val fy = ((lat - south) / (north - south) * (rows - 1)).coerceIn(0.0, rows - 1.0)
        val c = floor(fx).toInt().coerceAtMost(cols - 2)
        val r = floor(fy).toInt().coerceAtMost(rows - 2)
        val tx = fx - c
        val ty = fy - r
        val a = at(c, r) * (1 - tx) + at(c + 1, r) * tx
        val b = at(c, r + 1) * (1 - tx) + at(c + 1, r + 1) * tx
        return a * (1 - ty) + b * ty
    }

    fun write(out: OutputStream) {
        val d = DataOutputStream(out.buffered())
        d.writeInt(MAGIC)
        d.writeDouble(west); d.writeDouble(south); d.writeDouble(east); d.writeDouble(north)
        d.writeInt(cols); d.writeInt(rows)
        for (h in heights) d.writeFloat(h)
        d.flush()
    }

    companion object {
        private const val MAGIC = 0x4F535248 // "OSRH"
        const val TILE_SIZE = 256

        fun read(input: InputStream): Heightmap {
            val d = DataInputStream(input.buffered())
            require(d.readInt() == MAGIC) { "not a height map" }
            val w = d.readDouble(); val s = d.readDouble(); val e = d.readDouble(); val n = d.readDouble()
            val cols = d.readInt(); val rows = d.readInt()
            require(cols in 2..2000 && rows in 2..2000)
            return Heightmap(w, s, e, n, cols, rows, FloatArray(cols * rows) { d.readFloat() })
        }

        /**
         * Height (m) of a "terrarium" pixel: red × 256 + green + blue / 256 − 32768, as in the
         * open Terrain Tiles (Mapzen, on AWS). [argb] as Android gives pixels.
         */
        fun terrarium(argb: Int): Float {
            val r = (argb shr 16) and 0xff
            val g = (argb shr 8) and 0xff
            val b = argb and 0xff
            return (r * 256f + g + b / 256f) - 32768f
        }

        // Web Mercator tile numbers (as fractions, so pixels inside a tile can be found too).
        fun tileX(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * (1 shl z)
        fun tileY(lat: Double, z: Int): Double {
            val r = Math.toRadians(lat)
            return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * (1 shl z)
        }
        fun lonOfTileX(x: Double, z: Int): Double = x / (1 shl z) * 360.0 - 180.0
        fun latOfTileY(y: Double, z: Int): Double = Math.toDegrees(atan(sinh(PI * (1 - 2 * y / (1 shl z)))))

        /** The tiles (x, y) covering a box at zoom [z]. */
        fun tilesFor(west: Double, south: Double, east: Double, north: Double, z: Int): List<Pair<Int, Int>> {
            val x0 = floor(tileX(west, z)).toInt(); val x1 = floor(tileX(east, z)).toInt()
            val y0 = floor(tileY(north, z)).toInt(); val y1 = floor(tileY(south, z)).toInt()
            return (y0..y1).flatMap { y -> (x0..x1).map { x -> x to y } }
        }

        /** The most detailed zoom (at most [maxZoom]) whose tiles over the box are at most [maxTiles]. */
        fun zoomFor(west: Double, south: Double, east: Double, north: Double, maxZoom: Int = 12, maxTiles: Int = 16): Int {
            var z = maxZoom
            while (z > 6 && tilesFor(west, south, east, north, z).size > maxTiles) z--
            return z
        }

        /**
         * Samples tiles (pixel heights by tile, [TILE_SIZE]² each, rows top to bottom) into a
         * [cols] × [rows] grid over the box. Missing tiles give 0 m.
         */
        fun fromTiles(
            z: Int,
            tiles: Map<Pair<Int, Int>, FloatArray>,
            west: Double, south: Double, east: Double, north: Double,
            cols: Int, rows: Int,
        ): Heightmap {
            fun pixel(px: Int, py: Int): Float {
                val tx = Math.floorDiv(px, TILE_SIZE); val ty = Math.floorDiv(py, TILE_SIZE)
                val t = tiles[tx to ty] ?: return 0f
                return t[(py - ty * TILE_SIZE) * TILE_SIZE + (px - tx * TILE_SIZE)]
            }
            val h = FloatArray(cols * rows)
            for (r in 0 until rows) {
                val lat = south + (north - south) * r / (rows - 1)
                val fy = tileY(lat, z) * TILE_SIZE - 0.5
                for (c in 0 until cols) {
                    val lon = west + (east - west) * c / (cols - 1)
                    val fx = tileX(lon, z) * TILE_SIZE - 0.5
                    val px = floor(fx).toInt(); val py = floor(fy).toInt()
                    val ax = (fx - px).toFloat(); val ay = (fy - py).toFloat()
                    val top = pixel(px, py) * (1 - ax) + pixel(px + 1, py) * ax
                    val bottom = pixel(px, py + 1) * (1 - ax) + pixel(px + 1, py + 1) * ax
                    h[r * cols + c] = top * (1 - ay) + bottom * ay
                }
            }
            return Heightmap(west, south, east, north, cols, rows, h)
        }
    }
}
