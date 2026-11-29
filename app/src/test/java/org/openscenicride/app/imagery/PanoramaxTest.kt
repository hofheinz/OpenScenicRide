// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openscenicride.app.route.GeoPoint
import org.openscenicride.app.route.Route

class PanoramaxTest {

    /** Shaped like a real /api/search answer: one 360° picture, one flat one, one broken. */
    private val searchResponse = """
        {"type": "FeatureCollection", "links": [], "features": [
          {"type": "Feature", "id": "pic-360", "collection": "seq-1",
           "geometry": {"type": "Point", "coordinates": [8.2944, 50.7350]},
           "properties": {"datetime": "2024-06-01T10:00:00+00:00", "license": "CC-BY-SA-4.0",
             "view:azimuth": 75, "pers:interior_orientation": {"camera_manufacturer": "GoPro",
             "camera_model": "Max", "field_of_view": 360}},
           "assets": {"hd": {"href": "https://example.org/pic-360/hd.jpg"},
                      "sd": {"href": "https://example.org/pic-360/sd.jpg"},
                      "thumb": {"href": "https://example.org/pic-360/thumb.jpg"}},
           "providers": [{"name": "Rider", "roles": ["producer"]},
                         {"name": "panoramax.openstreetmap.fr", "roles": ["processor", "host"]}]},
          {"type": "Feature", "id": "pic-flat", "collection": "seq-2",
           "geometry": {"type": "Point", "coordinates": [8.2950, 50.7352]},
           "properties": {"datetime": "2021-03-04T08:00:00Z", "view:azimuth": 268.5,
             "pers:interior_orientation": {"field_of_view": 70}},
           "assets": {"sd": {"href": "https://example.org/pic-flat/sd.jpg"}}},
          {"type": "Feature", "id": "no-geometry", "properties": {}}
        ]}
    """.trimIndent()

    @Test
    fun parsesSearchResults() {
        val images = PanoramaxProvider.parseSearch(searchResponse)
        assertEquals(2, images.size)
        val pano = images[0]
        assertEquals("pic-360", pano.id)
        assertEquals(50.7350, pano.lat, 1e-9)
        assertEquals(8.2944, pano.lon, 1e-9)
        assertTrue(pano.isPanorama)
        assertEquals(75.0, pano.azimuthDeg!!, 0.0)
        assertEquals("https://example.org/pic-360/sd.jpg", pano.sdUrl)
        assertEquals("CC-BY-SA-4.0", pano.license)
        assertEquals("Rider", pano.producer)
        assertEquals("panoramax.openstreetmap.fr", pano.host)
        assertEquals("seq-1", pano.sequenceId)
        val flat = images[1]
        assertFalse(flat.isPanorama)
        assertEquals(268.5, flat.azimuthDeg!!, 0.0)
        assertNull(flat.hdUrl)
        assertNull(flat.license)
    }

    @Test
    fun emptyResultsAreFine() {
        assertEquals(0, PanoramaxProvider.parseSearch("""{"type":"FeatureCollection","features":[]}""").size)
    }

    private fun image(id: String, lat: Double, lon: Double, azimuth: Double?, panorama: Boolean = false) =
        StreetImage(id, lat, lon, azimuth, panorama, "2023-05-0${id.length % 9 + 1}T00:00:00Z", "s", null, null, null,
            "CC-BY-SA-4.0", null, "host", PanoramaxProvider.NAME)

    /** 2 km due north from 50° N, 8° E. */
    private val northRoute = Route.fromPoints("North", List(201) { GeoPoint(50.0 + it * 0.00009, 8.0) })

    @Test
    fun coverageCountsOnlyNearbyAndForwardPhotos() {
        val images = buildList {
            // First kilometre: photos every 10 m, 5 m beside the road, looking north (forward).
            for (i in 0..100) add(image("f$i", 50.0 + i * 0.00009, 8.00007, azimuth = 2.0))
            // Second kilometre, first half: looking south (backward), so covered but not forward.
            for (i in 101..150) add(image("b$i", 50.0 + i * 0.00009, 8.0, azimuth = 182.0))
            // Second half: 360° panoramas, usable in any direction.
            for (i in 151..200) add(image("p$i", 50.0 + i * 0.00009, 8.0, azimuth = 90.0, panorama = true))
            // Far away (300 m east): must not count.
            add(image("far", 50.001, 8.0042, azimuth = 0.0))
        }
        val report = PhotoCoverage.analyse(northRoute, images)
        assertEquals(1.0, report.coveredFraction, 0.02)
        assertEquals(0.75, report.forwardFraction, 0.03)
        assertEquals(201, report.nearbyCount)
        assertEquals(50, report.panoramaCount)
        val perKm = report.forwardPerKm()
        assertEquals(1.0, perKm[0], 0.0)
        assertEquals(0.5, perKm[1], 0.05)
    }

    @Test
    fun noPhotosNoCoverage() {
        val report = PhotoCoverage.analyse(northRoute, emptyList())
        assertEquals(0.0, report.coveredFraction, 0.0)
        assertEquals(0, report.nearbyCount)
    }

    @Test
    fun queryBoxesCoverTheRouteWithAMargin() {
        val boxes = PhotoCoverage.queryBoxes(northRoute, chunkM = 250.0, marginM = 30.0)
        assertEquals(Math.ceil(northRoute.lengthM / 250.0).toInt(), boxes.size) // ~2 km in 250 m pieces
        for (d in listOf(0.0, 333.0, 1999.0)) {
            val p = northRoute.at(d)
            assertTrue(boxes.any { p.lon > it.west && p.lon < it.east && p.lat > it.south && p.lat < it.north })
        }
        val first = boxes.first()
        assertEquals(30.0, (8.0 - first.west) * 111_195.0 * Math.cos(Math.toRadians(50.0)), 1.0)
    }

    @Test
    fun anglesWrapAround() {
        assertEquals(20.0, PhotoCoverage.angleBetween(350.0, 10.0), 1e-9)
        assertEquals(180.0, PhotoCoverage.angleBetween(0.0, 180.0), 1e-9)
        assertEquals(0.0, PhotoCoverage.angleBetween(-90.0, 270.0), 1e-9)
    }

    @Test
    fun cacheRoundTripChecksTheRoute() {
        val images = PanoramaxProvider.parseSearch(searchResponse)
        val text = PhotoCoverage.toJson("route-a", images)
        assertEquals(images, PhotoCoverage.fromJson(text, "route-a"))
        assertNull(PhotoCoverage.fromJson(text, "route-b"))
        assertNull(PhotoCoverage.fromJson("garbage", "route-a"))
    }
}
