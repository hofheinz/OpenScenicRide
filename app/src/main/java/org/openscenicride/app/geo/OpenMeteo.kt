// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.geo

import org.openscenicride.app.util.Http
import org.openscenicride.app.util.HttpStatusException
import org.openscenicride.app.util.Json
import org.openscenicride.app.util.arr
import org.openscenicride.app.util.num
import org.openscenicride.app.util.str
import java.net.URLEncoder
import java.util.Locale

/**
 * Open-Meteo's free services, no key needed: place search (GeoNames data) and terrain elevation
 * (Copernicus DEM GLO-90, 90 m). Their terms ask for credit to Open-Meteo and, for elevation,
 * to the Copernicus programme; [ELEVATION_CREDIT] is shown with routes that use it.
 */
class OpenMeteo(private val userAgent: String) {

    data class Place(val name: String, val lat: Double, val lon: Double, val detail: String)

    /** The best match for [query], or null when nothing matches. */
    fun findPlace(query: String): Place? {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        return parsePlaces(Http.get("$GEOCODING_URL?name=$q&count=5&format=json", userAgent)).firstOrNull()
    }

    /**
     * Terrain elevation in metres for each point (lat, lon); null where there is no data.
     * Open-Meteo's free tier limits calls per minute and counts each point, so ask for few points
     * (see [sampleForElevation]) and wait and retry when it answers 429 (too many requests).
     */
    fun elevations(points: List<Pair<Double, Double>>, onWait: (seconds: Long) -> Unit = {}): List<Double?> =
        points.chunked(MAX_POINTS_PER_REQUEST).flatMap { chunk ->
            val lats = chunk.joinToString(",") { String.format(Locale.US, "%.6f", it.first) }
            val lons = chunk.joinToString(",") { String.format(Locale.US, "%.6f", it.second) }
            val values = getWithRetry("$ELEVATION_URL?latitude=$lats&longitude=$lons", onWait).let(::parseElevations)
            if (values.size != chunk.size) throw Json.JsonException("expected ${chunk.size} elevations, got ${values.size}")
            values
        }

    private fun getWithRetry(url: String, onWait: (seconds: Long) -> Unit): String {
        var attempt = 0
        while (true) {
            try {
                return Http.get(url, userAgent)
            } catch (e: HttpStatusException) {
                val retryable = e.code == 429 || e.code >= 500
                if (!retryable || attempt >= RETRY_WAITS_S.size) throw e
                val wait = (e.retryAfterS ?: RETRY_WAITS_S[attempt]).coerceIn(1, 60)
                onWait(wait)
                Thread.sleep(wait * 1000)
                attempt++
            }
        }
    }

    companion object {
        const val GEOCODING_URL = "https://geocoding-api.open-meteo.com/v1/search"
        const val ELEVATION_URL = "https://api.open-meteo.com/v1/elevation"
        const val MAX_POINTS_PER_REQUEST = 100
        const val ELEVATION_CREDIT = "Elevation: Copernicus DEM GLO-90 via Open-Meteo.com"
        private val RETRY_WAITS_S = longArrayOf(5, 15, 30)

        /** The elevation model has 90 m cells, so a point every 90 m is all it can tell apart. */
        const val ELEVATION_SPACING_M = 90.0

        /**
         * Indices of [path] worth asking an elevation for: the first, the last, and one every
         * [spacingM] metres along the way. The points in between get interpolated elevations.
         */
        fun sampleForElevation(path: List<Pair<Double, Double>>, spacingM: Double = ELEVATION_SPACING_M): List<Int> {
            if (path.size <= 2) return path.indices.toList()
            val picked = arrayListOf(0)
            var sinceLast = 0.0
            for (i in 1 until path.size - 1) {
                sinceLast += org.openscenicride.app.route.Route.distance(path[i - 1].first, path[i - 1].second, path[i].first, path[i].second)
                if (sinceLast >= spacingM) {
                    picked.add(i)
                    sinceLast = 0.0
                }
            }
            picked.add(path.size - 1)
            return picked
        }

        fun parsePlaces(text: String): List<Place> {
            @Suppress("UNCHECKED_CAST")
            val root = Json.parse(text) as? Map<String, Any?> ?: return emptyList()
            return root.arr("results").orEmpty().mapNotNull { r ->
                @Suppress("UNCHECKED_CAST")
                val m = r as? Map<String, Any?> ?: return@mapNotNull null
                val lat = m.num("latitude") ?: return@mapNotNull null
                val lon = m.num("longitude") ?: return@mapNotNull null
                val name = m.str("name") ?: return@mapNotNull null
                val detail = listOfNotNull(m.str("admin1"), m.str("country")).distinct().joinToString(", ")
                Place(name, lat, lon, detail)
            }
        }

        fun parseElevations(text: String): List<Double?> {
            @Suppress("UNCHECKED_CAST")
            val root = Json.parse(text) as? Map<String, Any?> ?: throw Json.JsonException("not a JSON object")
            val list = root.arr("elevation") ?: throw Json.JsonException("no elevation in the answer")
            return list.map { (it as? Number)?.toDouble()?.takeIf { e -> e.isFinite() } }
        }
    }
}
