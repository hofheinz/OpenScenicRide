// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.route

import java.util.Locale

/**
 * The public BRouter server (brouter.de, OpenStreetMap data, no account or key): a route
 * through points as GPX with elevations. It stops a request after a few seconds of computing,
 * which in practice limits one request to roughly 100 km, and answers HTTP 403 "Please, retry
 * later!" to clients that ask too often (seen after about ten quick requests).
 */
object BRouter {
    const val URL = "https://brouter.de/brouter"

    /** Bike profiles offered by the public server (all checked to answer, 8 December 2026). */
    enum class Profile(val id: String, val title: String) {
        ROAD("fastbike", "Road bike"),
        QUIET("safety", "Quiet roads"),
        TOURING("trekking", "Touring"),
    }

    /**
     * The address of the route through [points] (latitude, longitude). The "|" between the
     * points is written %7C: Java's URI parser rejects a bare "|" (build 18 failed on it).
     */
    fun url(points: List<Pair<Double, Double>>, profile: Profile = Profile.ROAD, base: String = URL): String {
        require(points.size >= 2) { "a route needs at least two points" }
        val lonlats = points.joinToString("%7C") { (lat, lon) -> String.format(Locale.US, "%.5f,%.5f", lon, lat) }
        return "$base?lonlats=$lonlats&profile=${profile.id}&alternativeidx=0&format=gpx"
    }

    /** A plain explanation of an error text BRouter sent instead of a route. */
    fun explain(body: String?): String {
        val text = body?.trim().orEmpty()
        return when {
            text.contains("watchdog", ignoreCase = true) ->
                "the route is too long for the public BRouter server (about 100 km at most); add points in between or plan it in parts"
            text.contains("retry later", ignoreCase = true) ->
                "the public BRouter server is busy or wants fewer requests; try again in a minute"
            text.contains("datafile", ignoreCase = true) && text.contains("not found", ignoreCase = true) ->
                "BRouter has no map data where a point lies (at sea?); put the points on land, near a road"
            text.contains("not mapped", ignoreCase = true) || text.contains("no track found", ignoreCase = true) ->
                "BRouter found no road near one of the points; put the points on or near a road"
            text.isEmpty() -> "BRouter sent no route"
            else -> "BRouter: " + text.take(160)
        }
    }
}
