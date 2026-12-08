// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.scene

import org.junit.Assume.assumeTrue
import org.junit.Test
import org.openscenicride.app.route.Climb
import org.openscenicride.app.route.Route
import org.openscenicride.app.sim.World
import java.io.File
import java.net.URI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Not a test: a preview of the landscape for people. With the environment variable
 * OSR_PREVIEW_DIR set, it loads the famous climbs from BRouter and their terrain from the
 * Terrain Tiles (network needed), runs the app's own [Landscape] and [Renderer] for a few
 * places along each climb and writes PNGs there, drawn with java.awt instead of Android's
 * Canvas.drawVertices (a plain scan-line
 * fill, see [PixelImage]). Without the variable it is skipped, so CI never touches the network.
 *
 *     OSR_PREVIEW_DIR=/tmp/preview ./gradlew testReleaseUnitTest --tests '*LandscapePreview*'
 *
 * OSR_PREVIEW_CLIMB picks climbs by name, OSR_PREVIEW_WORLD a world (EARTH, MOON, MARS, STORM),
 * and OSR_PREVIEW_GPX renders a GPX file (absolute path) instead of the climbs.
 */
class LandscapePreview {
    @Test
    fun climbs() {
        val dir = System.getenv("OSR_PREVIEW_DIR")
        assumeTrue("OSR_PREVIEW_DIR not set", !dir.isNullOrBlank())
        val out = File(dir!!).apply { mkdirs() }
        val only = System.getenv("OSR_PREVIEW_CLIMB")
        val world = System.getenv("OSR_PREVIEW_WORLD")?.let { World.valueOf(it) } ?: World.EARTH
        System.getenv("OSR_PREVIEW_GPX")?.let { path ->
            val f = File(path)
            preview(Route.fromGpx(f.readBytes(), f.nameWithoutExtension), f.nameWithoutExtension, world, out)
            return
        }
        for (climb in Climb.ALL) {
            if (only != null && !climb.name.contains(only, ignoreCase = true)) continue
            val gpx = URI(climb.brouterUrl()).toURL().readBytes()
            preview(Route.fromGpx(gpx, climb.name), climb.name, world, out)
        }
    }

    private fun preview(route: Route, name: String, world: World, out: File) {
        val map = terrainFor(route)
        val scene = Landscape(map, route, Palette.of(world))
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        println("PREVIEW $name: ${map.cols}x${map.rows}, heights ${map.heights.min()}..${map.heights.max()}, ${scene.count} triangles")
        for (f in listOf(0.02, 0.25, 0.5, 0.75, 0.98)) {
            val img = render(scene, route.lengthM * f, 960, 540)
            File(out, "$slug-${(f * 100).toInt()}.png").writeBytes(img.toPng())
        }
    }

    /** As MainViewModel.terrainFor, with java.awt decoding (PNG rows read without premultiplying). */
    private fun terrainFor(route: Route): Heightmap {
        val path = route.pathPoints(800)
        val midLat = path.map { it.first }.average()
        val dLat = 3000 / 111_195.0
        val dLon = 3000 / (111_195.0 * cos(Math.toRadians(midLat)))
        val west = path.minOf { it.second } - dLon; val east = path.maxOf { it.second } + dLon
        val south = path.minOf { it.first } - dLat; val north = path.maxOf { it.first } + dLat
        val z = Heightmap.zoomFor(west, south, east, north)
        val tiles = Heightmap.tilesFor(west, south, east, north, z).associateWith { (x, y) ->
            val cache = File(System.getProperty("java.io.tmpdir"), "osr-terrain/$z-$x-$y.png")
            if (!cache.isFile) { cache.parentFile.mkdirs(); cache.writeBytes(URI(TerrainTiles.url(z, x, y)).toURL().readBytes()) }
            val img = PixelImage.readPng(cache.readBytes())
            FloatArray(Heightmap.TILE_SIZE * Heightmap.TILE_SIZE) { Heightmap.terrarium(img.argb[it]) }
        }
        val widthM = (east - west) * 111_195.0 * cos(Math.toRadians(midLat))
        val heightM = (north - south) * 111_195.0
        val cols = (widthM / 70).toInt().coerceIn(40, 220)
        val rows = (heightM / 70).toInt().coerceIn(40, 220)
        return Heightmap.fromTiles(z, tiles, west, south, east, north, cols, rows)
    }

    /** One frame as LandscapeView draws it (heading over ±60 m, chase camera, rider marker). */
    private fun render(scene: Landscape, progress: Double, w: Int, h: Int): PixelImage {
        val route = scene.route
        val a = route.at(progress - 60); val b = route.at(progress + 60)
        var hx = scene.x(b.lon) - scene.x(a.lon); var hy = scene.y(b.lat) - scene.y(a.lat)
        val l = sqrt(hx * hx + hy * hy).coerceAtLeast(1e-3f); hx /= l; hy /= l
        val p = route.at(progress)
        val px = scene.x(p.lon); val py = scene.y(p.lat)
        val pz = scene.groundAt(px, py) + Landscape.ROAD_LIFT_M
        val renderer = Renderer()
        val cam = Renderer.chaseCamera(px, py, pz, hx, hy, scene::groundAt, w.toFloat() / h)
        renderer.render(scene, cam, w, h, listOf(Marker(px, py, pz, hx, hy, scene.palette.rider)))
        val img = PixelImage(w, h)
        for (y in 0 until h) {
            val c = Landscape.mix(scene.palette.skyTop, scene.palette.skyHorizon, y / (h * 0.55f))
            for (x in 0 until w) img.argb[y * w + x] = c
        }
        for (t in 0 until renderer.vertexCount / 3) {
            val v = t * 3
            img.fillTriangle(
                renderer.xy[v * 2], renderer.xy[v * 2 + 1], renderer.xy[v * 2 + 2], renderer.xy[v * 2 + 3],
                renderer.xy[v * 2 + 4], renderer.xy[v * 2 + 5], renderer.rgba[v],
            )
        }
        return img
    }
}
