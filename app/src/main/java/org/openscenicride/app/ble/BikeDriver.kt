// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ble

/** One way of talking to a bike (FTMS, Domyos, …). */
interface BikeDriver {
    val label: String
    val resistanceRange: IntRange
    /** True when the bike itself can turn a road grade into resistance (FTMS simulation mode). */
    val canSimulateGrade: Boolean

    /**
     * Sets the bike up, calls [onReady], then keeps polling and sending keep-alives until the
     * coroutine is cancelled. Every new reading is passed to [onData].
     */
    suspend fun run(onReady: () -> Unit, onData: (BikeData) -> Unit)

    /** Asks for a resistance level; it is sent as soon as the bike accepts commands. */
    fun requestResistance(level: Int)

    /** Asks the bike to simulate a grade itself. Only meaningful when [canSimulateGrade]. */
    fun requestSimulationGrade(gradePercent: Double)
}
