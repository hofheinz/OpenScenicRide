// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.sim

import kotlin.math.roundToInt

/** Turns road grade into a resistance level for bikes that only understand levels. */
data class ResistanceMapper(
    val minLevel: Int,
    val maxLevel: Int,
    /** Level used on a flat road (0 %). */
    val flatLevel: Int,
    /** How many levels one percent of grade adds or removes. */
    val levelsPerPercent: Double,
) {
    fun levelFor(gradePercent: Double): Int =
        (flatLevel + gradePercent * levelsPerPercent).roundToInt().coerceIn(minLevel, maxLevel)
}
