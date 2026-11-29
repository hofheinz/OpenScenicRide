// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.sim

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Where the ride happens. Each world changes the physics of the virtual rider and the
 * resistance the bike sets: a hill on the Moon pushes back with a sixth of the force; a storm's
 * headwind feels like a climb.
 */
enum class World(
    val label: String,
    val description: String,
    val gravity: Double,
    val airDensity: Double,
    /** Typical headwind (m/s); gusts vary around it. */
    val headwindMs: Double,
) {
    EARTH("Earth", "Normal riding.", RiderPhysics.G, 1.2, 0.0),
    MOON("Moon", "A sixth of the gravity and no air: climbs are easy, speed is free.", 1.62, 0.0, 0.0),
    MARS("Mars", "Gravity under 40 % and a very thin atmosphere.", 3.71, 0.02, 0.0),
    STORM("Storm", "A strong headwind in gusts: every road feels like a climb.", RiderPhysics.G, 1.2, 11.0),
    ;

    /** Wind at [timeS] seconds into the ride: [headwindMs] with slow gusts of ±45 %. */
    fun headwindAt(timeS: Double): Double {
        if (headwindMs == 0.0) return 0.0
        val gust = 0.3 * sin(2 * PI * timeS / 37.0) + 0.15 * sin(2 * PI * timeS / 11.0 + 1.3)
        return headwindMs * (1.0 + gust)
    }

    fun physics(base: RiderPhysics.Params, timeS: Double): RiderPhysics.Params =
        base.copy(gravity = gravity, airDensity = airDensity, headwindMs = headwindAt(timeS))

    /**
     * The Earth grade (%) that resists like [gradePercent] does in this world at [speedMs]: for
     * the bike's resistance, which knows only grades. Gravity scales the grade; a headwind adds
     * the grade whose climbing force equals its extra drag.
     */
    fun effectiveGrade(gradePercent: Double, speedMs: Double, timeS: Double, p: RiderPhysics.Params = RiderPhysics.Params()): Double {
        var g = gradePercent * gravity / RiderPhysics.G
        val w = headwindAt(timeS)
        if (w != 0.0) {
            val withWind = (speedMs + w) * abs(speedMs + w)
            val extraDrag = 0.5 * airDensity * p.cdA * (withWind - speedMs * speedMs)
            g += 100.0 * extraDrag / (p.totalKg * RiderPhysics.G)
        }
        return g
    }
}
