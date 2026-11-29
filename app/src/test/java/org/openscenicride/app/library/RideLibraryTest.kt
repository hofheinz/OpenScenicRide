// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openscenicride.app.imagery.PanoramaxProvider
import org.openscenicride.app.imagery.StreetImage
import org.openscenicride.app.imagery.Sequences
import org.openscenicride.app.route.GeoPoint
import org.openscenicride.app.route.GpxWriter
import org.openscenicride.app.route.Route
import java.io.File
import java.nio.file.Files

class RideLibraryTest {

    private fun gpx(n: Int): ByteArray =
        GpxWriter.write("Ride $n", null, List(20) { GeoPoint(50.0 + it * 0.0001 + n * 0.01, 8.0, 200.0) }).toByteArray()

    private fun details(n: Int) = RideLibrary.Details("Ride $n", RideLibrary.SOURCE_FILE, 2000.0, 10.0)

    private fun photo(i: Int) = StreetImage("p$i", 50.0 + i * 0.0001, 8.0, 0.0, true, "2024-08-08T10:00:0${i % 10}Z",
        "seq", null, "https://x/$i/sd.jpg", null, "CC-BY-SA-4.0", null, "host", PanoramaxProvider.NAME, i)

    private fun newLibrary(max: Int = 3): Pair<RideLibrary, File> {
        val dir = Files.createTempDirectory("rides").toFile()
        return RideLibrary(dir, maxHistory = max) to dir
    }

    @Test
    fun recordsRidesMostRecentFirst() {
        val (lib, dir) = newLibrary()
        lib.record(gpx(1), null, details(1), now = 1000)
        lib.record(gpx(2), List(5) { photo(it) }, details(2), now = 2000)
        val list = lib.list()
        assertEquals(listOf("Ride 2", "Ride 1"), list.map { it.details.name })
        assertEquals(5, list[0].photoCount)
        assertEquals(0, list[1].photoCount)
        assertTrue(list[0].sizeBytes > 0)
        assertEquals(5, lib.photos(list[0].id)!!.size)
        assertTrue(lib.gpx(list[1].id)!!.contentEquals(gpx(1)))
        dir.deleteRecursively()
    }

    @Test
    fun recordingTheSameRideAgainKeepsOneEntryAndItsFavourite() {
        val (lib, dir) = newLibrary()
        val first = lib.record(gpx(1), null, details(1), now = 1000)
        lib.setFavorite(first.id, true)
        lib.record(gpx(1), null, details(1), now = 5000)
        val list = lib.list()
        assertEquals(1, list.size)
        assertTrue(list[0].favorite)
        assertEquals(1000, list[0].createdAt)
        assertEquals(5000, list[0].lastUsedAt)
        dir.deleteRecursively()
    }

    @Test
    fun historyIsPrunedButFavouritesStay() {
        val (lib, dir) = newLibrary(max = 3)
        val fav = lib.record(gpx(0), null, details(0), now = 0)
        lib.setFavorite(fav.id, true)
        for (n in 1..6) lib.record(gpx(n), null, details(n), now = n * 1000L)
        val list = lib.list()
        // 3 most recent non-favourites + the favourite, however old.
        assertEquals(listOf("Ride 6", "Ride 5", "Ride 4", "Ride 0"), list.map { it.details.name })
        lib.clearHistory()
        assertEquals(listOf("Ride 0"), lib.list().map { it.details.name })
        lib.delete(fav.id)
        assertTrue(lib.list().isEmpty())
        dir.deleteRecursively()
    }

    @Test
    fun touchAndDetailsSurvive() {
        val (lib, dir) = newLibrary()
        val d = RideLibrary.Details(
            "Photo ride near X", RideLibrary.SOURCE_PANORAMAX, 11000.0, 55.0, sequenceId = "seq-1", place = "X",
            capturedOn = "2024-08-08", travel = "BIKE", typicalSpeedKmh = 18.5, panoramaShare = 1.0,
        )
        val e = lib.record(gpx(1), null, d, now = 10)
        lib.touch(e.id, now = 99)
        val back = lib.list().single()
        assertEquals(d, back.details)
        assertEquals(99, back.lastUsedAt)
        assertFalse(back.favorite)
        assertNull(lib.photos(e.id))
        lib.savePhotos(e.id, listOf(photo(1)))
        assertEquals(1, lib.list().single().photoCount)
        dir.deleteRecursively()
    }

