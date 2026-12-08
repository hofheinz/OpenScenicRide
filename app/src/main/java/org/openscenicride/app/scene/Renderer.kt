// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.scene

import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tan

/** A camera at the eye looking at the target (scene metres), with a vertical field of view. */
data class Camera(
    val eyeX: Float, val eyeY: Float, val eyeZ: Float,
    val targetX: Float, val targetY: Float, val targetZ: Float,
    val fovYDeg: Float = 50f,
)

/** A rider shown in the scene: a pointed marker at a point, facing the heading, in a colour. */
data class Marker(val x: Float, val y: Float, val z: Float, val headingX: Float, val headingY: Float, val color: Int, val sizeM: Float = 6f)

/**
 * Projects a [Landscape] for a [Camera] into screen triangles a plain 2D canvas can draw in
 * one go. The ground is drawn farthest first ("painter's algorithm"); the road, trees and
 * riders follow as a second layer, each first checked against the terrain along the line of
 * sight so hills still hide them (large near ground triangles would otherwise be sorted over
 * the road lying on them). Dropped: anything behind the camera, off screen, beyond the view
 * distance, and ground facing away. Distant colours fade into the haze. Buffers are reused.
 */
class Renderer {
    /** Screen positions (x, y per vertex, 3 vertices per triangle) and a colour per vertex. */
    var xy = FloatArray(0); private set
    var rgba = IntArray(0); private set
    /** Number of vertices to draw (3 per triangle). */
    var vertexCount = 0; private set

    private var keys = LongArray(0)
    private var sx = FloatArray(0)
    private var sy = FloatArray(0)
    private var shaded = IntArray(0)

    // Camera, set per frame.
    private var ex = 0f; private var ey = 0f; private var ez = 0f
    private var fx = 0f; private var fy = 0f; private var fz = 0f
    private var rx = 0f; private var ry = 0f
    private var ux = 0f; private var uy = 0f; private var uz = 0f
    private var focal = 0f; private var cx = 0f; private var cy = 0f
    private var w = 0; private var h = 0

    fun render(scene: Landscape, cam: Camera, width: Int, height: Int, markers: List<Marker> = emptyList()) {
        ensure(scene.count + scene.treeCount + markers.size * 4)
        setCamera(cam, width, height)
        val far = scene.palette.viewM.toFloat()
        val hazeFrom = far * 0.3f
        val haze = scene.palette.haze
        val tri = scene.triangles
        val p = FloatArray(9)
        var v = 0

        // Layer 1: the ground.
        var kept = 0
        for (i in 0 until scene.terrainCount) {
            System.arraycopy(tri, i * 9, p, 0, 9)
            repeat(project(p, kept, twoSided = false, far)) { finish(kept++, scene.colors[i], hazeFrom, far, haze, 0f) }
        }
        v = emit(kept, v)

        // Layer 2: the map's ribbons, the route, buildings, trees and riders, where no hill hides them.
        kept = 0
        val ribbonFar = minOf(far, RIBBON_VIEW_M)
        // Ribbons come in pairs of triangles (one quad per stretch): one visibility test per pair.
        var pairVisible = false
        for (i in scene.terrainCount until scene.routeTo) {
            System.arraycopy(tri, i * 9, p, 0, 9)
            val isRoute = i >= scene.routeFrom
            if ((i - (if (isRoute) scene.routeFrom else scene.terrainCount)) % 2 == 0) {
                val mx = (p[0] + p[3] + p[6]) / 3; val my = (p[1] + p[4] + p[7]) / 3; val mz = (p[2] + p[5] + p[8]) / 3
                pairVisible = inRange(mx, my, if (isRoute) far else ribbonFar) && !hidden(scene, mx, my, mz)
            }
            if (!pairVisible) continue
            // The route wins over a mapped road in the same place.
            val bias = if (isRoute) ROUTE_DEPTH_BIAS else 0f
            repeat(project(p, kept, twoSided = true, far)) { finish(kept++, scene.colors[i], hazeFrom, far, haze, bias) }
        }
        val top = scene.buildingTop
        for (b in 0 until scene.buildingCount) {
            val bx = top[b * 3]; val by = top[b * 3 + 1]; val bz = top[b * 3 + 2]
            if (!inRange(bx, by, BUILDING_VIEW_M) || hidden(scene, bx, by, bz)) continue
            val first = scene.buildingFirst[b]
            for (i in first until first + scene.buildingTriangles[b]) {
                System.arraycopy(tri, i * 9, p, 0, 9)
                repeat(project(p, kept, twoSided = true, far)) { finish(kept++, scene.colors[i], hazeFrom, far, haze, 0f) }
            }
        }
        val t = scene.trees
        for (i in 0 until scene.treeCount) {
            val x = t[i * 4]; val y = t[i * 4 + 1]; val z = t[i * 4 + 2]; val th = t[i * 4 + 3]
            if (!inRange(x, y, TREE_VIEW_M) || hidden(scene, x, y, z + th * 0.5f)) continue
            // A camera-facing triangle: a conifer seen from anywhere.
            val half = th * 0.3f
            p[0] = x - rx * half; p[1] = y - ry * half; p[2] = z
            p[3] = x + rx * half; p[4] = y + ry * half; p[5] = z
            p[6] = x; p[7] = y; p[8] = z + th
            repeat(project(p, kept, twoSided = true, far)) { finish(kept++, scene.treeColors[i], hazeFrom, far, haze, 0f) }
        }
        for (m in markers) {
            if (hidden(scene, m.x, m.y, m.z + m.sizeM)) continue
            for (face in 0 until 4) {
                markerTriangle(m, face, p)
                repeat(project(p, kept, twoSided = true, far)) {
                    finish(kept++, Landscape.shade(m.color, FACE_LIGHT[face]), hazeFrom, far, haze, MARKER_DEPTH_BIAS)
                }
            }
        }
        vertexCount = emit(kept, v)
    }

