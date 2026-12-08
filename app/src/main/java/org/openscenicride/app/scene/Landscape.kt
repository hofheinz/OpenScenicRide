// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.scene

import org.openscenicride.app.route.Route
import org.openscenicride.app.sim.World

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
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
    /** Whether OpenStreetMap's forests, fields, water, towns, roads and buildings are shown. */
    val showsMap: Boolean = false,
    val water: Int = 0xFF3D6F9C.toInt(),
    val forest: Int = 0xFF33592B.toInt(),
    val fields: IntArray = intArrayOf(0xFF9BAF55.toInt(), 0xFFB3AE62.toInt(), 0xFF7FA048.toInt(), 0xFFA39A5E.toInt()),
    val town: Int = 0xFFB5AC9C.toInt(),
    val industry: Int = 0xFFA6A39D.toInt(),
    val sand: Int = 0xFFD6C696.toInt(),
    val wetland: Int = 0xFF5F7D55.toInt(),
    val scree: Int = 0xFFA29C92.toInt(),
    val minorRoad: Int = 0xFF6C6A66.toInt(),
    val track: Int = 0xFF8C7656.toInt(),
    val rail: Int = 0xFF4E4743.toInt(),
    val wall: Int = 0xFFE4DCCB.toInt(),
    val roofs: IntArray = intArrayOf(0xFFA2503A.toInt(), 0xFF6E655F.toInt(), 0xFF8C4A3A.toInt()),
) {
    companion object {
        fun of(world: World): Palette = when (world) {
            World.EARTH -> Palette(
                0xFF3F7FC6.toInt(), 0xFFCFE3F2.toInt(), 0xFFC4D7E6.toInt(),
                0xFF4F7F35.toInt(), 0xFF76A04A.toInt(), 0xFF8F9A68.toInt(), 0xFF8C8479.toInt(), 0xFFF3F5F7.toInt(),
                900.0, 1900.0, 2700.0,
                0xFF3A3A3E.toInt(), 0xFFF2A33A.toInt(), 0x9CFFFFFF.toInt(), 6000.0,
                0xFF2F5A2A.toInt(), 1900.0,
                showsMap = true,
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
                showsMap = true,
                water = 0xFF34505F.toInt(), forest = 0xFF26402A.toInt(),
                fields = intArrayOf(0xFF5E6E3E.toInt(), 0xFF6D6B45.toInt(), 0xFF526A38.toInt(), 0xFF66614A.toInt()),
                town = 0xFF7D7870.toInt(), industry = 0xFF6F6D6A.toInt(), wall = 0xFFA9A397.toInt(),
            )
        }
    }
}

/**
 * The scene for a route: the terrain of [map] as flat-shaded triangles, coloured by height and
 * steepness and lit by a low sun, and the road as a ribbon draped over it. With [features]
 * (OpenStreetMap, see [OsmTiles]) and a palette that [Palette.showsMap], the ground takes the
 * mapped cover (forest, fields, water, towns, rock, ice…), roads, railways and rivers lie on it
 * as ribbons, buildings stand as blocks, and trees grow where the map has forest. Coordinates
 * are metres east (x), north (y) and up (z) of the height map's centre.
 *
 * Triangles, in this order: terrain [0, terrainCount), ribbons of the map [terrainCount,
 * routeFrom), the route [routeFrom, routeTo), buildings [routeTo, count) (see [buildingFirst]).
 */
class Landscape(val map: Heightmap, val route: Route, val palette: Palette, val features: MapFeatures? = null) {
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

    /** 9 floats per triangle (three x, y, z), one colour each; see the class comment for the order. */
    val triangles: FloatArray
    val colors: IntArray
    val terrainCount: Int
    val routeFrom: Int
    val routeTo: Int
    val count: Int

    /** Buildings: first triangle and number of triangles each, and the centre of the roof (x, y, z). */
    val buildingFirst: IntArray
    val buildingTriangles: IntArray
    val buildingTop: FloatArray
    val buildingCount: Int

    /** Ground cover per terrain cell ((cols − 1) × (rows − 1), row by row): [Cover] ordinal + 1, 0 where unmapped. */
    val cover: ByteArray

