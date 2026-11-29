// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.scene

import org.openscenicride.app.route.Route
import org.openscenicride.app.sim.World

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Colours of a world: sky, haze, ground by height and steepness, road and riders (ARGB). */
data class Palette(
    val skyTop: Int,
    val skyHorizon: Int,
    val haze: Int,
    val valley: Int,
    val meadow: Int,
    val alpine: Int,
    val rock: Int,
    val snow: Int,
    /** Heights (m) where meadow, alpine ground and snow begin. */
    val meadowFromM: Double,
    val alpineFromM: Double,
    val snowFromM: Double,
    val road: Int,
    val rider: Int,
    val ghost: Int,
    /** How far one can see (m). */
    val viewM: Double,
    /** Trees: colour, and the height (m) up to which they grow; 0 for none. */
    val tree: Int = 0xFF2F5A2A.toInt(),
    val treeLineM: Double = 0.0,
) {
    companion object {
        fun of(world: World): Palette = when (world) {
            World.EARTH -> Palette(
                0xFF3F7FC6.toInt(), 0xFFCFE3F2.toInt(), 0xFFC4D7E6.toInt(),
                0xFF4F7F35.toInt(), 0xFF76A04A.toInt(), 0xFF8F9A68.toInt(), 0xFF8C8479.toInt(), 0xFFF3F5F7.toInt(),
                900.0, 1900.0, 2700.0,
                0xFF3A3A3E.toInt(), 0xFFF2A33A.toInt(), 0x9CFFFFFF.toInt(), 6000.0,
                0xFF2F5A2A.toInt(), 1900.0,
            )
            World.MOON -> Palette(
                0xFF020305.toInt(), 0xFF161A22.toInt(), 0xFF1A1D24.toInt(),
                0xFF7E7E80.toInt(), 0xFF8E8E90.toInt(), 0xFFA0A0A2.toInt(), 0xFF6E6E72.toInt(), 0xFFC8C8CA.toInt(),
                900.0, 1900.0, 3200.0,
                0xFF55555A.toInt(), 0xFFF2A33A.toInt(), 0x9CFFFFFF.toInt(), 9000.0,
            )
            World.MARS -> Palette(
                0xFFB98C63.toInt(), 0xFFE8C9A1.toInt(), 0xFFDDB894.toInt(),
                0xFF94452B.toInt(), 0xFFA85434.toInt(), 0xFFBE6E45.toInt(), 0xFF7A3B27.toInt(), 0xFFD9B7A0.toInt(),
                900.0, 1900.0, 3000.0,
                0xFF4E281D.toInt(), 0xFF7FD3F5.toInt(), 0x9CFFFFFF.toInt(), 7000.0,
            )
            World.STORM -> Palette(
                0xFF2E353D.toInt(), 0xFF7D868F.toInt(), 0xFF6E7780.toInt(),
                0xFF3E5A30.toInt(), 0xFF5A7340.toInt(), 0xFF6D7258.toInt(), 0xFF6B6660.toInt(), 0xFFD9DCDF.toInt(),
                900.0, 1900.0, 2700.0,
                0xFF2C2C30.toInt(), 0xFFF2A33A.toInt(), 0x9CFFFFFF.toInt(), 3200.0,
                0xFF243F22.toInt(), 1900.0,
            )
        }
    }
}

/**
 * The scene for a route: the terrain of [map] as flat-shaded triangles, coloured by height and
 * steepness and lit by a low sun, and the road as a ribbon draped over it. Coordinates are
 * metres east (x), north (y) and up (z) of the height map's centre.
 */
class Landscape(val map: Heightmap, val route: Route, val palette: Palette) {
    val lat0 = (map.south + map.north) / 2
    val lon0 = (map.west + map.east) / 2
    private val mPerDegLat = 111_195.0
    private val mPerDegLon = 111_195.0 * cos(Math.toRadians(lat0))

    fun x(lon: Double) = ((lon - lon0) * mPerDegLon).toFloat()
    fun y(lat: Double) = ((lat - lat0) * mPerDegLat).toFloat()

