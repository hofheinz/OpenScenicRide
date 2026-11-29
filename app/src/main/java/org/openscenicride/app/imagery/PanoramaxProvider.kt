// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import org.openscenicride.app.util.Json
import org.openscenicride.app.util.arr
import org.openscenicride.app.util.num
import org.openscenicride.app.util.obj
import org.openscenicride.app.util.str
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale

/**
 * Panoramax, the open, federated street-level photo commons. No key needed. Searches go to
 * the federated catalogue, which knows the pictures of all Panoramax instances; the photos
 * themselves stay on the instance that hosts them. The API follows STAC: a search returns a
 * GeoJSON FeatureCollection of pictures.
 */
class PanoramaxProvider(
    private val userAgent: String,
    private val baseUrl: String = DEFAULT_BASE_URL,
) : ImageryProvider {

    override val name: String = NAME

    override fun search(box: GeoBox, limit: Int): List<StreetImage> {
        val bbox = listOf(box.west, box.south, box.east, box.north)
            .joinToString(",") { String.format(Locale.US, "%.6f", it) }
        val url = URI("$baseUrl/search?bbox=$bbox&limit=$limit").toURL()
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept", "application/geo+json, application/json")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("Panoramax answered HTTP $code")
            val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return parseSearch(text)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val NAME = "Panoramax"
        const val DEFAULT_BASE_URL = "https://api.panoramax.xyz/api"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000

        /** Turns a /search response into photos; features it cannot use are skipped. */
        fun parseSearch(text: String): List<StreetImage> {
            @Suppress("UNCHECKED_CAST")
            val root = Json.parse(text) as? Map<String, Any?> ?: throw Json.JsonException("not a JSON object")
            val features = root.arr("features") ?: return emptyList()
            return features.mapNotNull { parseFeature(it) }
        }

        private fun parseFeature(feature: Any?): StreetImage? {
            @Suppress("UNCHECKED_CAST")
            val f = feature as? Map<String, Any?> ?: return null
            val id = f.str("id") ?: return null
            val coordinates = f.obj("geometry")?.arr("coordinates") ?: return null
            val lon = (coordinates.getOrNull(0) as? Number)?.toDouble() ?: return null
            val lat = (coordinates.getOrNull(1) as? Number)?.toDouble() ?: return null
            val props = f.obj("properties") ?: emptyMap()
            val fieldOfView = props.obj("pers:interior_orientation")?.num("field_of_view")
            val assets = f.obj("assets")
            fun asset(name: String) = assets?.obj(name)?.str("href")

            var producer: String? = null
            var host: String? = null
            for (p in f.arr("providers").orEmpty()) {
                @Suppress("UNCHECKED_CAST")
                val provider = p as? Map<String, Any?> ?: continue
                val roles = provider.arr("roles").orEmpty()
                val providerName = provider.str("name")
                if ("producer" in roles && producer == null) producer = providerName
                if ("host" in roles && host == null) host = providerName
            }
            return StreetImage(
                id = id,
                lat = lat,
                lon = lon,
                azimuthDeg = props.num("view:azimuth"),
                isPanorama = fieldOfView != null && fieldOfView >= 359.0,
                capturedAt = props.str("datetime"),
                sequenceId = f.str("collection"),
                thumbUrl = asset("thumb"),
                sdUrl = asset("sd"),
                hdUrl = asset("hd"),
                license = props.str("license"),
                producer = producer ?: props.str("geovisio:producer"),
                host = host,
                source = NAME,
            )
        }
    }
}
