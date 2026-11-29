// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RideFramesTest {
    private fun photo(i: Int) = StreetImage("p$i", 50.0, 8.0, null, true, null, "s", null, null, null, null, null, null, "P")

    /** Frames every 10 m: photo 0 for 0–20 m, photo 1 for 30–50 m, nothing at 60–90 m, photo 2 at 100 m. */
    private val rf = RideFrames(
        "k",
        List(3) { photo(it) },
        listOf(0.0 to 0, 10.0 to 0, 20.0 to 0, 30.0 to 1, 40.0 to 1, 50.0 to 1, 100.0 to 2)
            .map { (d, i) -> Sequences.Frame(i, d, 0.0) },
    )

    @Test
    fun picksTheFrameForAPositionAndLeavesGaps() {
        assertEquals(0, rf.at(0.0)!!.photoIndex)
        assertEquals(0, rf.at(24.0)!!.photoIndex)
        assertEquals(1, rf.at(36.0)!!.photoIndex)
        assertEquals(1, rf.at(70.0)!!.photoIndex) // 20 m past the last frame: still shown
        assertNull(rf.at(80.0)) // 30 m past: a gap, the map shows
        assertEquals(2, rf.at(99.0)!!.photoIndex)
    }

    @Test
    fun zoomFollowsEachPhotosStretch() {
        // Photo 0's stretch is 0–30 m, photo 1's 30–60 m.
        assertEquals(0.5f, rf.stretchFraction(0, 15.0), 0.01f)
        assertEquals(0.0f, rf.stretchFraction(1, 30.0), 0.01f)
        assertEquals(1.0f, rf.stretchFraction(0, 45.0), 0.01f) // passed: stays zoomed while it fades
        assertEquals(0.5f, rf.stretchFraction(1, 45.0), 0.01f)
        assertEquals(1, rf.indexOf(photo(1)))
    }
}
