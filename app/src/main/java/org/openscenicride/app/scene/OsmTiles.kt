// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.scene

import org.openscenicride.app.util.Json
import org.openscenicride.app.util.arr
import kotlin.math.cos
import kotlin.math.floor

/**
 * OpenStreetMap features for the landscape, from OpenFreeMap's vector tiles (OpenMapTiles
 * schema; no account or key, the same tiles the app's maps use). Two sets of tiles:
 *  - area tiles over the whole box (zoom ≤ 13, at most [MAX_AREA_TILES]): ground cover,
 *    water, rivers, and the bigger roads when there are no detail tiles;
 *  - detail tiles at zoom 14 along the route (within [CORRIDOR_M]): buildings, all roads and
 *    tracks, railways, streams. Skipped when the route needs more than [MAX_DETAIL_TILES].
 * Tunnels are left out (they would lie on the mountain). The fetching is passed in, so this
 * stays plain Kotlin and the JVM preview uses the very same code.
 */
class OsmTiles(private val template: String) {

    fun url(z: Int, x: Int, y: Int): String =
        template.replace("{z}", z.toString()).replace("{x}", x.toString()).replace("{y}", y.toString())

    /** Tiles to fetch for a box and a route path (latitude, longitude): area tiles first. */
    data class Plan(val areaZoom: Int, val area: List<Pair<Int, Int>>, val detail: List<Pair<Int, Int>>) {
        val count get() = area.size + detail.size
    }

