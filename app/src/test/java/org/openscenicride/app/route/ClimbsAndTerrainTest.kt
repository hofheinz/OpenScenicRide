// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openscenicride.app.scene.Camera
import org.openscenicride.app.scene.Heightmap
import org.openscenicride.app.scene.Landscape
import org.openscenicride.app.scene.Palette
import org.openscenicride.app.scene.Renderer
import org.openscenicride.app.sim.World
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ClimbsAndTerrainTest {
    @Test
    fun brouterUrlsAskForRoadBikeGpx() {
        val url = Climb.ALL.first().brouterUrl()
        assertEquals("https://brouter.de/brouter?lonlats=6.03350,45.05630%7C6.07020,45.09210&profile=fastbike&alternativeidx=0&format=gpx", url)
        // What failed in build 18: the address must be one Java's URI parser (used by Http) accepts,
        // and the server must still see the "|".
        for (climb in Climb.ALL) {
            val uri = java.net.URI(climb.brouterUrl())
            assertTrue(uri.query.contains("|"))
            uri.toURL()
        }
        assertTrue(Climb.ALL.all { it.averagePercent in 4.0..10.0 })
    }

    @Test
    fun terrariumPixelsDecode() {
        // 1000 m: 33768 = 131 * 256 + 232.
        assertEquals(1000f, Heightmap.terrarium((0xff shl 24) or (131 shl 16) or (232 shl 8)), 0.01f)
        assertEquals(-32768f, Heightmap.terrarium(0), 0.01f)
    }

    @Test
    fun tileMathRoundTrips() {
        val z = 12
        val x = Heightmap.tileX(6.05, z); val y = Heightmap.tileY(45.07, z)
        assertEquals(6.05, Heightmap.lonOfTileX(x, z), 1e-9)
        assertEquals(45.07, Heightmap.latOfTileY(y, z), 1e-9)
        // A 10 km box at zoom 12 needs a few tiles; zoomFor keeps it within the limit.
        val tiles = Heightmap.tilesFor(6.0, 45.02, 6.13, 45.11, 12)
        assertTrue(tiles.size in 4..9)
        assertTrue(Heightmap.tilesFor(5.0, 44.0, 7.0, 46.0, Heightmap.zoomFor(5.0, 44.0, 7.0, 46.0)).size <= 16)
    }

    private fun slope(): Heightmap {
        // Rising 10 m per column to the east.
        val cols = 20; val rows = 20
        return Heightmap(8.0, 50.0, 8.02, 50.02, cols, rows, FloatArray(cols * rows) { (it % cols) * 10f })
    }

    @Test
    fun heightmapsInterpolateAndSurviveStorage() {
        val map = slope()
        assertEquals(95.0, map.heightAt(50.01, 8.0 + 0.02 * 9.5 / 19), 1e-3)
        val out = ByteArrayOutputStream().also { map.write(it) }
        val back = Heightmap.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(map.heightAt(50.013, 8.007), back.heightAt(50.013, 8.007), 1e-6)
    }

    @Test
    fun theSceneFacesUpAndTheRendererDrawsWhatIsAhead() {
        val map = slope()
        val route = Route.fromPoints("East", List(30) { GeoPoint(50.01, 8.002 + it * 0.0005, null) })
        val scene = Landscape(map, route, Palette.of(World.EARTH))
        assertEquals((map.cols - 1) * (map.rows - 1) * 2, scene.terrainCount)
        assertTrue(scene.count > scene.terrainCount) // the road
        // Terrain triangles are counter-clockwise from above (normals up).
        val t = scene.triangles
        val cross = (t[3] - t[0]) * (t[7] - t[1]) - (t[4] - t[1]) * (t[6] - t[0])
        assertTrue(cross > 0)
        // Looking east from above the west edge: much is drawn; looking at the sky: nothing.
        val r = Renderer()
        val x0 = scene.x(8.001); val y0 = scene.y(50.01)
        r.render(scene, Camera(x0, y0, 400f, x0 + 500, y0, 0f), 320, 200)
        assertTrue("${r.vertexCount}", r.vertexCount > 300)
        r.render(scene, Camera(x0, y0, 400f, x0 + 1, y0, 2000f), 320, 200)
        assertEquals(0, r.vertexCount)
    }
}
