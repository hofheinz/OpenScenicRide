// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import org.openscenicride.app.util.Http
import org.openscenicride.app.util.Json
import org.openscenicride.app.util.arr
import org.openscenicride.app.util.num
import org.openscenicride.app.util.obj
import org.openscenicride.app.util.str
import java.net.URLEncoder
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
        return parseSearch(Http.get("$baseUrl/search?bbox=$bbox&limit=$limit", userAgent, ACCEPT))
    }

    /** What the catalogue says about a sequence; any field may be missing. */
    data class SequenceInfo(
        val lengthKm: Double?,
        val photoCount: Int?,
        val keys: Set<String>,
        /** Where the whole sequence lies (the collection's spatial extent), if given. */
        val extent: GeoBox? = null,
    )

    /**
     * A sequence's metadata (`/collections/<id>`, a STAC collection, as the web viewer fetches it).
     * Panoramax servers add `geovisio:length_km` and `stats:items.count`; whether the federated
     * catalogue keeps them is unverified, hence all optional, and [SequenceInfo.keys] for the log.
     */
    fun sequenceInfo(sequenceId: String): SequenceInfo {
        val id = URLEncoder.encode(sequenceId, "UTF-8")
        return parseSequenceInfo(Http.get("$baseUrl/collections/$id", userAgent, ACCEPT))
    }

    /**
     * The photos of one sequence, at most [limit], in no promised order; only those inside
     * [box] when given (a sequence can span a country, or be a collection of scattered photos).
     */
    override fun sequence(sequenceId: String, limit: Int, box: GeoBox?): List<StreetImage> {
        val id = URLEncoder.encode(sequenceId, "UTF-8")
        val area = box?.let {
            "&bbox=" + listOf(it.west, it.south, it.east, it.north).joinToString(",") { v -> String.format(Locale.US, "%.6f", v) }
        } ?: ""
        return parseSearch(Http.get("$baseUrl/search?collections=$id$area&limit=$limit", userAgent, ACCEPT))
    }

    companion object {
        const val NAME = "Panoramax"
        const val DEFAULT_BASE_URL = "https://api.panoramax.xyz/api"
        private const val ACCEPT = "application/geo+json, application/json"

        fun parseSequenceInfo(text: String): SequenceInfo {
            @Suppress("UNCHECKED_CAST")
            val root = Json.parse(text) as? Map<String, Any?> ?: throw Json.JsonException("not a JSON object")
            val props = root.obj("properties") ?: emptyMap()
            val lengthKm = root.num("geovisio:length_km") ?: props.num("geovisio:length_km")
            val count = (root.obj("stats:items") ?: props.obj("stats:items"))?.num("count")
            // STAC: "extent": {"spatial": {"bbox": [[west, south, east, north]]}, …}
            val bbox = (root.obj("extent")?.obj("spatial")?.arr("bbox")?.firstOrNull() as? List<*>)
                ?.mapNotNull { (it as? Number)?.toDouble() }
            val extent = bbox?.takeIf { it.size >= 4 }?.let { GeoBox(it[0], it[1], it[2], it[3]) }
            return SequenceInfo(lengthKm?.takeIf { it > 0 }, count?.toInt(), root.keys, extent)
        }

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
            val sd = asset("sd")
            return StreetImage(
                id = id,
                lat = lat,
                lon = lon,
                azimuthDeg = props.num("view:azimuth"),
                isPanorama = fieldOfView != null && fieldOfView >= 359.0,
                capturedAt = props.str("datetime"),
                sequenceId = f.str("collection"),
                thumbUrl = asset("thumb"),
                sdUrl = sd,
                hdUrl = asset("hd"),
                license = props.str("license"),
                producer = producer ?: props.str("geovisio:producer"),
                // The federated catalogue does not always name the host; the photo URL does.
                host = host ?: sd?.let { runCatching { java.net.URI(it).host }.getOrNull() },
                source = NAME,
                rank = props.num("geovisio:rank_in_collection")?.toInt(),
            )
        }
    }
}