    /** Ground height (m) under a point of the scene. */
    fun groundAt(x: Float, y: Float): Float = map.heightAt(lat0 + y / mPerDegLat, lon0 + x / mPerDegLon).toFloat()

    /** Trees: x, y, ground z and height (m) per tree, with a colour each. */
    val trees: FloatArray
    val treeColors: IntArray
    val treeCount: Int

    /** 9 floats per triangle (three x, y, z), one colour each; terrain first, then road. */
    val triangles: FloatArray
    val colors: IntArray
    val terrainCount: Int
    val count: Int

    init {
        val cells = (map.cols - 1) * (map.rows - 1)
        val samples = (route.lengthM / ROAD_STEP_M).toInt() + 1
        val capacity = cells * 2 + samples * 2
        val t = FloatArray(capacity * 9)
        val col = IntArray(capacity)
        var n = 0
        val xs = FloatArray(map.cols) { x(map.lonOf(it)) }
        val ys = FloatArray(map.rows) { y(map.latOf(it)) }
        fun add(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, cx: Float, cy: Float, cz: Float, color: Int) {
            val o = n * 9
            t[o] = ax; t[o + 1] = ay; t[o + 2] = az
            t[o + 3] = bx; t[o + 4] = by; t[o + 5] = bz
            t[o + 6] = cx; t[o + 7] = cy; t[o + 8] = cz
            col[n] = color
            n++
        }
        for (r in 0 until map.rows - 1) {
            for (c in 0 until map.cols - 1) {
                val x0 = xs[c]; val x1 = xs[c + 1]; val y0 = ys[r]; val y1 = ys[r + 1]
                val a = map.at(c, r); val b = map.at(c + 1, r); val cc = map.at(c + 1, r + 1); val d = map.at(c, r + 1)
                // Two triangles per cell, counter-clockwise seen from above (normals up).
                add(x0, y0, a, x1, y0, b, x1, y1, cc, groundColor(x0, y0, a, x1, y0, b, x1, y1, cc, c * 7919 + r * 104729))
                add(x0, y0, a, x1, y1, cc, x0, y1, d, groundColor(x0, y0, a, x1, y1, cc, x0, y1, d, c * 7919 + r * 104729 + 1))
            }
        }
        terrainCount = n
        // The road: a ribbon a little above the ground.
        var prev = route.at(0.0)
        var px = x(prev.lon); var py = y(prev.lat)
        var dist = ROAD_STEP_M
        while (dist <= route.lengthM + ROAD_STEP_M - 1) {
            val p = route.at(minOf(dist, route.lengthM))
            val qx = x(p.lon); val qy = y(p.lat)
            val dx = qx - px; val dy = qy - py
            val len = sqrt(dx * dx + dy * dy)
            if (len > 0.5f) {
                val nx = -dy / len * ROAD_HALF_WIDTH_M; val ny = dx / len * ROAD_HALF_WIDTH_M
                val za = groundAt(px, py) + ROAD_LIFT_M; val zb = groundAt(qx, qy) + ROAD_LIFT_M
                add(px - nx, py - ny, za, qx - nx, qy - ny, zb, qx + nx, qy + ny, zb, palette.road)
                add(px - nx, py - ny, za, qx + nx, qy + ny, zb, px + nx, py + ny, za, palette.road)
                px = qx; py = qy
            }
            dist += ROAD_STEP_M
        }
        triangles = t
        colors = col
        count = n

        // Trees below the tree line, on gentle ground, never on the road.
        val roadCells = HashSet<Long>()
        run {
            var d = 0.0
            while (d <= route.lengthM) {
                val p = route.at(d)
                val c = ((p.lon - map.west) / (map.east - map.west) * (map.cols - 1)).toInt()
                val r = ((p.lat - map.south) / (map.north - map.south) * (map.rows - 1)).toInt()
                for (dc in -1..1) for (dr in -1..1) roadCells.add((c + dc).toLong() shl 32 or (r + dr).toLong())
                d += 20.0
            }
        }
        val tr = ArrayList<Float>()
        val tc = ArrayList<Int>()
        if (palette.treeLineM > 0) {
            for (r in 0 until map.rows - 1) for (c in 0 until map.cols - 1) {
                if ((c.toLong() shl 32 or r.toLong()) in roadCells) continue
                val hash = (c * 73856093) xor (r * 19349663)
                val u = ((hash * 1103515245 + 12345) ushr 8 and 0xffff) / 65535f
                val v = ((hash * 22695477 + 1) ushr 8 and 0xffff) / 65535f
                val gx = xs[c] + (xs[c + 1] - xs[c]) * u
                val gy = ys[r] + (ys[r + 1] - ys[r]) * v
                val gz = groundAt(gx, gy)
                val slope = abs(map.at(c + 1, r) - map.at(c, r)) + abs(map.at(c, r + 1) - map.at(c, r))
                val density = if (gz < palette.treeLineM - 150) 0.45f else if (gz < palette.treeLineM) 0.2f else 0f
                if (slope > 70 || ((hash ushr 3) and 0xff) / 255f > density) continue
                tr.add(gx); tr.add(gy); tr.add(gz); tr.add(9f + 9f * u)
                tc.add(shade(palette.tree, 0.85f + 0.3f * v))
            }
        }
        trees = tr.toFloatArray()
        treeColors = tc.toIntArray()
        treeCount = tc.size
    }