    @Test
    fun travelSpeedSeparatesWalksRidesAndMotorways() {
        fun drive(kmh: Double) = List(40) { i ->
            // A photo every 10 s along a line due north.
            val metres = kmh / 3.6 * 10 * i
            StreetImage("x$i", 50.0 + metres / 111_195.0, 8.0, 0.0, false,
                java.time.Instant.ofEpochSecond(1_700_000_000L + i * 10L).toString(), "s", null, null, null, null, null, null, "P")
        }
        assertEquals(Sequences.Travel.FOOT, Sequences.Travel.of(Sequences.typicalSpeedKmh(drive(5.0))))
        assertEquals(Sequences.Travel.BIKE, Sequences.Travel.of(Sequences.typicalSpeedKmh(drive(20.0))))
        assertEquals(Sequences.Travel.ROAD, Sequences.Travel.of(Sequences.typicalSpeedKmh(drive(60.0))))
        assertEquals(Sequences.Travel.FAST_ROAD, Sequences.Travel.of(Sequences.typicalSpeedKmh(drive(110.0))))
        assertEquals(20.0, Sequences.typicalSpeedKmh(drive(20.0))!!, 0.5)
        assertTrue(Sequences.RoadFilter.NO_FAST_ROADS.accepts(Sequences.Travel.ROAD))
        assertFalse(Sequences.RoadFilter.NO_FAST_ROADS.accepts(Sequences.Travel.FAST_ROAD))
        assertFalse(Sequences.RoadFilter.BIKE_AND_FOOT.accepts(Sequences.Travel.UNKNOWN))
    }

    @Test
    fun routePreviewFramesUseNearbyPhotos() {
        val route = Route.fromPoints("North", List(101) { GeoPoint(50.0 + it * 0.00009, 8.0) })
        // Photos only along the first half, every 10 m, looking north.
        val photos = List(50) { photo(it).copy(lat = 50.0 + it * 0.00009, azimuthDeg = 0.0, isPanorama = false) }
        val frames = Sequences.framesAlongRoute(route, photos, spacingM = 30.0)
        assertTrue(frames.isNotEmpty())
        assertTrue(frames.all { it.distanceM < 520.0 })
        assertEquals(0.0, frames.first().headingDeg, 1.0)
    }

    @Test
    fun offlinePhotosReplaceOnlinePhotosWhenKept() {
        val (lib, dir) = newLibrary()
        val photos = List(4) { photo(it) }
        val e = lib.record(gpx(1), photos, details(1), now = 1)
        assertNull(lib.offlinePhotos(e.id, photos))
        // Two of four kept; the index is written last.
        lib.saveOfflinePhoto(e.id, "p0", byteArrayOf(1, 2, 3))
        lib.saveOfflinePhoto(e.id, "p2", byteArrayOf(4, 5))
        assertNull(lib.offlinePhotos(e.id, photos)) // no index yet: a half-finished save counts as none
        lib.saveOfflineIndex(e.id, mapOf("p0" to 10.0, "p2" to 95.5))
        val offline = lib.offlinePhotos(e.id, photos)!!
        assertEquals(listOf("p0", "p2"), offline.map { it.id })
        assertTrue(offline.all { it.sdUrl!!.startsWith("file:") && !it.isPanorama })
        assertEquals(95.5, offline[1].azimuthDeg!!, 0.0)
        val entry = lib.list().single()
        assertEquals(2, entry.offlineCount)
        assertEquals(5L, entry.offlineBytes)
        lib.deleteOffline(e.id)
        assertNull(lib.offlinePhotos(e.id, photos))
        assertEquals(0, lib.list().single().offlineCount)
        dir.deleteRecursively()
    }
}