    private fun setCamera(cam: Camera, width: Int, height: Int) {
        ex = cam.eyeX; ey = cam.eyeY; ez = cam.eyeZ
        fx = cam.targetX - ex; fy = cam.targetY - ey; fz = cam.targetZ - ez
        val fl = sqrt(fx * fx + fy * fy + fz * fz).coerceAtLeast(1e-3f); fx /= fl; fy /= fl; fz /= fl
        rx = fy; ry = -fx // forward × up
        val rl = sqrt(rx * rx + ry * ry).coerceAtLeast(1e-6f); rx /= rl; ry /= rl
        ux = -ry * fz; uy = rx * fz; uz = ry * fx - rx * fy // right × forward
        if (uz < 0) { ux = -ux; uy = -uy; uz = -uz }
        focal = (height / 2f) / tan(Math.toRadians(cam.fovYDeg / 2.0)).toFloat()
        cx = width / 2f; cy = height / 2f; w = width; h = height
    }

    private fun inRange(x: Float, y: Float, maxM: Float): Boolean {
        val dx = x - ex; val dy = y - ey
        return dx * dx + dy * dy < maxM * maxM && dx * fx + dy * fy > -50f
    }

    /** Whether the terrain rises above the line of sight from the eye to the point. */
    private fun hidden(scene: Landscape, x: Float, y: Float, z: Float): Boolean {
        for (k in 1 until OCCLUSION_SAMPLES) {
            val f = k / OCCLUSION_SAMPLES.toFloat()
            val sx = ex + (x - ex) * f; val sy = ey + (y - ey) * f; val sz = ez + (z - ez) * f
            if (scene.groundAt(sx, sy) > sz + OCCLUSION_TOLERANCE_M) return true
        }
        return false
    }

    private var depths = FloatArray(0)
    private val cam = FloatArray(12) // up to 4 clipped vertices: x, y, z in camera space

    /**
     * Projects the triangle in [p] into slots from [slot] on, clipped at the near plane (a
     * triangle reaching behind the camera becomes one or two), and returns how many slots it
     * filled: 0 when it is not to be drawn.
     */
    private fun project(p: FloatArray, slot: Int, twoSided: Boolean, far: Float): Int {
        val v = FloatArray(9)
        var inside = 0
        for (k in 0 until 3) {
            val px = p[k * 3] - ex; val py = p[k * 3 + 1] - ey; val pz = p[k * 3 + 2] - ez
            v[k * 3] = px * rx + py * ry
            v[k * 3 + 1] = px * ux + py * uy + pz * uz
            v[k * 3 + 2] = px * fx + py * fy + pz * fz
            if (v[k * 3 + 2] >= NEAR_M) inside++
        }
        if (inside == 0) return 0
        // Clip against z = NEAR (Sutherland–Hodgman); keeps the winding.
        var n = 0
        for (k in 0 until 3) {
            val a = k * 3; val b = (k + 1) % 3 * 3
            val za = v[a + 2]; val zb = v[b + 2]
            if (za >= NEAR_M) { cam[n * 3] = v[a]; cam[n * 3 + 1] = v[a + 1]; cam[n * 3 + 2] = za; n++ }
            if ((za >= NEAR_M) != (zb >= NEAR_M)) {
                val t = (NEAR_M - za) / (zb - za)
                cam[n * 3] = v[a] + (v[b] - v[a]) * t
                cam[n * 3 + 1] = v[a + 1] + (v[b + 1] - v[a + 1]) * t
                cam[n * 3 + 2] = NEAR_M
                n++
            }
        }
        var filled = 0
        for (fan in 1 until n - 1) {
            val s0 = slot + filled
            if (emitTriangle(s0, 0, fan, fan + 1, twoSided, far)) filled++
        }
        return filled
    }

