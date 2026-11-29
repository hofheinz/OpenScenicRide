// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import org.openscenicride.app.route.Route
import org.openscenicride.app.util.Json
import org.openscenicride.app.util.arr
import org.openscenicride.app.util.num
import org.openscenicride.app.util.str
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * How well a route is covered by street-level photos. A point of the route counts as covered
 * when a photo lies within [MATCH_RADIUS_M]; it counts as covered *facing forward* when that
 * photo is a 360° panorama or looks within [FORWARD_TOLERANCE_DEG] of the direction of travel,
 * which is what the ride player needs.
 */
object PhotoCoverage {

    const val SAMPLE_SPACING_M = 20.0
    const val MATCH_RADIUS_M = 20.0
    const val FORWARD_TOLERANCE_DEG = 60.0
    private const val M_PER_DEG = 111_195.0

    /** The boxes to search: the route cut into [chunkM] pieces, each widened by [marginM]. */
    fun queryBoxes(route: Route, chunkM: Double = 250.0, marginM: Double = 30.0): List<GeoBox> {
        val boxes = ArrayList<GeoBox>()
        var start = 0.0
        while (start < route.lengthM) {
            val end = min(start + chunkM, route.lengthM)
            var west = Double.MAX_VALUE
            var south = Double.MAX_VALUE
            var east = -Double.MAX_VALUE
            var north = -Double.MAX_VALUE
            var d = start
            while (true) {
                val p = route.at(d)
                west = min(west, p.lon)
                east = max(east, p.lon)
                south = min(south, p.lat)
                north = max(north, p.lat)
                if (d >= end) break
                d = min(d + 10.0, end)
            }
            val dLat = marginM / M_PER_DEG
            val dLon = marginM / (M_PER_DEG * cos(Math.toRadians((south + north) / 2)))
            boxes.add(GeoBox(west - dLon, south - dLat, east + dLon, north + dLat))
            start = end
        }
        return boxes
    }

    class Report(
        /** Covered by any photo, one entry every [SAMPLE_SPACING_M] metres from the start. */
        val covered: BooleanArray,
        /** Covered by a photo usable for riding in the route's direction. */
        val coveredForward: BooleanArray,
        /** Photos within [MATCH_RADIUS_M] of the route. */
        val nearbyCount: Int,
        val panoramaCount: Int,
        val oldest: String?,
        val newest: String?,
        val licenses: Map<String, Int>,
        val hosts: Map<String, Int>,
        /** Nearby photos by service (Panoramax, KartaView). */
        val sources: Map<String, Int> = emptyMap(),
    ) {
        val coveredFraction: Double get() = fraction(covered)
        val forwardFraction: Double get() = fraction(coveredForward)

        /** Share of each kilometre covered facing forward, for the log. */
        fun forwardPerKm(): List<Double> {
            val perKm = (1000.0 / SAMPLE_SPACING_M).toInt()
            return coveredForward.toList().chunked(perKm).map { chunk -> chunk.count { it }.toDouble() / chunk.size }
        }

        private fun fraction(a: BooleanArray) = if (a.isEmpty()) 0.0 else a.count { it }.toDouble() / a.size
    }