    /** Lit colour of a ground triangle: band by height, rock where steep, slight variation. */
    private fun groundColor(
        ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, cx: Float, cy: Float, cz: Float, seed: Int,
    ): Int {
        val ux = bx - ax; val uy = by - ay; val uz = bz - az
        val vx = cx - ax; val vy = cy - ay; val vz = cz - az
        var nx = uy * vz - uz * vy; var ny = uz * vx - ux * vz; var nz = ux * vy - uy * vx
        val l = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
        nx /= l; ny /= l; nz /= l
        val h = (az + bz + cz) / 3.0
        val p = palette
        // Bands blend over 150 m; steep ground (normal tilted more than ~40°) shows rock.
        fun blend(from: Int, to: Int, at: Double, edge: Double): Int = mix(from, to, ((at - edge) / 150.0 + 0.5).coerceIn(0.0, 1.0).toFloat())
        var base = blend(p.valley, p.meadow, h, p.meadowFromM)
        base = blend(base, p.alpine, h, p.alpineFromM)
        val steep = ((0.78f - nz) / 0.12f).coerceIn(0f, 1f)
        base = mix(base, p.rock, steep)
        if (h > p.snowFromM && nz > 0.7f) base = blend(base, p.snow, h, p.snowFromM + 75)
        val light = AMBIENT + DIFFUSE * max(0f, nx * SUN_X + ny * SUN_Y + nz * SUN_Z)
        val jitter = 1f + ((seed * 1103515245 + 12345) ushr 16 and 0xff) / 255f * 0.08f - 0.04f
        return shade(base, light * jitter)
    }

    companion object {
        const val ROAD_STEP_M = 15.0
        const val ROAD_HALF_WIDTH_M = 6f
        const val ROAD_LIFT_M = 2.5f
        // Sun from the south-west, 40° up.
        private val SUN_X = (sin(Math.toRadians(225.0)) * cos(Math.toRadians(40.0))).toFloat()
        private val SUN_Y = (cos(Math.toRadians(225.0)) * cos(Math.toRadians(40.0))).toFloat()
        private val SUN_Z = sin(Math.toRadians(40.0)).toFloat()
        private const val AMBIENT = 0.5f
        private const val DIFFUSE = 0.6f

        fun mix(a: Int, b: Int, t: Float): Int {
            val u = t.coerceIn(0f, 1f)
            fun ch(s: Int) = (((a shr s) and 0xff) * (1 - u) + ((b shr s) and 0xff) * u).toInt().coerceIn(0, 255) shl s
            return (((a ushr 24) * (1 - u) + (b ushr 24) * u).toInt().coerceIn(0, 255) shl 24) or ch(16) or ch(8) or ch(0)
        }

        fun shade(c: Int, k: Float): Int {
            fun ch(s: Int) = (((c shr s) and 0xff) * k).toInt().coerceIn(0, 255) shl s
            return (c and 0xff000000.toInt()) or ch(16) or ch(8) or ch(0)
        }

    }
}
