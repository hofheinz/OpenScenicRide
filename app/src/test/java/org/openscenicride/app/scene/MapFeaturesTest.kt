// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openscenicride.app.route.GeoPoint
import org.openscenicride.app.route.Route
import org.openscenicride.app.sim.World
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/** Vector tiles in, map features out, and the landscape built from them. */
class MapFeaturesTest {

    // ---------------------------------------------------------------- a tiny protobuf writer

    private class Pb {
        val out = ByteArrayOutputStream()
        fun varint(v: Long) { var x = v; while (x >= 0x80 || x < 0) { out.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }; out.write(x.toInt()) }
        fun key(field: Int, wire: Int) = varint((field shl 3 or wire).toLong())
        fun bytes(field: Int, b: ByteArray) { key(field, 2); varint(b.size.toLong()); out.write(b) }
        fun string(field: Int, s: String) = bytes(field, s.toByteArray())
        fun uint(field: Int, v: Long) { key(field, 0); varint(v) }
        fun packed(field: Int, values: List<Int>) { val p = Pb(); values.forEach { p.varint(it.toLong() and 0xffffffffL) }; bytes(field, p.out.toByteArray()) }
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun zz(n: Int) = (n shl 1) xor (n shr 31)

    /** Geometry commands for rings or lines given as absolute points; rings get ClosePath. */
    private fun geometry(parts: List<List<Pair<Int, Int>>>, close: Boolean): List<Int> {
        val cmds = ArrayList<Int>()
        var cx = 0; var cy = 0
        for (part in parts) {
            cmds.add(1 or (1 shl 3)); cmds.add(zz(part[0].first - cx)); cmds.add(zz(part[0].second - cy))
            cx = part[0].first; cy = part[0].second
            val rest = part.drop(1)
            cmds.add(2 or (rest.size shl 3))
            for ((x, y) in rest) { cmds.add(zz(x - cx)); cmds.add(zz(y - cy)); cx = x; cy = y }
            if (close) cmds.add(7 or (1 shl 3))
        }
        return cmds
    }

    private class F(val type: Int, val tags: Map<String, String>, val geometry: List<Int>)

    private fun layer(name: String, features: List<F>): ByteArray {
        val keys = features.flatMap { it.tags.keys }.distinct()
        val values = features.flatMap { it.tags.values }.distinct()
        val l = Pb()
        l.uint(15, 2)
        l.string(1, name)
        for (f in features) {
            val p = Pb()
            p.packed(2, f.tags.flatMap { (k, v) -> listOf(keys.indexOf(k), values.indexOf(v)) })
            p.uint(3, f.type.toLong())
            p.packed(4, f.geometry)
            l.bytes(2, p.toByteArray())
        }
        keys.forEach { l.string(3, it) }
        values.forEach { v -> l.bytes(4, Pb().apply { string(1, v) }.toByteArray()) }
        l.uint(5, 4096)
        return l.toByteArray()
    }

    private fun tile(vararg layers: ByteArray): ByteArray = Pb().apply { layers.forEach { bytes(3, it) } }.toByteArray()

    // Outer rings clockwise on screen (positive area), holes the other way, as the specification says.
    private val outer = listOf(0 to 0, 4096 to 0, 4096 to 4096, 0 to 4096)
    private val hole = listOf(1024 to 1024, 1024 to 3072, 3072 to 3072, 3072 to 1024)

    private fun sampleTile(): ByteArray = tile(
        layer("landcover", listOf(F(VectorTile.POLYGON, mapOf("class" to "wood"), geometry(listOf(outer, hole), close = true)))),
        layer("water", listOf(F(VectorTile.POLYGON, mapOf("class" to "lake"), geometry(listOf(listOf(0 to 0, 1000 to 0, 1000 to 1000, 0 to 1000)), close = true)))),
        layer(
            "transportation",
            listOf(
                F(VectorTile.LINE, mapOf("class" to "primary"), geometry(listOf(listOf(0 to 2048, 4096 to 2048)), close = false)),
                F(VectorTile.LINE, mapOf("class" to "primary", "brunnel" to "tunnel"), geometry(listOf(listOf(0 to 100, 4096 to 100)), close = false)),
                F(VectorTile.LINE, mapOf("class" to "path"), geometry(listOf(listOf(0 to 300, 4096 to 300)), close = false)),
            ),
        ),
        layer(
            "building",
            listOf(F(VectorTile.POLYGON, mapOf("class" to "x"), geometry(listOf(listOf(2000 to 2000, 2100 to 2000, 2100 to 2100, 2000 to 2100)), close = true))),
        ),
    )

    // --------------------------------------------------------------------------------- tests

    @Test
    fun decodesLayersTagsAndGeometryAlsoGzipped() {
        val raw = sampleTile()
        val gz = ByteArrayOutputStream().also { GZIPOutputStream(it).use { g -> g.write(raw) } }.toByteArray()
        for (bytes in listOf(raw, gz)) {
            val t = VectorTile.decode(bytes)
            val lc = t.layer("landcover")!!
            assertEquals(4096, lc.extent)
            val f = lc.features.single()
            assertEquals(VectorTile.POLYGON, f.type)
            assertEquals("wood", f.string("class"))
            assertEquals(2, f.geometry.size)
            // ClosePath repeats the first point.
            assertEquals(listOf(0, 0, 4096, 0, 4096, 4096, 0, 4096, 0, 0), f.geometry[0].toList())
            assertTrue(OsmTiles.signedArea(f.geometry[0]) > 0)
            assertTrue(OsmTiles.signedArea(f.geometry[1]) < 0)
            assertEquals(3, t.layer("transportation")!!.features.size)
        }
        assertNull(VectorTile.decode(raw, setOf("water")).layer("landcover"))
    }

