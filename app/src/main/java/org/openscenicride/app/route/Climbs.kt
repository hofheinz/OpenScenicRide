// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.route

import java.util.Locale

/**
 * Famous climbs to ride as a landscape: the road comes from BRouter (OpenStreetMap data), the
 * terrain from open elevation data. Start and summit are approximate (within a few hundred
 * metres, from the climbs' well-known places); [classicKm] and [classicGainM] are the usual
 * figures, to notice when BRouter takes another road.
 */
data class Climb(
    val name: String,
    val from: String,
    val country: String,
    val startLat: Double, val startLon: Double,
    val summitLat: Double, val summitLon: Double,
    val classicKm: Double,
    val classicGainM: Int,
) {
    val averagePercent: Double get() = classicGainM / (classicKm * 10)

    /**
     * BRouter's route for it as GPX: the "fastbike" profile keeps to roads. The "|" between the
     * points is written %7C: Java's URI parser rejects a bare "|" (build 18 failed on it).
     */
    fun brouterUrl(base: String = BROUTER_URL): String = String.format(
        Locale.US, "%s?lonlats=%.5f,%.5f%%7C%.5f,%.5f&profile=fastbike&alternativeidx=0&format=gpx",
        base, startLon, startLat, summitLon, summitLat,
    )

    companion object {
        const val BROUTER_URL = "https://brouter.de/brouter"

        val ALL = listOf(
            Climb("Alpe d'Huez", "Le Bourg-d'Oisans", "France", 45.0563, 6.0335, 45.0921, 6.0702, 13.8, 1071),
            Climb("Mont Ventoux", "Bédoin", "France", 44.1245, 5.1795, 44.1740, 5.2786, 21.5, 1610),
            Climb("Col du Tourmalet", "Luz-Saint-Sauveur", "France", 42.8720, -0.0030, 42.9085, 0.1455, 19.0, 1404),
            Climb("Col du Galibier", "Valloire", "France", 45.1655, 6.4290, 45.0641, 6.4077, 18.1, 1245),
            Climb("Passo dello Stelvio", "Prato allo Stelvio", "Italy", 46.6190, 10.5940, 46.5287, 10.4530, 24.3, 1808),
            Climb("Gotthard Pass", "Airolo", "Switzerland", 46.5290, 8.6100, 46.5590, 8.5620, 12.9, 930),
            Climb("Klausen Pass", "Linthal", "Switzerland", 46.9236, 8.9976, 46.8689, 8.8547, 23.0, 1290),
        )
    }
}