    private var t = FloatArray(0)
    private var col = IntArray(0)
    private var n = 0

    private fun add(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, cx: Float, cy: Float, cz: Float, color: Int) {
        if (n == col.size) { t = t.copyOf(t.size * 2); col = col.copyOf(col.size * 2) }
        val o = n * 9
        t[o] = ax; t[o + 1] = ay; t[o + 2] = az
        t[o + 3] = bx; t[o + 4] = by; t[o + 5] = bz
        t[o + 6] = cx; t[o + 7] = cy; t[o + 8] = cz
        col[n] = color
        n++
    }

    init {
        val cells = (map.cols - 1) * (map.rows - 1)
        val useMap = palette.showsMap && features != null && !features.isEmpty
        cover = if (useMap) rasterize(features!!) else ByteArray(cells)
        val initial = cells * 2 + (route.lengthM / ROAD_STEP_M).toInt() * 2 + 1024
        t = FloatArray(initial * 9); col = IntArray(initial)
        val xs = FloatArray(map.cols) { x(map.lonOf(it)) }
        val ys = FloatArray(map.rows) { y(map.latOf(it)) }
        for (r in 0 until map.rows - 1) {
            for (c in 0 until map.cols - 1) {
                val x0 = xs[c]; val x1 = xs[c + 1]; val y0 = ys[r]; val y1 = ys[r + 1]
                val a = map.at(c, r); val b = map.at(c + 1, r); val cc = map.at(c + 1, r + 1); val d = map.at(c, r + 1)
                val k = cover[r * (map.cols - 1) + c].toInt()
                // Two triangles per cell, counter-clockwise seen from above (normals up).
                add(x0, y0, a, x1, y0, b, x1, y1, cc, groundColor(x0, y0, a, x1, y0, b, x1, y1, cc, c, r, k, 0))
                add(x0, y0, a, x1, y1, cc, x0, y1, d, groundColor(x0, y0, a, x1, y1, cc, x0, y1, d, c, r, k, 1))
            }
        }
        terrainCount = n

        // The map's roads, railways and rivers: ribbons just above the ground, the most important first.
        if (useMap) {
            for (line in features!!.lines.sortedBy { it.kind.ordinal }) {
                if (n - terrainCount >= MAX_MAP_RIBBON_TRIANGLES) break
                val color = when (line.kind) {
                    LineKind.MAJOR_ROAD, LineKind.ROAD -> palette.road
                    LineKind.MINOR_ROAD -> palette.minorRoad
                    LineKind.TRACK -> palette.track
                    LineKind.RAIL -> palette.rail
                    LineKind.RIVER, LineKind.STREAM -> palette.water
                }
                val lift = if (line.kind.water) WATER_LIFT_M else MAP_ROAD_LIFT_M
                val pts = FloatArray(line.points.size)
                for (i in pts.indices step 2) { pts[i] = x(line.points[i]); pts[i + 1] = y(line.points[i + 1]) }
                ribbon(pts, line.kind.widthM / 2, lift, color)
            }
        }
        routeFrom = n

        // The route: a ribbon a little higher than the map's roads.
        run {
            val pts = ArrayList<Float>()
            var dist = 0.0
            while (dist <= route.lengthM + ROAD_STEP_M - 1) {
                val p = route.at(minOf(dist, route.lengthM))
                pts.add(x(p.lon)); pts.add(y(p.lat))
                dist += ROAD_STEP_M
            }
            ribbon(pts.toFloatArray(), ROAD_HALF_WIDTH_M, ROAD_LIFT_M, palette.road, step = 0f)
        }
        routeTo = n

        // Buildings near the route, the nearest first.
        val firsts = ArrayList<Int>(); val counts = ArrayList<Int>(); val tops = ArrayList<Float>()
        if (useMap && features!!.buildings.isNotEmpty()) {
            val near = RouteProximity(this, route)
            val chosen = features.buildings
                .map { b -> b to near.distance(x(b.ring[0]), y(b.ring[1])) }
                .filter { it.second < BUILDING_RANGE_M }
                .sortedBy { it.second }
                .take(MAX_BUILDINGS)
            for ((b, _) in chosen) {
                val first = n
                val top = building(b) ?: continue
                firsts.add(first); counts.add(n - first); tops.add(top[0]); tops.add(top[1]); tops.add(top[2])
            }
        }
        buildingFirst = firsts.toIntArray(); buildingTriangles = counts.toIntArray(); buildingTop = tops.toFloatArray()
        buildingCount = firsts.size

        triangles = t
        colors = col
        count = n

        // Trees: where the map has forest (dense) and here and there in the open; without a
        // map, scattered below the tree line on gentle ground. Never on the road.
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
                val k = cover[r * (map.cols - 1) + c].toInt()
                val slope = abs(map.at(c + 1, r) - map.at(c, r)) + abs(map.at(c, r + 1) - map.at(c, r))
                val perCell: Int
                val chance: Float
                when {
                    !useMap -> { perCell = 1; chance = -1f }
                    k == Cover.FOREST.ordinal + 1 -> { perCell = 3; chance = 0.9f }
                    k == 0 || k == Cover.GRASS.ordinal + 1 -> { perCell = 1; chance = 0.06f }
                    k == Cover.TOWN.ordinal + 1 || k == Cover.FARMLAND.ordinal + 1 || k == Cover.WETLAND.ordinal + 1 -> { perCell = 1; chance = 0.04f }
                    else -> continue
                }
                for (j in 0 until perCell) {
                    val hash = (c * 73856093) xor (r * 19349663) xor (j * 83492791)
                    val u = ((hash * 1103515245 + 12345) ushr 8 and 0xffff) / 65535f
                    val v = ((hash * 22695477 + 1) ushr 8 and 0xffff) / 65535f
                    val gx = xs[c] + (xs[c + 1] - xs[c]) * u
                    val gy = ys[r] + (ys[r + 1] - ys[r]) * v
                    val gz = groundAt(gx, gy)
                    val dice = ((hash ushr 3) and 0xff) / 255f
                    if (chance < 0f) {
                        // No map: as before build 22.
                        val density = if (gz < palette.treeLineM - 150) 0.45f else if (gz < palette.treeLineM) 0.2f else 0f
                        if (slope > 70 || dice > density) continue
                    } else {
                        if (gz > palette.treeLineM + 100 || dice > chance) continue
                    }
                    tr.add(gx); tr.add(gy); tr.add(gz); tr.add(9f + 9f * u)
                    val leafy = useMap && gz < palette.treeLineM - 500 && (hash and 3) == 0
                    tc.add(shade(if (leafy) LEAFY_TREE else palette.tree, 0.85f + 0.3f * v))
                    if (tc.size >= MAX_TREES) break
                }
                if (tc.size >= MAX_TREES) break
            }
        }
        trees = tr.toFloatArray()
        treeColors = tc.toIntArray()
        treeCount = tc.size
    }

    /**
     * A ribbon along a path (x, y pairs, scene metres): resampled every [step] metres (0: as
     * given), draped on the ground [lift] metres above it.
     */
    private fun ribbon(path: FloatArray, half: Float, lift: Float, color: Int, step: Float = RIBBON_STEP_M) {
        if (path.size < 4) return
        val pts = if (step <= 0f) path else resample(path, step)
        var px = pts[0]; var py = pts[1]
        var pz = groundAt(px, py) + lift
        var i = 2
        while (i < pts.size) {
            val qx = pts[i]; val qy = pts[i + 1]
            val dx = qx - px; val dy = qy - py
            val len = sqrt(dx * dx + dy * dy)
            if (len > 0.5f) {
                val nx = -dy / len * half; val ny = dx / len * half
                val qz = groundAt(qx, qy) + lift
                add(px - nx, py - ny, pz, qx - nx, qy - ny, qz, qx + nx, qy + ny, qz, color)
                add(px - nx, py - ny, pz, qx + nx, qy + ny, qz, px + nx, py + ny, pz, color)
                px = qx; py = qy; pz = qz
            }
            i += 2
        }
    }

    private fun resample(path: FloatArray, step: Float): FloatArray {
        val out = ArrayList<Float>(path.size)
        out.add(path[0]); out.add(path[1])
        var carry = 0f
        for (i in 2 until path.size step 2) {
            val ax = path[i - 2]; val ay = path[i - 1]; val bx = path[i]; val by = path[i + 1]
            val len = sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay))
            var d = step - carry
            while (d < len) {
                out.add(ax + (bx - ax) * d / len); out.add(ay + (by - ay) * d / len)
                d += step
            }
            carry = (carry + len) % step
            out.add(bx); out.add(by)
        }
        return out.toFloatArray()
    }

    /** A building as a block: walls and a flat roof; returns the roof's centre, or null if degenerate. */
    private fun building(b: MapFeatures.Building): FloatArray? {
        val ring = b.ring
        var m = ring.size / 2
        if (m >= 2 && ring[0] == ring[ring.size - 2] && ring[1] == ring[ring.size - 1]) m-- // closing point
        if (m < 3) return null
        val bx = FloatArray(m) { x(ring[it * 2]) }
        val by = FloatArray(m) { y(ring[it * 2 + 1]) }
        var ground = Float.MAX_VALUE
        var cx = 0f; var cy = 0f
        for (i in 0 until m) { ground = minOf(ground, groundAt(bx[i], by[i])); cx += bx[i]; cy += by[i] }
        cx /= m; cy /= m
        val bottom = ground + b.minHeightM - BUILDING_SINK_M
        val top = ground + b.heightM
        val hash = (cx.toInt() * 73856093) xor (cy.toInt() * 19349663)
        val roof = palette.roofs[(hash ushr 4).mod(palette.roofs.size)]
        for (i in 0 until m) {
            val j = (i + 1) % m
            // Lit by the sun according to which way the wall faces.
            val ex = bx[j] - bx[i]; val ey = by[j] - by[i]
            val el = sqrt(ex * ex + ey * ey).coerceAtLeast(1e-3f)
            val light = 0.62f + 0.38f * abs(ey / el * SUN_X - ex / el * SUN_Y)
            val wall = shade(palette.wall, light)
            add(bx[i], by[i], bottom, bx[j], by[j], bottom, bx[j], by[j], top, wall)
            add(bx[i], by[i], bottom, bx[j], by[j], top, bx[i], by[i], top, wall)
        }
        for (i in 1 until m - 1) add(bx[0], by[0], top, bx[i], by[i], top, bx[i + 1], by[i + 1], top, roof)
        return floatArrayOf(cx, cy, top)
    }

    /** The map's areas onto the terrain cells (by cell centre, even-odd per area), higher priority winning. */
    private fun rasterize(features: MapFeatures): ByteArray {
        val w = map.cols - 1
        val h = map.rows - 1
        val grid = ByteArray(w * h)
        val sx = (map.cols - 1) / (map.east - map.west)
        val sy = (map.rows - 1) / (map.north - map.south)
        val crossings = FloatArray(4096)
        for (area in features.areas.sortedBy { it.cover.priority }) {
            val value = (area.cover.ordinal + 1).toByte()
            var minY = Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
            for (ring in area.rings) for (i in 1 until ring.size step 2) { minY = minOf(minY, ring[i]); maxY = maxOf(maxY, ring[i]) }
            val r0 = floor((minY - map.south) * sy - 0.5).toInt().coerceAtLeast(0)
            val r1 = ceil((maxY - map.south) * sy - 0.5).toInt().coerceAtMost(h - 1)
            for (r in r0..r1) {
                val cyLat = map.south + (r + 0.5) / sy
                var k = 0
                for (ring in area.rings) {
                    for (i in 0 until ring.size - 2 step 2) {
                        val ay = ring[i + 1]; val by = ring[i + 3]
                        if ((ay <= cyLat) != (by <= cyLat) && k < crossings.size) {
                            val ax = ring[i]; val bx = ring[i + 2]
                            crossings[k++] = (((ax + (cyLat - ay) / (by - ay) * (bx - ax)) - map.west) * sx).toFloat()
                        }
                    }
                }
                if (k < 2) continue
                java.util.Arrays.sort(crossings, 0, k)
                var j = 0
                while (j + 1 < k) {
                    val from = ceil(crossings[j] - 0.5f).toInt().coerceAtLeast(0)
                    val to = (ceil(crossings[j + 1] - 0.5f).toInt() - 1).coerceAtMost(w - 1)
                    for (c in from..to) grid[r * w + c] = value
                    j += 2
                }
            }
        }
        return grid
    }

    /** Lit colour of a ground triangle: by map cover, else band by height, rock where steep. */
    private fun groundColor(
        ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, cx: Float, cy: Float, cz: Float,
        c: Int, r: Int, cover: Int, half: Int,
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
        val steep = ((0.78f - nz) / 0.12f).coerceIn(0f, 1f)
        fun natural(): Int {
            var base = blend(p.valley, p.meadow, h, p.meadowFromM)
            base = blend(base, p.alpine, h, p.alpineFromM)
            base = mix(base, p.rock, steep)
            if (h > p.snowFromM && nz > 0.7f) base = blend(base, p.snow, h, p.snowFromM + 75)
            return base
        }
        val base = when (if (cover == 0) null else Cover.entries[cover - 1]) {
            null, Cover.GRASS -> natural()
            Cover.FARMLAND -> mix(p.fields[(((c / 3) * 31 + (r / 3) * 17) and 0x7fffffff) % p.fields.size], p.rock, steep * 0.6f)
            Cover.FOREST -> mix(p.forest, p.rock, steep * 0.5f)
            Cover.WATER -> p.water
            Cover.ICE -> p.snow
            Cover.ROCK -> p.rock
            Cover.SCREE -> p.scree
            Cover.SAND -> p.sand
            Cover.WETLAND -> p.wetland
            Cover.TOWN -> p.town
            Cover.INDUSTRY -> p.industry
        }
        val light = if (cover == Cover.WATER.ordinal + 1) 0.95f else AMBIENT + DIFFUSE * max(0f, nx * SUN_X + ny * SUN_Y + nz * SUN_Z)
        val seed = c * 7919 + r * 104729 + half
        val jitter = 1f + ((seed * 1103515245 + 12345) ushr 16 and 0xff) / 255f * 0.08f - 0.04f
        return shade(base, light * jitter)
    }

    companion object {
        const val ROAD_STEP_M = 15.0
        const val ROAD_HALF_WIDTH_M = 6f
        const val ROAD_LIFT_M = 2.5f
        const val MAP_ROAD_LIFT_M = 1.2f
        const val WATER_LIFT_M = 0.8f
        const val RIBBON_STEP_M = 25f
        const val MAX_MAP_RIBBON_TRIANGLES = 60_000
        const val MAX_BUILDINGS = 2500
        const val BUILDING_RANGE_M = 900f
        const val BUILDING_SINK_M = 3f
        const val MAX_TREES = 60_000
        private val LEAFY_TREE = 0xFF4E7A35.toInt()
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

/** Distance (m) from a scene point to the route, from samples every 25 m in a coarse grid. */
private class RouteProximity(scene: Landscape, route: Route) {
    private val buckets = HashMap<Long, MutableList<Float>>()

    init {
        var d = 0.0
        while (d <= route.lengthM) {
            val p = route.at(d)
            val x = scene.x(p.lon); val y = scene.y(p.lat)
            buckets.getOrPut(key(cell(x), cell(y))) { ArrayList() }.apply { add(x); add(y) }
            d += 25.0
        }
    }

    private fun cell(v: Float) = floor(v / BUCKET_M).toInt()
    private fun key(cx: Int, cy: Int) = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)

    fun distance(x: Float, y: Float): Float {
        var best = Float.MAX_VALUE
        val cx = cell(x); val cy = cell(y)
        for (dx in -2..2) for (dy in -2..2) {
            val list = buckets[key(cx + dx, cy + dy)] ?: continue
            for (i in 0 until list.size step 2) {
                val ex = list[i] - x; val ey = list[i + 1] - y
                best = minOf(best, ex * ex + ey * ey)
            }
        }
        return sqrt(best)
    }

    private companion object { const val BUCKET_M = 500f }
}