    fun analyse(route: Route, images: Collection<StreetImage>): Report {
        val unique = images.distinctBy { it.id }
        val samples = (route.lengthM / SAMPLE_SPACING_M).toInt() + 1
        val covered = BooleanArray(samples)
        val forward = BooleanArray(samples)
        val nearby = HashSet<String>()
        if (unique.isEmpty()) return Report(covered, forward, 0, 0, null, null, emptyMap(), emptyMap())

        // Grid of roughly MATCH_RADIUS_M cells, so each sample only looks at its neighbours.
        val midLat = route.at(route.lengthM / 2).lat
        val cellLat = MATCH_RADIUS_M / M_PER_DEG
        val cellLon = MATCH_RADIUS_M / (M_PER_DEG * cos(Math.toRadians(midLat)))
        fun key(ix: Long, iy: Long) = (ix shl 32) xor (iy and 0xffffffffL)
        val grid = HashMap<Long, MutableList<StreetImage>>()
        for (img in unique) {
            grid.getOrPut(key(floor(img.lon / cellLon).toLong(), floor(img.lat / cellLat).toLong())) { ArrayList() }.add(img)
        }

        for (i in 0 until samples) {
            val p = route.at(min(i * SAMPLE_SPACING_M, route.lengthM))
            val ix = floor(p.lon / cellLon).toLong()
            val iy = floor(p.lat / cellLat).toLong()
            for (dx in -1L..1L) {
                for (dy in -1L..1L) {
                    for (img in grid[key(ix + dx, iy + dy)] ?: continue) {
                        if (distanceM(p.lat, p.lon, img.lat, img.lon) > MATCH_RADIUS_M) continue
                        covered[i] = true
                        nearby.add(img.id)
                        if (facesForward(img, p.headingDeg)) forward[i] = true
                    }
                }
            }
        }

        val near = unique.filter { it.id in nearby }
        val dates = near.mapNotNull { it.capturedAt?.take(10) }.sorted()
        return Report(
            covered = covered,
            coveredForward = forward,
            nearbyCount = near.size,
            panoramaCount = near.count { it.isPanorama },
            oldest = dates.firstOrNull(),
            newest = dates.lastOrNull(),
            licenses = near.groupingBy { it.license ?: "unknown" }.eachCount(),
            hosts = near.groupingBy { it.host ?: "unknown" }.eachCount(),
            sources = near.groupingBy { it.source }.eachCount(),
        )
    }

    fun facesForward(image: StreetImage, headingDeg: Double): Boolean {
        if (image.isPanorama) return true
        val azimuth = image.azimuthDeg ?: return false
        return angleBetween(azimuth, headingDeg) <= FORWARD_TOLERANCE_DEG
    }

    /** Smallest angle between two directions, 0 to 180 degrees. */
    fun angleBetween(a: Double, b: Double): Double {
        val d = abs(((a - b) % 360.0 + 360.0) % 360.0)
        return if (d > 180.0) 360.0 - d else d
    }

    /** Short-distance approximation, plenty for tens of metres. */
    private fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val x = (lon2 - lon1) * M_PER_DEG * cos(Math.toRadians((lat1 + lat2) / 2))
        val y = (lat2 - lat1) * M_PER_DEG
        return sqrt(x * x + y * y)
    }

    // ------------------------------------------------------------------------- cache file

    /** The photos found for a route, so the search does not run again after a restart. */
    fun toJson(routeKey: String, images: Collection<StreetImage>): String = Json.write(
        mapOf(
            "version" to 1,
            "routeKey" to routeKey,
            "images" to images.map {
                mapOf(
                    "id" to it.id, "lat" to it.lat, "lon" to it.lon, "azimuth" to it.azimuthDeg,
                    "panorama" to it.isPanorama, "capturedAt" to it.capturedAt, "sequence" to it.sequenceId,
                    "thumb" to it.thumbUrl, "sd" to it.sdUrl, "hd" to it.hdUrl, "license" to it.license,
                    "producer" to it.producer, "host" to it.host, "source" to it.source, "rank" to it.rank,
                )
            },
        ),
    )

    /** The cached photos, or null when the file belongs to another route or cannot be read. */
    fun fromJson(text: String, routeKey: String): List<StreetImage>? {
        @Suppress("UNCHECKED_CAST")
        val root = runCatching { Json.parse(text) as? Map<String, Any?> }.getOrNull() ?: return null
        if (root.str("routeKey") != routeKey) return null
        return root.arr("images").orEmpty().mapNotNull { item ->
            @Suppress("UNCHECKED_CAST")
            val m = item as? Map<String, Any?> ?: return@mapNotNull null
            StreetImage(
                id = m.str("id") ?: return@mapNotNull null,
                lat = m.num("lat") ?: return@mapNotNull null,
                lon = m.num("lon") ?: return@mapNotNull null,
                azimuthDeg = m.num("azimuth"),
                isPanorama = m["panorama"] == true,
                capturedAt = m.str("capturedAt"),
                sequenceId = m.str("sequence"),
                thumbUrl = m.str("thumb"),
                sdUrl = m.str("sd"),
                hdUrl = m.str("hd"),
                license = m.str("license"),
                producer = m.str("producer"),
                host = m.str("host"),
                source = m.str("source") ?: PanoramaxProvider.NAME,
                rank = m.num("rank")?.toInt(),
            )
        }
    }
}
