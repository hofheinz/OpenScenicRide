// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class RouteTest {

    /** A straight road heading north from Zürich, one point every ~11 m, with a given grade. */
    private fun straightClimb(points: Int, gradePercent: Double, withEle: Boolean = true): List<GeoPoint> {
        val stepDeg = 0.0001
        val stepM = Route.distance(47.0, 8.5, 47.0 + stepDeg, 8.5)
        return List(points) { i ->
            GeoPoint(47.0 + i * stepDeg, 8.5, if (withEle) 400.0 + i * stepM * gradePercent / 100 else null)
        }
    }

    private fun gpx(body: String, ns: Boolean = true): ByteArray =
        (
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<gpx version=\"1.1\" creator=\"test\"" +
                (if (ns) " xmlns=\"http://www.topografix.com/GPX/1/1\"" else "") + ">" + body + "</gpx>"
            ).toByteArray()

    @Test
    fun constantClimbHasConstantGrade() {
        val route = Route.fromPoints("Climb", straightClimb(200, 6.0))
        assertEquals(199 * 11.12, route.lengthM, 5.0)
        for (d in listOf(200.0, 800.0, 1500.0)) {
            assertEquals(6.0, route.at(d).gradePercent, 0.05)
        }
        assertEquals(route.lengthM * 0.06, route.totalAscentM, 3.0)
        assertTrue(route.hasElevation)
    }

    @Test
    fun hillHasUpsAndDowns() {
        val up = straightClimb(100, 8.0)
        val top = up.last().ele!!
        val stepDeg = 0.0001
        val down = List(100) { i ->
            val stepM = Route.distance(47.0, 8.5, 47.0 + stepDeg, 8.5)
            GeoPoint(up.last().lat + (i + 1) * stepDeg, 8.5, top - (i + 1) * stepM * 0.05)
        }
        val route = Route.fromPoints("Hill", up + down)
        assertEquals(8.0, route.at(400.0).gradePercent, 0.1)
        assertEquals(-5.0, route.at(route.lengthM - 400.0).gradePercent, 0.1)
        // Smoothing rounds off the summit but keeps the climb's height to within a few metres.
        assertTrue(abs(route.maxElevationM - top) < 5.0)
        assertTrue(abs(route.totalAscentM - (top - 400.0)) < 5.0)
    }

    @Test
    fun noisyElevationIsSmoothed() {
        // ±3 m of noise on every point of a flat road must not produce steep grades.
        val noisy = straightClimb(300, 0.0).mapIndexed { i, p -> p.copy(ele = p.ele!! + if (i % 2 == 0) 3.0 else -3.0) }
        val route = Route.fromPoints("Noisy", noisy)
        var steepest = 0.0
        var steepestAtEnds = 0.0
        var d = 0.0
        while (d <= route.lengthM) {
            val g = abs(route.at(d).gradePercent)
            if (d < 100.0 || d > route.lengthM - 100.0) steepestAtEnds = maxOf(steepestAtEnds, g) else steepest = maxOf(steepest, g)
            d += 5.0
        }
        assertTrue("steepest grade on a noisy flat road was $steepest %", steepest < 0.5)
        // The smoothing window is cut short at the ends, so some noise is left there.
        assertTrue("steepest grade near the ends was $steepestAtEnds %", steepestAtEnds < 2.0)
    }

    @Test
    fun positionAndHeadingAlongTheRoute() {
        val north = Route.fromPoints("North", straightClimb(50, 0.0))
        val mid = north.at(north.lengthM / 2)
        assertEquals(47.0 + 49 * 0.0001 / 2, mid.lat, 1e-6)
        assertEquals(8.5, mid.lon, 1e-9)
        assertEquals(0.0, mid.headingDeg, 0.01)

        val east = Route.fromPoints("East", List(30) { GeoPoint(47.0, 8.5 + it * 0.0002) })
        assertEquals(90.0, east.at(100.0).headingDeg, 0.1)
        // Beyond either end, the position is clamped.
        assertEquals(east.lengthM, east.at(1e9).distanceM, 0.0)
        assertEquals(0.0, east.at(-5.0).distanceM, 0.0)
    }

    @Test
    fun missingElevationIsFilledInOrFlat() {
        val partial = straightClimb(100, 4.0).mapIndexed { i, p -> if (i % 3 == 0) p else p.copy(ele = null) }
        val filled = Route.fromPoints("Partial", partial)
        assertEquals(4.0, filled.at(500.0).gradePercent, 0.2)

        val none = Route.fromPoints("Flat", straightClimb(100, 4.0, withEle = false))
        assertFalse(none.hasElevation)
        assertEquals(0.0, none.at(500.0).gradePercent, 0.0)
        assertEquals(0.0, none.totalAscentM, 0.0)
    }

    @Test
    fun duplicatePointsAreDropped() {
        val pts = straightClimb(20, 2.0).flatMap { listOf(it, it, it) }
        val route = Route.fromPoints("Dupes", pts)
        assertEquals(20, route.pointCount)
    }

    @Test
    fun rejectsTooShortRoutes() {
        val thrown = runCatching { Route.fromPoints("Short", straightClimb(5, 0.0)) }.exceptionOrNull()
        assertTrue(thrown is GpxException)
    }

    @Test
    fun parsesGpx11TrackWithSegmentsAndMetadataName() {
        val body = """
            <metadata><name>Albis loop</name></metadata>
            <wpt lat="1" lon="1"><name>Ignore me</name></wpt>
            <trk><name>Track name</name>
              <trkseg>
                <trkpt lat="47.2700" lon="8.5200"><ele>480.5</ele><time>2026-01-01T10:00:00Z</time></trkpt>
                <trkpt lat="47.2710" lon="8.5200"><ele>485.0</ele></trkpt>
              </trkseg>
              <trkseg>
                <trkpt lat="47.2720" lon="8.5200"><ele>490.0</ele></trkpt>
              </trkseg>
            </trk>
        """
        val parsed = Gpx.parse(gpx(body).inputStream())
        assertEquals("Albis loop", parsed.name)
        assertEquals(3, parsed.points.size)
        assertEquals(GeoPoint(47.271, 8.52, 485.0), parsed.points[1])
    }

    @Test
    fun parsesGpxRouteWithoutNamespaceOrNames() {
        val body = """
            <rte>
              <rtept lat="47.0" lon="8.0"/>
              <rtept lat="47.001" lon="8.0"/>
              <rtept lat="bad" lon="8.0"/>
            </rte>
        """
        val parsed = Gpx.parse(gpx(body, ns = false).inputStream())
        assertEquals(null, parsed.name)
        assertEquals(2, parsed.points.size)
        assertEquals(null, parsed.points[0].ele)
        val route = Route.fromGpx(gpx(body, ns = false), "Fallback")
        assertEquals("Fallback", route.name)
    }

    @Test
    fun rejectsFilesThatAreNotGpx() {
        val notXml = runCatching { Gpx.parse("hello".byteInputStream()) }.exceptionOrNull()
        assertTrue(notXml is GpxException)
        val empty = runCatching { Gpx.parse(gpx("<trk><trkseg/></trk>").inputStream()) }.exceptionOrNull()
        assertTrue(empty is GpxException)
    }

    @Test
    fun profileForDrawing() {
        val route = Route.fromPoints("Climb", straightClimb(200, 5.0))
        val profile = route.profile(50)
        assertEquals(50, profile.size)
        assertEquals(route.at(0.0).elevationM, profile.first(), 1e-9)
        assertEquals(route.at(route.lengthM).elevationM, profile.last(), 1e-9)
        assertTrue(profile.last() > profile.first())
    }

    @Test
    fun sampleTestHillsHaveTheirDesignedGrades() {
        // Gradle runs unit tests in the module directory (app/); the sample lives at the root.
        val file = listOf("../samples/test-hills.gpx", "samples/test-hills.gpx").map(::File).first { it.exists() }
        val route = Route.fromGpx(file.readBytes(), "unused")
        assertEquals("Test hills (synthetic)", route.name)
        assertEquals(8000.0, route.lengthM, 10.0)
        val expected = mapOf(
            500.0 to 0.0, 1500.0 to 3.0, 2250.0 to 6.0, 2750.0 to 9.0,
            3250.0 to 0.0, 4250.0 to -5.0, 7500.0 to 0.0,
        )
        for ((d, grade) in expected) assertEquals("grade at $d m", grade, route.at(d).gradePercent, 0.1)
        // The ±3 % waves come out a little softer after smoothing.
        assertTrue(route.at(5125.0).gradePercent in 2.5..3.0)
        assertTrue(route.at(5375.0).gradePercent in -3.0..-2.5)
        assertEquals(450.0 + 105.0, route.maxElevationM, 1.0)
        assertTrue(route.totalAscentM in 115.0..130.0)
    }

    @Test
    fun realBrouterRouteHaigerHerborn() {
        val file = listOf("../samples/haiger-herborn.gpx", "samples/haiger-herborn.gpx").map(::File).first { it.exists() }
        val route = Route.fromGpx(file.readBytes(), "unused")
        assertEquals("Haiger -> Herborn (14,6 km)", route.name)
        // BRouter itself reports 14 584 m; dropping sub-metre duplicate points shortens it a little.
        assertEquals(14_584.0, route.lengthM, 60.0)
        assertTrue(route.hasElevation)
        assertTrue("ascent ${route.totalAscentM}", route.totalAscentM in 40.0..80.0)
        var steepest = 0.0
        var d = 0.0
        while (d <= route.lengthM) {
            steepest = maxOf(steepest, abs(route.at(d).gradePercent))
            d += 10.0
        }
        assertTrue("steepest grade $steepest %", steepest < 12.0)
    }

    @Test
    fun aSliceIsTheSectionBetweenTwoDistances() {
        val route = Route.fromPoints("Climb", straightClimb(200, 6.0))
        val slice = route.slice(500.0, 1500.0)
        val part = Route.fromPoints("Part", slice)
        assertEquals(1000.0, part.lengthM, 2.0)
        assertEquals(route.at(500.0).lat, slice.first().lat, 1e-9)
        assertEquals(route.at(1500.0).lat, slice.last().lat, 1e-9)
        assertEquals(route.at(500.0).elevationM, slice.first().ele!!, 1e-6)
        assertEquals(6.0, part.at(500.0).gradePercent, 0.1)
        // Out-of-range values are clamped to the route.
        assertEquals(route.lengthM, Route.fromPoints("All", route.slice(-50.0, 1e9)).lengthM, 2.0)
    }
}
