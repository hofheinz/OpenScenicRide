// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.sim

import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Turns rider power and road grade into a virtual road speed, including momentum:
 * you keep rolling when you stop pedalling, speed up downhill and slow down on climbs.
 */
class RiderPhysics(var params: Params = Params()) {

    data class Params(
        val riderKg: Double = 75.0,
        val bikeKg: Double = 9.0,
        /** Drag area: about 0.30 on the hoods, 0.40 sitting upright. */
        val cdA: Double = 0.35,
        /** Rolling resistance: about 0.004 on good asphalt. */
        val crr: Double = 0.005,
        val airDensity: Double = 1.2,
        val drivetrainEfficiency: Double = 0.97,
        val maxSpeedMs: Double = 25.0,
    ) {
        val totalKg: Double get() = riderKg + bikeKg
    }

    var speedMs: Double = 0.0
        private set

    fun reset() {
        speedMs = 0.0
    }

    /** Advances the simulation by [dtS] seconds and returns the new speed in m/s. */
    fun step(powerW: Double, gradePercent: Double, dtS: Double): Double {
        var remaining = dtS.coerceIn(0.0, 5.0)
        while (remaining > 1e-9) {
            val h = minOf(remaining, MAX_SUBSTEP_S)
            speedMs = integrate(speedMs, powerW, gradePercent, h)
            remaining -= h
        }
        return speedMs
    }

    private fun integrate(v: Double, powerW: Double, gradePercent: Double, h: Double): Double {
        val p = params
        val theta = atan(gradePercent / 100.0)
        val gravity = p.totalKg * G * sin(theta)
        val rolling = p.crr * p.totalKg * G * cos(theta)
        val aero = 0.5 * p.airDensity * p.cdA * v * v
        val drive = if (powerW > 0.0) powerW * p.drivetrainEfficiency / max(v, MIN_SPEED_FOR_POWER) else 0.0
        val propulsive = drive - gravity
        // Standing still and not pushing hard enough to overcome rolling resistance: stay put.
        if (v <= 0.01 && propulsive <= rolling) return 0.0
        val net = propulsive - rolling - aero
        val next = v + net / (p.totalKg + ROTATING_MASS_KG) * h
        return next.coerceIn(0.0, p.maxSpeedMs)
    }

    /** Speed (m/s) at which [powerW] exactly balances the resistive forces on [gradePercent]. */
    fun steadyStateSpeed(powerW: Double, gradePercent: Double): Double {
        val p = params
        val theta = atan(gradePercent / 100.0)
        fun resistivePower(v: Double) =
            (p.totalKg * G * sin(theta) + p.crr * p.totalKg * G * cos(theta) + 0.5 * p.airDensity * p.cdA * v * v) * v
        val atWheel = max(0.0, powerW) * p.drivetrainEfficiency
        var lo = 0.0
        var hi = p.maxSpeedMs
        if (resistivePower(hi) < atWheel) return hi
        repeat(60) {
            val mid = (lo + hi) / 2
            if (resistivePower(mid) < atWheel) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }

    companion object {
        const val G = 9.80665
        const val MAX_SUBSTEP_S = 0.05
        const val MIN_SPEED_FOR_POWER = 1.0
        /** Wheels and drivetrain add some effective mass when accelerating. */
        const val ROTATING_MASS_KG = 1.5
    }
}