    private fun emitTriangle(slot: Int, i0: Int, i1: Int, i2: Int, twoSided: Boolean, far: Float): Boolean {
        val b = slot * 3
        var depthSum = 0f
        for ((k, i) in intArrayOf(i0, i1, i2).withIndex()) {
            val zc = cam[i * 3 + 2]
            sx[b + k] = cx + cam[i * 3] / zc * focal
            sy[b + k] = cy - cam[i * 3 + 1] / zc * focal
            depthSum += zc
        }
        val depth = depthSum / 3f
        if (depth > far) return false
        val x0 = sx[b]; val x1 = sx[b + 1]; val x2 = sx[b + 2]
        val y0 = sy[b]; val y1 = sy[b + 1]; val y2 = sy[b + 2]
        if (x0 < 0 && x1 < 0 && x2 < 0 || x0 > w && x1 > w && x2 > w) return false
        if (y0 < 0 && y1 < 0 && y2 < 0 || y0 > h && y1 > h && y2 > h) return false
        // Seen from the front, a counter-clockwise triangle turns clockwise on screen (y down).
        if (!twoSided && (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0) > 0) return false
        depths[slot] = depth
        return true
    }

    private fun finish(slot: Int, color: Int, hazeFrom: Float, far: Float, haze: Int, bias: Float) {
        val depth = depths[slot]
        val t = ((depth - hazeFrom) / (far - hazeFrom)).coerceIn(0f, 1f)
        shaded[slot] = if (t > 0f) Landscape.mix(color, (haze and 0x00ffffff) or (color and 0xff000000.toInt()), t * t * (3 - 2 * t)) else color
        keys[slot] = (java.lang.Float.floatToIntBits(max(0f, depth - bias)).toLong() shl 32) or slot.toLong()
    }

    /** Appends [kept] triangles, farthest first, after vertex [start]; returns the new end. */
    private fun emit(kept: Int, start: Int): Int {
        java.util.Arrays.sort(keys, 0, kept)
        var v = start
        for (j in kept - 1 downTo 0) {
            val idx = (keys[j] and 0xffffffffL).toInt()
            for (k in 0 until 3) {
                xy[v * 2] = sx[idx * 3 + k]; xy[v * 2 + 1] = sy[idx * 3 + k]
                rgba[v] = shaded[idx]
                v++
            }
        }
        return v
    }

    private fun ensure(triangles: Int) {
        val n = triangles * 2 // clipping can split a triangle in two
        if (keys.size < n) {
            keys = LongArray(n); sx = FloatArray(n * 3); sy = FloatArray(n * 3); shaded = IntArray(n); depths = FloatArray(n)
        }
        if (rgba.size < n * 3) { xy = FloatArray(n * 6); rgba = IntArray(n * 3) }
    }

    /** One of four faces of a marker: a pointed pyramid leaning forward. */
    private fun markerTriangle(m: Marker, face: Int, out: FloatArray) {
        val s = m.sizeM
        val hx = m.headingX; val hy = m.headingY
        val px = -hy; val py = hx
        val tipX = m.x + hx * s * 0.2f; val tipY = m.y + hy * s * 0.2f; val tipZ = m.z + s * 1.6f
        val fX = m.x + hx * s * 0.7f; val fY = m.y + hy * s * 0.7f
        val lX = m.x - hx * s * 0.5f + px * s * 0.55f; val lY = m.y - hy * s * 0.5f + py * s * 0.55f
        val rX = m.x - hx * s * 0.5f - px * s * 0.55f; val rY = m.y - hy * s * 0.5f - py * s * 0.55f
        val z = m.z
        val pts = when (face) {
            0 -> floatArrayOf(fX, fY, z, lX, lY, z, tipX, tipY, tipZ)
            1 -> floatArrayOf(rX, rY, z, fX, fY, z, tipX, tipY, tipZ)
            2 -> floatArrayOf(lX, lY, z, rX, rY, z, tipX, tipY, tipZ)
            else -> floatArrayOf(fX, fY, z, rX, rY, z, lX, lY, z)
        }
        pts.copyInto(out)
    }

    companion object {
        const val NEAR_M = 4f
        const val MARKER_DEPTH_BIAS = 40f
        const val TREE_VIEW_M = 2500f
        const val RIBBON_VIEW_M = 3000f
        const val BUILDING_VIEW_M = 2500f
        const val ROUTE_DEPTH_BIAS = 6f
        private const val OCCLUSION_SAMPLES = 10
        private const val OCCLUSION_TOLERANCE_M = 4f
        private val FACE_LIGHT = floatArrayOf(1.0f, 0.8f, 0.65f, 0.5f)

        /**
         * A chase camera: behind and above the rider at (x, y, z) heading (hx, hy), looking
         * ahead along the road, never inside a hill ([ground] gives the terrain height).
         */
        fun chaseCamera(x: Float, y: Float, z: Float, hx: Float, hy: Float, ground: (Float, Float) -> Float, aspect: Float): Camera {
            val ex = x - hx * BACK_M; val ey = y - hy * BACK_M
            val ez = max(z + UP_M, ground(ex, ey) + MIN_CLEARANCE_M)
            // Portrait screens need a taller field of view to see enough to the sides.
            val fovY = if (aspect >= 1f) 55f else (2 * Math.toDegrees(kotlin.math.atan(tan(Math.toRadians(34.0)) / aspect))).toFloat().coerceAtMost(85f)
            return Camera(ex, ey, ez, x + hx * AHEAD_M, y + hy * AHEAD_M, z, fovY)
        }

        private const val BACK_M = 85f
        private const val UP_M = 38f
        private const val AHEAD_M = 160f
        private const val MIN_CLEARANCE_M = 15f
    }
}
