// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ble

import org.openscenicride.app.util.ByteReader
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Bluetooth SIG Fitness Machine Service (FTMS) helpers for indoor bikes.
 * Pure Kotlin so it can be unit-tested without a phone.
 */
object Ftms {

    // ---------------------------------------------------------------- Indoor Bike Data (0x2AD2)

    data class IndoorBikeData(
        val instantSpeedKmh: Double? = null,
        val averageSpeedKmh: Double? = null,
        val instantCadenceRpm: Double? = null,
        val averageCadenceRpm: Double? = null,
        val totalDistanceM: Int? = null,
        val resistanceLevel: Int? = null,
        val instantPowerW: Int? = null,
        val averagePowerW: Int? = null,
        val totalEnergyKcal: Int? = null,
        val heartRateBpm: Int? = null,
        val elapsedTimeS: Int? = null,
        val remainingTimeS: Int? = null,
    )

    fun parseIndoorBikeData(data: ByteArray): IndoorBikeData? {
        val r = ByteReader(data)
        val flags = r.u16() ?: return null
        fun has(bit: Int) = ((flags shr bit) and 1) == 1

        // Bit 0 is "More Data": when it is 0, the instantaneous speed IS present.
        val instantSpeed = if (!has(0)) r.u16()?.let { it / 100.0 } else null
        val averageSpeed = if (has(1)) r.u16()?.let { it / 100.0 } else null
        val instantCadence = if (has(2)) r.u16()?.let { it / 2.0 } else null
        val averageCadence = if (has(3)) r.u16()?.let { it / 2.0 } else null
        val distance = if (has(4)) r.u24() else null
        val resistance = if (has(5)) r.s16() else null
        val power = if (has(6)) r.s16() else null
        val averagePower = if (has(7)) r.s16() else null
        var energy: Int? = null
        if (has(8)) {
            energy = r.u16()?.takeIf { it != 0xFFFF }
            r.u16() // energy per hour
            r.u8() // energy per minute
        }
        val heartRate = if (has(9)) r.u8()?.takeIf { it != 0 } else null
        if (has(10)) r.u8() // metabolic equivalent
        val elapsed = if (has(11)) r.u16() else null
        val remaining = if (has(12)) r.u16() else null

        return IndoorBikeData(
            instantSpeedKmh = instantSpeed,
            averageSpeedKmh = averageSpeed,
            instantCadenceRpm = instantCadence,
            averageCadenceRpm = averageCadence,
            totalDistanceM = distance,
            resistanceLevel = resistance,
            instantPowerW = power,
            averagePowerW = averagePower,
            totalEnergyKcal = energy,
            heartRateBpm = heartRate,
            elapsedTimeS = elapsed,
            remainingTimeS = remaining,
        )
    }

    // ---------------------------------------------------------------- Fitness Machine Feature (0x2ACC)

    data class Features(val machine: Long, val targets: Long) {
        private fun machineBit(bit: Int) = ((machine shr bit) and 1L) == 1L
        private fun targetBit(bit: Int) = ((targets shr bit) and 1L) == 1L

        val reportsCadence get() = machineBit(1)
        val reportsResistanceLevel get() = machineBit(7)
        val reportsHeartRate get() = machineBit(10)
        val reportsPower get() = machineBit(14)
        val canSetResistance get() = targetBit(2)
        val canSetPower get() = targetBit(3)
        val canSimulate get() = targetBit(13)

        fun describe(): String {
            val m = MACHINE_FEATURE_NAMES.filterKeys { machineBit(it) }.values
            val t = TARGET_FEATURE_NAMES.filterKeys { targetBit(it) }.values
            return "reports [${m.joinToString()}], accepts targets [${t.joinToString()}]"
        }
    }

    fun parseFeatures(data: ByteArray): Features? {
        val r = ByteReader(data)
        val machine = r.u32() ?: return null
        val targets = r.u32() ?: 0L
        return Features(machine, targets)
    }

    private val MACHINE_FEATURE_NAMES = mapOf(
        0 to "average speed", 1 to "cadence", 2 to "total distance", 3 to "inclination",
        4 to "elevation gain", 5 to "pace", 6 to "step count", 7 to "resistance level",
        8 to "stride count", 9 to "expended energy", 10 to "heart rate", 11 to "metabolic equivalent",
        12 to "elapsed time", 13 to "remaining time", 14 to "power", 15 to "force on belt",
        16 to "user data retention",
    )

    private val TARGET_FEATURE_NAMES = mapOf(
        0 to "speed", 1 to "inclination", 2 to "resistance", 3 to "power", 4 to "heart rate",
        5 to "expended energy", 6 to "step number", 7 to "stride number", 8 to "distance",
        9 to "training time", 10 to "time in 2 HR zones", 11 to "time in 3 HR zones",
        12 to "time in 5 HR zones", 13 to "indoor bike simulation", 14 to "wheel circumference",
        15 to "spin down", 16 to "cadence",
    )

