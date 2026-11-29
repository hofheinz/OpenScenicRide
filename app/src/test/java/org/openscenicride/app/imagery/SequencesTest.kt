// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openscenicride.app.geo.OpenMeteo
import org.openscenicride.app.route.GeoPoint
import org.openscenicride.app.route.Gpx
import org.openscenicride.app.route.GpxWriter
import org.openscenicride.app.route.Route

class SequencesTest {

    private fun photo(id: String, seq: String, lat: Double, lon: Double, time: String?, rank: Int? = null, pano: Boolean = false) =
        StreetImage(id, lat, lon, 0.0, pano, time, seq, null, "https://pano.example.org/$id/sd.jpg", null,
            "CC-BY-SA-4.0", null, null, PanoramaxProvider.NAME, rank)

    /** A drive due north, one photo every ~5.6 m, two photos per second. */
    private fun drive(seq: String, count: Int, startLat: Double = 50.0, gapAfter: Int? = null): List<StreetImage> =
        List(count) { i ->
            val jump = if (gapAfter != null && i > gapAfter) 0.01 else 0.0 // ~1.1 km jump
            val second = i / 2
            photo("$seq-$i", seq, startLat + i * 0.00005 + jump, 8.0, String.format("2025-07-06T10:%02d:%02d+02:00", second / 60, second % 60))
        }

    @Test
    fun ordersByTimeAndChainsPhotosOfTheSameSecond() {
        val photos = drive("a", 40)
        val shuffled = photos.shuffled(java.util.Random(4))
        assertEquals(photos.map { it.id }, Sequences.order(shuffled).map { it.id })
    }

    @Test
    fun ordersByRankWhenGiven() {
        val photos = List(10) { photo("r$it", "r", 50.0 + it * 0.0001, 8.0, null, rank = it) }
        assertEquals(photos.map { it.id }, Sequences.order(photos.reversed()).map { it.id })
    }

    @Test
    fun summarisesSequencesLongestFirst() {
        val photos = drive("short", 50) + drive("long", 400, startLat = 50.01)
        val summaries = Sequences.summarise(photos.shuffled(java.util.Random(1)), 50.0, 8.0)
        assertEquals(listOf("long", "short"), summaries.map { it.id })
        assertEquals(399 * 5.56, summaries[0].lengthSeenM, 10.0)
        assertEquals(400, summaries[0].photosSeen)
        assertEquals("2025-07-06", summaries[0].firstDate)
        assertEquals(0.0, summaries[1].distanceFromCentreM, 1.0)
    }

    @Test
    fun ridePathTakesTheLongestStretchAndThinsIt() {
        // 100 photos, then a 1.1 km jump, then 300 more: the second stretch is longer.
        val ordered = Sequences.order(drive("g", 400, gapAfter = 99))
        val path = Sequences.ridePath(ordered, spacingM = 15.0)
        assertTrue(path.first().first > 50.005) // starts after the jump
        val length = path.zipWithNext { a, b -> Route.distance(a.first, a.second, b.first, b.second) }
        assertTrue(length.dropLast(1).all { it >= 15.0 - 1e-6 })
        assertEquals(299 * 5.56, length.sum(), 10.0)
    }

    @Test
    fun discoveryBoxesTileTheSquare() {
        val boxes = Sequences.discoveryBoxes(47.37, 8.54, radiusM = 6000.0, cellM = 1500.0)
        assertEquals(64, boxes.size)
        val west = boxes.minOf { it.west }
        val east = boxes.maxOf { it.east }
        assertEquals(12_000.0, Route.distance(47.37, west, 47.37, east), 30.0)
    }

    @Test
    fun builtRouteSurvivesGpxRoundTrip() {
        val path = Sequences.ridePath(Sequences.order(drive("x", 300)))
        val points = path.mapIndexed { i, (lat, lon) -> GeoPoint(lat, lon, 200.0 + i * 0.5) }
        val gpx = GpxWriter.write("Ride <along> \"x\" & more", "Photos: Panoramax", points)
        val parsed = Gpx.parse(gpx.byteInputStream())
        assertEquals("Ride <along> \"x\" & more", parsed.name)
        assertEquals(points.size, parsed.points.size)
        assertEquals(points.last().ele!!, parsed.points.last().ele!!, 0.05)
        val route = Route.fromGpx(gpx.toByteArray(), "unused")
        assertTrue(route.lengthM > 1500)
    }

