// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openscenicride.app.sim.RiderPhysics
import org.openscenicride.app.sim.World

class RunsTest {
    /** 1000 m at a steady 5 m/s, with a 30 s stop in the middle that must not count. */
    private fun steadyRun(): Run {
        val rec = RunRecorder(1000.0, "EARTH", 0)
        var d = 0.0
        var t = 0.0
        while (d < 1000.0) {
            val stopped = t in 100.0..130.0
            if (!stopped) d = minOf(1000.0, d + 5 * 0.25)
            rec.update(d, 0.25, moving = !stopped)
            t += 0.25
        }
        return rec.finish()
    }

    @Test
    fun recordsMovingTimeAndDistances() {
        val run = steadyRun()
        assertTrue(run.finished)
        assertEquals(200.0, run.movingSeconds, 0.6)
        assertEquals(500.0, run.distanceAt(100.0), 3.0)
        assertEquals(100.0, run.timeAt(500.0)!!, 0.6)
        assertNull(run.timeAt(1500.0))
        assertEquals(1000.0, run.distanceAt(9999.0), 0.0)
    }

    @Test
    fun runsSurviveJson() {
        val run = steadyRun()
        val back = Run.fromJson(Run.toJson(run))!!
        assertEquals(run.movingSeconds, back.movingSeconds, 1e-9)
        assertEquals(run.distances.size, back.distances.size)
        assertEquals(run.timeAt(750.0)!!, back.timeAt(750.0)!!, 0.05)
    }

    @Test
    fun clockAndGapText() {
        assertEquals("42:13", Run.clock(2533.0))
        assertEquals("1:02:05", Run.clock(3725.0))
        assertEquals("−0:12", Run.gap(-12.0))
        assertEquals("+1:05", Run.gap(65.0))
    }

    @Test
    fun worldsChangePhysicsAndResistance() {
        val earth = RiderPhysics(World.EARTH.physics(RiderPhysics.Params(), 0.0))
        val moon = RiderPhysics(World.MOON.physics(RiderPhysics.Params(), 0.0))
        // 200 W up 8 %: much faster on the Moon.
        assertTrue(moon.steadyStateSpeed(200.0, 8.0) > 3 * earth.steadyStateSpeed(200.0, 8.0))
        assertEquals(8.0 * 1.62 / RiderPhysics.G, World.MOON.effectiveGrade(8.0, 5.0, 0.0), 1e-9)
        // A storm makes the flat feel like a climb.
        assertTrue(World.STORM.effectiveGrade(0.0, 8.0, 0.0) > 4.0)
        assertEquals(0.0, World.EARTH.effectiveGrade(0.0, 8.0, 0.0), 1e-9)
    }
}
