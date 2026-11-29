// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.sim

import kotlin.math.exp

/** Power estimates for bikes that do not measure power themselves. */
object PowerEstimator {
    /**
     * QZ's generic estimate for Domyos bikes on a 15-level scale:
     * (10.39 + 1.45 × (level − 1)) × e^(0.028 × cadence). Bikes with more levels are scaled to 15.
     * This is a rough guide and should be calibrated against a power meter later.
     */
    fun domyosWatts(level: Int, maxLevel: Int, cadenceRpm: Double): Double {
        if (cadenceRpm <= 0.0) return 0.0
        val level15 = if (maxLevel <= 15) level.toDouble() else 1.0 + (level - 1) * 14.0 / (maxLevel - 1)
        return (10.39 + 1.45 * (level15 - 1.0)) * exp(0.028 * cadenceRpm)
    }
}