    // ---------------------------------------------------------------- Supported Resistance Level Range (0x2AD6)

    /** Raw values as sent; the spec uses a resolution of 0.1, some bikes ignore that. */
    data class Range(val minRaw: Int, val maxRaw: Int, val incrementRaw: Int)

    fun parseRange(data: ByteArray): Range? {
        val r = ByteReader(data)
        val min = r.s16() ?: return null
        val max = r.s16() ?: return null
        val inc = r.u16() ?: 1
        return Range(min, max, inc)
    }

    // ---------------------------------------------------------------- Control Point (0x2AD9)

    const val OP_REQUEST_CONTROL = 0x00
    const val OP_RESET = 0x01
    const val OP_SET_TARGET_RESISTANCE = 0x04
    const val OP_SET_TARGET_POWER = 0x05
    const val OP_START_OR_RESUME = 0x07
    const val OP_STOP_OR_PAUSE = 0x08
    const val OP_SET_SIMULATION = 0x11
    const val OP_RESPONSE = 0x80

    const val RESULT_SUCCESS = 0x01
    const val RESULT_NOT_SUPPORTED = 0x02
    const val RESULT_INVALID_PARAMETER = 0x03
    const val RESULT_FAILED = 0x04
    const val RESULT_CONTROL_NOT_PERMITTED = 0x05

    fun requestControl(): ByteArray = byteArrayOf(OP_REQUEST_CONTROL.toByte())

    fun startOrResume(): ByteArray = byteArrayOf(OP_START_OR_RESUME.toByte())

    /** Resistance as a plain level (1, 2, 3 …). This is what Domyos bikes expect, according to QZ. */
    fun targetResistanceRaw(level: Int): ByteArray =
        byteArrayOf(OP_SET_TARGET_RESISTANCE.toByte(), level.coerceIn(0, 255).toByte())

    /** Resistance as the FTMS spec defines it: unsigned 8 bits with a resolution of 0.1. */
    fun targetResistanceTenths(level: Double): ByteArray =
        byteArrayOf(OP_SET_TARGET_RESISTANCE.toByte(), (level * 10).roundToInt().coerceIn(0, 255).toByte())

    /**
     * Indoor bike simulation parameters. The default rolling resistance (0.0040) and wind
     * resistance (0.25 kg/m) match what QZ sends.
     */
    fun indoorBikeSimulation(
        gradePercent: Double,
        windSpeedMs: Double = 0.0,
        crr: Double = 0.004,
        cwKgPerM: Double = 0.25,
    ): ByteArray {
        val wind = (windSpeedMs * 1000).roundToInt().coerceIn(-32768, 32767)
        val grade = (gradePercent * 100).roundToInt().coerceIn(-32768, 32767)
        val crrRaw = (crr * 10000).roundToInt().coerceIn(0, 255)
        val cwRaw = (cwKgPerM * 100).roundToInt().coerceIn(0, 255)
        return byteArrayOf(
            OP_SET_SIMULATION.toByte(),
            wind.toByte(), (wind shr 8).toByte(),
            grade.toByte(), (grade shr 8).toByte(),
            crrRaw.toByte(),
            cwRaw.toByte(),
        )
    }

    data class ControlResponse(val requestOpCode: Int, val resultCode: Int) {
        val succeeded get() = resultCode == RESULT_SUCCESS
        override fun toString() = "response to 0x%02x: %s".format(Locale.US, requestOpCode, resultName(resultCode))
    }

    fun parseControlResponse(data: ByteArray): ControlResponse? {
        if (data.size < 3 || (data[0].toInt() and 0xFF) != OP_RESPONSE) return null
        return ControlResponse(data[1].toInt() and 0xFF, data[2].toInt() and 0xFF)
    }

    fun resultName(code: Int): String = when (code) {
        RESULT_SUCCESS -> "success"
        RESULT_NOT_SUPPORTED -> "not supported"
        RESULT_INVALID_PARAMETER -> "invalid parameter"
        RESULT_FAILED -> "operation failed"
        RESULT_CONTROL_NOT_PERMITTED -> "control not permitted"
        else -> "unknown result $code"
    }

    // ---------------------------------------------------------------- Fitness Machine Status (0x2ADA)

    fun describeStatus(data: ByteArray): String {
        if (data.isEmpty()) return "empty"
        return when (data[0].toInt() and 0xFF) {
            0x01 -> "reset"
            0x02 -> "stopped or paused by user"
            0x03 -> "stopped by safety key"
            0x04 -> "started or resumed by user"
            0x05 -> "target speed changed"
            0x06 -> "target incline changed"
            0x07 -> "target resistance changed"
            0x08 -> "target power changed"
            0x12 -> "simulation parameters changed"
            0x14 -> "spin down status"
            0xFF -> "control permission lost"
            else -> "status code 0x%02x".format(Locale.US, data[0].toInt() and 0xFF)
        }
    }
}
