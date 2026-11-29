// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import org.openscenicride.app.util.Json
import org.openscenicride.app.util.Http
import org.openscenicride.app.util.HttpStatusException
import org.openscenicride.app.util.arr
import org.openscenicride.app.util.str
import java.util.Locale

/**
 * KartaView (formerly OpenStreetCam): open street photos, CC BY-SA 4.0, mostly from phones on
 * car dashboards. Its 1.0 API needs no key. Used as the OpenStreetMap iD editor uses it
 * (modules/services/kartaview.ts): `POST <api>/1.0/list/nearby-photos/` with the
 * form fields `ipp` (page size, at most 1000), `page`, `bbTopLeft` ("lat,lon" of the north-west
 * corner) and `bbBottomRight`; the answer's `currentPageItems` hold the photos, numbers as
 * strings. A photo's `name` is a storage path; `kartaview.org/storageN/…` is served from
 * `storageN.openstreetcam.org/…`.
 *
 * The API moved: `kartaview.org/1.0/…` answers 404 since about October 2026 (KartaView issue
 * openstreetcam.org#407); KartaView's own fix for iD (iD pull request 13294, November 2026)
 * uses `https://api.kartaview.org`. Both are tried, the new one first, and the one that
 * answers is remembered. Photo addresses are unchanged.
 *
 * There is no keyless call for one sequence that iD relies on, so [sequence] pages through
 * the area and keeps that sequence's photos. Ids get a "kartaview:" prefix so they can never
 * clash with Panoramax ids in caches and the ride library.
 */
class KartaViewProvider(
    private val userAgent: String,
    /** API addresses to try, in order (after the one that worked last). */
    private val baseUrls: List<String> = API_BASE_URLS,
) : ImageryProvider {

    override val name: String = NAME

    override fun search(box: GeoBox, limit: Int): List<StreetImage> =
        page(box, limit.coerceIn(1, MAX_PAGE_SIZE), 1)

    override fun sequence(sequenceId: String, limit: Int, box: GeoBox?): List<StreetImage> {
        val area = box ?: error("KartaView sequences are loaded by area")
        val wanted = prefixed(rawId(sequenceId))
        val found = ArrayList<StreetImage>()
        for (p in 1..MAX_PAGES) {
            val items = page(area, MAX_PAGE_SIZE, p)
            items.filterTo(found) { it.sequenceId == wanted }
            if (items.size < MAX_PAGE_SIZE || found.size >= limit) break
        }
        return found.take(limit)
    }

    private fun page(box: GeoBox, size: Int, page: Int): List<StreetImage> {
        fun f(v: Double) = String.format(Locale.US, "%.6f", v)
        val form = mapOf(
            "ipp" to size.toString(),
            "page" to page.toString(),
            "bbTopLeft" to "${f(box.north)},${f(box.west)}",
            "bbBottomRight" to "${f(box.south)},${f(box.east)}",
        )
        val order = (listOfNotNull(workingBase) + baseUrls).distinct()
        var first: Exception? = null // reported if all fail: the preferred address's error
        for (base in order) {
            try {
                val photos = parseNearby(Http.postForm("$base/1.0/list/nearby-photos/", form, userAgent))
                workingBase = base
                return photos
            } catch (e: HttpStatusException) {
                // 404: the API is not (or no longer) at this address; others: try the next one too.
                if (first == null) first = e
            } catch (e: javax.net.ssl.SSLException) {
                // A certificate for another name, as on an old KartaView host.
                if (first == null) first = e
            }
        }
        throw first ?: java.io.IOException("KartaView: no API address to try")
    }

    companion object {
        const val NAME = "KartaView"
        val API_BASE_URLS = listOf("https://api.kartaview.org", "https://kartaview.org")

        /** The API address that answered last, shared by all instances. */
        @Volatile
        private var workingBase: String? = null
        const val LICENSE = "CC-BY-SA-4.0"
        private const val PREFIX = "kartaview:"
        private const val MAX_PAGE_SIZE = 1000
        private const val MAX_PAGES = 20

        fun prefixed(id: String) = PREFIX + id
        fun rawId(id: String) = id.removePrefix(PREFIX)

        /** The photo address for a storage path, as iD builds it. */
        fun photoUrl(path: String): String =
            ("https://kartaview.org/" + path.trimStart('/'))
                .replace(Regex("^https://kartaview\\.org/storage(\\d+)/"), "https://storage$1.openstreetcam.org/")

        /**
         * Other addresses of a KartaView photo, for when its storage server fails (KartaView
         * issues openstreetcam.org#398, #399, #406): the website's redirect to the same file, and
         * the large thumbnail ("lth") instead of the full photo ("proc").
         */
        fun alternatives(url: String): List<String> {
            val m = Regex("^https://storage(\\d+)\\.openstreetcam\\.org/(.+)$").find(url) ?: return emptyList()
            val (n, path) = m.destructured
            return listOfNotNull(
                "https://kartaview.org/storage$n/$path",
                if ("/proc/" in path) "https://storage$n.openstreetcam.org/" + path.replace("/proc/", "/lth/") else null,
            )
        }

        /** "2017-09-24 23:58:07" (no time zone) becomes ISO "2017-09-24T23:58:07". */
        private fun isoDate(s: String?): String? = s?.trim()?.takeIf { it.isNotEmpty() }?.replaceFirst(' ', 'T')

        fun parseNearby(text: String): List<StreetImage> {
            @Suppress("UNCHECKED_CAST")
            val root = Json.parse(text) as? Map<String, Any?> ?: throw Json.JsonException("not a JSON object")
            // KartaView reports errors inside an HTTP 200 answer, in "status" ("600" means fine).
            @Suppress("UNCHECKED_CAST")
            val status = root["status"] as? Map<String, Any?>
            val apiCode = status?.get("apiCode")?.toString()?.removeSuffix(".0")
            if (root["currentPageItems"] == null && apiCode != null && apiCode != "600") {
                throw java.io.IOException("KartaView answered $apiCode: ${status["apiMessage"] ?: "no message"}")
            }
            return root.arr("currentPageItems").orEmpty().mapNotNull { item ->
                @Suppress("UNCHECKED_CAST")
                val m = item as? Map<String, Any?> ?: return@mapNotNull null
                fun num(key: String) = (m[key] as? Number)?.toDouble() ?: (m[key] as? String)?.trim()?.toDoubleOrNull()
                val id = m.str("id") ?: num("id")?.toLong()?.toString() ?: return@mapNotNull null
                val lat = num("lat") ?: return@mapNotNull null
                val lon = num("lng") ?: return@mapNotNull null
                val path = m.str("name") ?: return@mapNotNull null
                val sequence = m.str("sequence_id") ?: num("sequence_id")?.toLong()?.toString()
                StreetImage(
                    id = prefixed(id),
                    lat = lat,
                    lon = lon,
                    azimuthDeg = num("heading"),
                    isPanorama = false,
                    capturedAt = isoDate(m.str("shot_date") ?: m.str("date_added")),
                    sequenceId = sequence?.let(::prefixed),
                    thumbUrl = m.str("th_name")?.let(::photoUrl),
                    sdUrl = photoUrl(path),
                    hdUrl = null,
                    license = LICENSE,
                    producer = m.str("username"),
                    host = "kartaview.org",
                    source = NAME,
                    rank = num("sequence_index")?.toInt(),
                )
            }
        }
    }
}
