// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openscenicride.app.geo.OpenMeteo

class PanoramaCropTest {
    @Test
    fun facingTheAzimuthShowsTheCentre() {
        val s = PanoramaCrop.forPanorama(2048, 1024, viewHeadingDeg = 90.0, imageAzimuthDeg = 90.0, fovDeg = 90.0, viewAspect = 1.5).single()
        assertEquals(512, s.srcWidth)
        assertEquals(768, s.srcLeft) // centred on x = 1024: 768 to 1280
        assertEquals(341, s.srcHeight)
    }

    @Test
    fun turningRightMovesTheWindowRight() {
        val s = PanoramaCrop.forPanorama(2048, 1024, viewHeadingDeg = 135.0, imageAzimuthDeg = 90.0, fovDeg = 90.0, viewAspect = 1.5).single()
        assertEquals(1024 + 256, s.srcLeft + s.srcWidth / 2) // 45° = 256 px further right
    }

    @Test
    fun lookingBackWrapsAroundTheEdges() {
        val strips = PanoramaCrop.forPanorama(2048, 1024, viewHeadingDeg = 270.0, imageAzimuthDeg = 90.0, fovDeg = 90.0, viewAspect = 1.5)
        assertEquals(2, strips.size)
        assertEquals(2048 - 256, strips[0].srcLeft)
        assertEquals(256, strips[0].srcWidth)
        assertEquals(0, strips[1].srcLeft)
        assertEquals(256, strips[1].srcWidth)
        assertEquals(1.0, strips.sumOf { it.dstWidthFraction }, 1e-9)
    }

    @Test
    fun flatPhotosAreCroppedToFill() {
        val wide = PanoramaCrop.forFlat(4000, 2000, viewAspect = 1.5)
        assertEquals(3000, wide.srcWidth)
        assertEquals(500, wide.srcLeft)
        val tall = PanoramaCrop.forFlat(3000, 4000, viewAspect = 1.5)
        assertEquals(2000, tall.srcHeight)
        assertEquals(1000, tall.srcTop)
    }

    @Test
    fun signedAngles() {
        assertEquals(20.0, PanoramaCrop.signedAngle(350.0, 10.0), 1e-9)
        assertEquals(-20.0, PanoramaCrop.signedAngle(10.0, 350.0), 1e-9)
    }

    private fun photo(i: Int, lat: Double, lon: Double) = StreetImage("p$i", lat, lon, null, true, null, "s", null, null, null, null, null, null, "Panoramax", i)

    @Test
    fun framesFollowTheRoadAndItsDirection() {
        // 50 photos every ~5.6 m north, then 50 every ~5.6 m east.
        val run = List(50) { photo(it, 50.0 + it * 0.00005, 8.0) } +
            List(50) { photo(50 + it, 50.0 + 49 * 0.00005, 8.0 + (it + 1) * 0.0000783) }
        val frames = Sequences.frames(run, spacingM = 25.0)
        assertTrue(frames.size in 20..24)
        assertEquals(0.0, frames.first().headingDeg, 1.0)
        assertEquals(90.0, frames.last().headingDeg, 1.0)
        assertTrue(frames.zipWithNext().all { (a, b) -> b.distanceM - a.distanceM >= 12.0 })
    }

    @Test
    fun elevationIsAskedEveryNinetyMetres() {
        // 1 km in 10 m steps: about 12 points instead of 101.
        val path = List(101) { 50.0 + it * 0.00009 to 8.0 }
        val picked = OpenMeteo.sampleForElevation(path)
        assertEquals(0, picked.first())
        assertEquals(100, picked.last())
        assertTrue("${picked.size}", picked.size in 11..13)
    }
}
