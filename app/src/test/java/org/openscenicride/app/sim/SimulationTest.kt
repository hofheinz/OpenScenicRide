// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.sim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SimulationTest {
    @Test
    fun flatRoadSteadyState() {
        val kmh = RiderPhysics().steadyStateSpeed(200.0, 0.0) * 3.6
        assertTrue("200 W on the flat gave $kmh km/h", kmh in 31.0..34.5)
    }

    @Test
    fun integrationConvergesToSteadyState() {
        val physics = RiderPhysics()
        val target = physics.steadyStateSpeed(200.0, 0.0)
        repeat(240) { physics.step(200.0, 0.0, 0.5) }
        assertEquals(target, physics.speedMs, 0.1)
    }

    @Test
    fun climbsAreSlowAndDescentsAreFast() {
        val climb = RiderPhysics().steadyStateSpeed(200.0, 8.0) * 3.6
        assertTrue(climb in 8.0..12.5)
        val coast = RiderPhysics().steadyStateSpeed(0.0, -6.0) * 3.6
        assertTrue(coast in 45.0..70.0)
    }

    @Test
    fun neverRollsBackwards() {
        val physics = RiderPhysics()
        physics.step(0.0, 5.0, 10.0)
        assertEquals(0.0, physics.speedMs, 0.0)
    }

    @Test
    fun resistanceMapperClamps() {
        assertEquals(9, ResistanceMapper(1, 15, 5, 1.0).levelFor(4.0))
        assertEquals(1, ResistanceMapper(1, 15, 5, 1.0).levelFor(-10.0))
        assertEquals(32, ResistanceMapper(1, 32, 8, 2.0).levelFor(20.0))
    }

    @Test
    fun powerEstimateIsPlausible() {
        val w = PowerEstimator.domyosWatts(8, 15, 80.0)
        assertTrue(w in 150.0..250.0)
        assertEquals(0.0, PowerEstimator.domyosWatts(8, 15, 0.0), 0.0)
    }
}