    private val z = 14
    private val tx = 8466
    private val ty = 5868
    private val west = Heightmap.lonOfTileX(tx.toDouble(), z)
    private val east = Heightmap.lonOfTileX(tx + 1.0, z)
    private val north = Heightmap.latOfTileY(ty.toDouble(), z)
    private val south = Heightmap.latOfTileY(ty + 1.0, z)

    private fun featuresOfSample(): MapFeatures {
        // The sample as both an area tile and a detail tile of the same place.
        val plan = OsmTiles.Plan(z, listOf(tx to ty), listOf(tx to ty))
        val decoded = VectorTile.decode(sampleTile())
        return OsmTiles.features(plan, mapOf(Triple(z, tx, ty) to decoded, Triple(OsmTiles.DETAIL_ZOOM, tx, ty) to decoded), west, south, east, north)
    }

    @Test
    fun readsOpenMapTilesClassesAndLeavesOutTunnelsAndPaths() {
        val f = featuresOfSample()
        assertEquals(setOf(Cover.FOREST, Cover.WATER), f.areas.map { it.cover }.toSet())
        val forest = f.areas.first { it.cover == Cover.FOREST }
        assertEquals(west, forest.rings[0][0], 1e-9)
        assertEquals(north, forest.rings[0][1], 1e-9)
        // Only the primary road (from the detail tile): no tunnel, no footpath.
        assertEquals(listOf(LineKind.MAJOR_ROAD), f.lines.map { it.kind })
        assertEquals(1, f.buildings.size)
        assertEquals(8f, f.buildings[0].heightM)
    }

    @Test
    fun plansDetailTilesAlongTheRouteOnly() {
        val lat = (south + north) / 2; val lon = (west + east) / 2
        val plan = OsmTiles.plan(lon - 0.05, lat - 0.05, lon + 0.05, lat + 0.05, listOf(lat to lon))
        assertTrue(plan.detail.contains(tx to ty))
        assertTrue(plan.detail.size <= 9)
        assertTrue(plan.area.size <= OsmTiles.MAX_AREA_TILES)
        // A route far longer than the detail budget gets area tiles only.
        val long = List(400) { (lat + it * 0.01) to lon }
        assertTrue(OsmTiles.plan(lon - 0.05, lat, lon + 0.05, lat + 4.0, long).detail.isEmpty())
    }

    @Test
    fun templateComesFromTileJson() {
        val json = """{"tilejson":"3.0.0","tiles":["https://tiles.openfreemap.org/planet/20261122_124456_pt/{z}/{x}/{y}.pbf"]}"""
        val osm = OsmTiles(OsmTiles.templateFrom(json))
        assertEquals("https://tiles.openfreemap.org/planet/20261122_124456_pt/14/8466/5868.pbf", osm.url(14, 8466, 5868))
    }

    @Test
    fun savedFeaturesReadBack() {
        val f = featuresOfSample()
        val bytes = ByteArrayOutputStream().also { f.write(it) }.toByteArray()
        val back = MapFeatures.read(ByteArrayInputStream(bytes))
        assertEquals(f.areas.map { it.cover }, back.areas.map { it.cover })
        assertEquals(f.areas[0].rings[0][2], back.areas[0].rings[0][2], 1e-5)
        assertEquals(f.lines.size, back.lines.size)
        assertEquals(f.buildings[0].heightM, back.buildings[0].heightM)
    }

    private fun flatScene(features: MapFeatures?, world: World = World.EARTH): Landscape {
        val cols = 41; val rows = 41
        val map = Heightmap(west, south, east, north, cols, rows, FloatArray(cols * rows) { 300f })
        val lat = (south + north) / 2
        val route = Route.fromPoints("r", listOf(GeoPoint(lat, west + (east - west) * 0.1, 300.0), GeoPoint(lat, west + (east - west) * 0.9, 300.0)))
        return Landscape(map, route, Palette.of(world), features)
    }

    @Test
    fun coverFillsTheForestButNotItsHoleAndWaterWins() {
        val scene = flatScene(featuresOfSample())
        val w = scene.map.cols - 1
        fun at(fx: Double, fyFromNorth: Double): Int {
            val c = (fx * w).toInt(); val r = ((1 - fyFromNorth) * (scene.map.rows - 1)).toInt()
            return scene.cover[r * w + c].toInt()
        }
        assertEquals(Cover.FOREST.ordinal + 1, at(0.9, 0.1))   // forest, outside the hole
        assertEquals(0, at(0.5, 0.5))                           // inside the hole: unmapped
        assertEquals(Cover.WATER.ordinal + 1, at(0.1, 0.1))     // the lake lies over the forest
        assertTrue(scene.routeFrom > scene.terrainCount)        // the primary road
        assertEquals(1, scene.buildingCount)
        assertEquals(10, scene.buildingTriangles[0])            // 4 walls × 2 + roof 2
        assertTrue(scene.treeCount > 0)
    }

    @Test
    fun moonAndNoMapIgnoreTheMap() {
        val moon = flatScene(featuresOfSample(), World.MOON)
        assertTrue(moon.cover.all { it.toInt() == 0 })
        assertEquals(moon.terrainCount, moon.routeFrom)
        assertEquals(0, moon.buildingCount)
        val plain = flatScene(null)
        assertEquals(plain.terrainCount, plain.routeFrom)
        assertNotNull(plain.triangles)
    }
}
