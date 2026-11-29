// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ble

/** Latest values reported by the bike. Null means the bike has not reported that value. */
data class BikeData(
    val speedKmh: Double? = null,
    val cadenceRpm: Double? = null,
    val powerW: Double? = null,
    /** True when power is calculated from resistance and cadence instead of measured by the bike. */
    val powerIsEstimated: Boolean = false,
    val resistanceLevel: Int? = null,
    val heartRateBpm: Int? = null,
    val distanceKm: Double? = null,
    val kcal: Int? = null,
    val elapsedS: Int? = null,
    /** SystemClock.elapsedRealtime() when this sample arrived; 0 when nothing has arrived yet. */
    val timestampMs: Long = 0L,
)