    @Test
    fun parsesOpenMeteoAnswers() {
        val places = OpenMeteo.parsePlaces(
            """{"results":[{"id":2657896,"name":"Zürich","latitude":47.36667,"longitude":8.55,
               "country":"Switzerland","admin1":"Zurich"}],"generationtime_ms":0.6}""",
        )
        assertEquals(OpenMeteo.Place("Zürich", 47.36667, 8.55, "Zurich, Switzerland"), places.single())
        assertEquals(0, OpenMeteo.parsePlaces("""{"generationtime_ms":0.4}""").size)
        assertEquals(listOf(412.0, null, 3.5), OpenMeteo.parseElevations("""{"elevation":[412.0,null,3.5]}"""))
    }

    @Test
    fun panoramaxHostFallsBackToThePhotoUrl() {
        val json = """{"features":[{"id":"p","collection":"s","geometry":{"coordinates":[8.0,50.0]},
            "properties":{"geovisio:rank_in_collection":7},
            "assets":{"sd":{"href":"https://panoramax.openstreetmap.fr/derivates/aa/sd.jpg"}}}]}"""
        val img = PanoramaxProvider.parseSearch(json).single()
        assertEquals("panoramax.openstreetmap.fr", img.host)
        assertEquals(7, img.rank)
    }

    @Test
    fun sparseSamplesStillGiveAUsefulLengthEstimate() {
        // A 5.5 km drive (1000 photos ~5.6 m apart), of which the area search saw every 60th
        // photo: ~330 m apart, so the strict "seen" length is 0 but the estimate is close.
        val sample = drive("long", 1000).filterIndexed { i, _ -> i % 60 == 0 }
        val summary = Sequences.summarise(sample, 50.0, 8.0).single()
        assertEquals(0.0, summary.lengthSeenM, 1.0)
        assertEquals(16 * 60 * 5.56, summary.estimatedLengthM, 30.0)
    }

    @Test
    fun parsesSequenceInfoWhereverTheCatalogueKeepsIt() {
        val top = PanoramaxProvider.parseSequenceInfo("""{"type":"Collection","id":"s","geovisio:length_km":12.4,"stats:items":{"count":3021}}""")
        assertEquals(12.4, top.lengthKm!!, 1e-9)
        assertEquals(3021, top.photoCount)
        val nested = PanoramaxProvider.parseSequenceInfo("""{"id":"s","properties":{"geovisio:length_km":0.8}}""")
        assertEquals(0.8, nested.lengthKm!!, 1e-9)
        val none = PanoramaxProvider.parseSequenceInfo("""{"id":"s","extent":{}}""")
        assertEquals(null, none.lengthKm)
        assertTrue("extent" in none.keys)
    }

    @Test
    fun photosFromDifferentDaysAreACollectionNotARide() {
        // A mapping app's "sequence": single photos of shops and benches, days apart.
        val collection = List(6) { i ->
            photo("m$i", "mapcomplete", 50.0 + i * 0.001, 8.0, "2025-07-${10 + i * 3}T12:00:00Z")
        }
        val summary = Sequences.summarise(collection, 50.0, 8.0).single()
        assertTrue(summary.timeSpanHours!! > 24.0)
        assertTrue(summary.scattered)
        // A real drive takes minutes to hours.
        val drive = Sequences.summarise(drive("d", 300), 50.0, 8.0).single()
        assertTrue(drive.timeSpanHours!! < 1.0)
        assertTrue(!drive.scattered)
    }

    @Test
    fun rideFramesCoverEveryPointWithAPhoto() {
        val route = Route.fromPoints("North", List(101) { GeoPoint(50.0 + it * 0.00009, 8.0) })
        val photos = List(50) { photo("f$it", "s", 50.0 + it * 0.00009, 8.0, null) }
        val frames = Sequences.framesAlongRoute(route, photos, spacingM = 10.0, skipRepeats = false)
        // Photos cover the first ~490 m; with 10 m spacing that is ~50 points, each with a frame.
        assertTrue("${frames.size}", frames.size in 48..53)
        assertTrue(frames.zipWithNext().all { (a, b) -> b.distanceM - a.distanceM in 9.9..10.1 })
    }

    @Test
    fun sequenceExtentIsRead() {
        val info = PanoramaxProvider.parseSequenceInfo(
            """{"id":"s","geovisio:length_km":3.2,"extent":{"spatial":{"bbox":[[8.1,50.6,8.3,50.8]]},"temporal":{}}}""",
        )
        assertEquals(GeoBox(8.1, 50.6, 8.3, 50.8), info.extent)
    }
}