    companion object {
        /** OpenFreeMap's TileJSON; its "tiles" entry names the current data version. */
        const val TILEJSON_URL = "https://tiles.openfreemap.org/planet"
        const val DETAIL_ZOOM = 14
        const val MAX_AREA_TILES = 36
        const val MAX_DETAIL_TILES = 100
        const val CORRIDOR_M = 700.0
        const val CREDIT = "Map: OpenFreeMap, © OpenMapTiles, © OpenStreetMap contributors"
        private const val DEFAULT_BUILDING_M = 8f

        /** The tile address template from OpenFreeMap's TileJSON. */
        fun templateFrom(tileJson: String): String {
            @Suppress("UNCHECKED_CAST")
            val root = Json.parse(tileJson) as? Map<String, Any?> ?: error("TileJSON is not an object")
            return root.arr("tiles")?.firstOrNull() as? String ?: error("TileJSON has no tiles")
        }

        fun plan(west: Double, south: Double, east: Double, north: Double, path: List<Pair<Double, Double>>): Plan {
            val z = Heightmap.zoomFor(west, south, east, north, maxZoom = 13, maxTiles = MAX_AREA_TILES)
            val area = Heightmap.tilesFor(west, south, east, north, z)
            val detail = LinkedHashSet<Pair<Int, Int>>()
            if (path.isNotEmpty()) {
                val midLat = path.map { it.first }.average()
                val dLat = CORRIDOR_M / 111_195.0
                val dLon = CORRIDOR_M / (111_195.0 * cos(Math.toRadians(midLat)))
                for ((lat, lon) in path) {
                    val x0 = floor(Heightmap.tileX(lon - dLon, DETAIL_ZOOM)).toInt(); val x1 = floor(Heightmap.tileX(lon + dLon, DETAIL_ZOOM)).toInt()
                    val y0 = floor(Heightmap.tileY(lat + dLat, DETAIL_ZOOM)).toInt(); val y1 = floor(Heightmap.tileY(lat - dLat, DETAIL_ZOOM)).toInt()
                    for (x in x0..x1) for (y in y0..y1) detail.add(x to y)
                    if (detail.size > MAX_DETAIL_TILES) break
                }
            }
            return Plan(z, area, if (detail.size > MAX_DETAIL_TILES) emptyList() else detail.toList())
        }

        /**
         * Reads the decoded tiles of a [plan] into map features inside the box. [tiles] maps
         * (zoom, x, y) to the decoded tile; missing tiles are skipped.
         */
        fun features(
            plan: Plan,
            tiles: Map<Triple<Int, Int, Int>, VectorTile>,
            west: Double, south: Double, east: Double, north: Double,
        ): MapFeatures {
            val areas = ArrayList<MapFeatures.Area>()
            val lines = ArrayList<MapFeatures.Line>()
            val buildings = ArrayList<MapFeatures.Building>()
            val hasDetail = plan.detail.isNotEmpty()
            fun inBox(lon: Double, lat: Double) = lon in west..east && lat in south..north

            fun read(z: Int, x: Int, y: Int, detail: Boolean) {
                val tile = tiles[Triple(z, x, y)] ?: return
                fun coords(part: IntArray, extent: Int): DoubleArray {
                    val out = DoubleArray(part.size)
                    for (i in part.indices step 2) {
                        out[i] = Heightmap.lonOfTileX(x + part[i].toDouble() / extent, z)
                        out[i + 1] = Heightmap.latOfTileY(y + part[i + 1].toDouble() / extent, z)
                    }
                    return out
                }
                fun addLine(kind: LineKind, f: VectorTile.Feature, extent: Int) {
                    for (part in f.geometry) {
                        val c = coords(part, extent)
                        // Keep only stretches inside the box.
                        var start = -1
                        for (i in 0..c.size step 2) {
                            val inside = i < c.size && inBox(c[i], c[i + 1])
                            if (inside && start < 0) start = i
                            if (!inside && start >= 0) {
                                if (i - start >= 4) lines.add(MapFeatures.Line(kind, c.copyOfRange(start, i)))
                                start = -1
                            }
                        }
                    }
                }
                if (!detail) {
                    tile.layer("landcover")?.let { l ->
                        for (f in l.features) if (f.type == VectorTile.POLYGON) {
                            val cover = when (f.string("class")) {
                                "wood" -> Cover.FOREST
                                "grass" -> Cover.GRASS
                                "farmland" -> Cover.FARMLAND
                                "rock" -> if (f.string("subclass") == "scree") Cover.SCREE else Cover.ROCK
                                "ice" -> Cover.ICE
                                "sand" -> Cover.SAND
                                "wetland" -> Cover.WETLAND
                                else -> null
                            } ?: continue
                            areas.add(MapFeatures.Area(cover, f.geometry.map { coords(it, l.extent) }))
                        }
                    }
                    tile.layer("landuse")?.let { l ->
                        for (f in l.features) if (f.type == VectorTile.POLYGON) {
                            val cover = when (f.string("class")) {
                                "residential", "suburb", "quarter", "neighbourhood", "school", "hospital", "university",
                                "college", "kindergarten", "library", "theatre", "stadium", "bus_station" -> Cover.TOWN
                                "commercial", "retail", "industrial", "railway", "garages", "military" -> Cover.INDUSTRY
                                "quarry" -> Cover.ROCK
                                "cemetery", "playground" -> Cover.GRASS
                                else -> null
                            } ?: continue
                            areas.add(MapFeatures.Area(cover, f.geometry.map { coords(it, l.extent) }))
                        }
                    }
                    tile.layer("water")?.let { l ->
                        for (f in l.features) if (f.type == VectorTile.POLYGON) {
                            if (f.string("class") == "swimming_pool" || f.string("brunnel") == "tunnel") continue
                            areas.add(MapFeatures.Area(Cover.WATER, f.geometry.map { coords(it, l.extent) }))
                        }
                    }
                }
                tile.layer("waterway")?.let { l ->
                    for (f in l.features) if (f.type == VectorTile.LINE && f.string("brunnel") != "tunnel") {
                        val kind = when (f.string("class")) {
                            "river", "canal" -> if (!detail) LineKind.RIVER else null
                            "stream" -> if (detail) LineKind.STREAM else null
                            else -> null
                        } ?: continue
                        addLine(kind, f, l.extent)
                    }
                }
                if (detail || !hasDetail) {
                    tile.layer("transportation")?.let { l ->
                        for (f in l.features) if (f.type == VectorTile.LINE && f.string("brunnel") != "tunnel") {
                            val kind = when (f.string("class")) {
                                "motorway", "trunk", "primary" -> LineKind.MAJOR_ROAD
                                "secondary", "tertiary" -> LineKind.ROAD
                                "minor", "service" -> if (detail) LineKind.MINOR_ROAD else null
                                "track" -> if (detail) LineKind.TRACK else null
                                "rail" -> if (f.string("subclass") == "rail") LineKind.RAIL else null
                                else -> null
                            } ?: continue
                            addLine(kind, f, l.extent)
                        }
                    }
                }
                if (detail) {
                    tile.layer("building")?.let { l ->
                        for (f in l.features) if (f.type == VectorTile.POLYGON) {
                            val h = f.number("render_height")?.toFloat() ?: DEFAULT_BUILDING_M
                            val min = f.number("render_min_height")?.toFloat() ?: 0f
                            // Outer rings only (holes are rare in buildings and cost a lot to draw).
                            for (ring in f.geometry) {
                                if (ring.size < 8 || signedArea(ring) <= 0) continue
                                val c = coords(ring, l.extent)
                                if (inBox(c[0], c[1])) buildings.add(MapFeatures.Building(c, h.coerceIn(3f, 300f), min.coerceAtLeast(0f)))
                            }
                        }
                    }
                }
            }
            for ((x, y) in plan.area) read(plan.areaZoom, x, y, detail = false)
            for ((x, y) in plan.detail) read(DETAIL_ZOOM, x, y, detail = true)
            return MapFeatures(areas, lines, buildings)
        }

        /**
         * Twice the signed area of a ring in tile coordinates (the surveyor's formula, y down).
         * The vector tile specification makes outer rings positive and holes negative.
         */
        internal fun signedArea(ring: IntArray): Long {
            var s = 0L
            for (i in 0 until ring.size - 2 step 2) {
                s += ring[i].toLong() * ring[i + 3] - ring[i + 2].toLong() * ring[i + 1]
            }
            return s
        }
    }
}
