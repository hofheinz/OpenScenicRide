// SPDX-License-Identifier: GPL-3.0-only
//
// Packet layouts, init sequence and parsing are ported from QZ / qdomyos-zwift
// (src/devices/domyosbike/domyosbike.cpp, https://github.com/cagnulein/qdomyos-zwift),
// Copyright Roberto Viola and contributors, licensed under the GNU GPL v3.
package org.openscenicride.app.ble

import org.openscenicride.app.util.bytesOf
import java.util.UUID

/**
 * Domyos' proprietary protocol: a serial link over a Microchip "transparent UART" BLE service.
 * Pure Kotlin so it can be unit-tested without a phone.
 */
object DomyosProtocol {

    val SERVICE: UUID = UUID.fromString("49535343-fe7d-4ae5-8fa9-9fafd205e455")
    val WRITE_CHARACTERISTIC: UUID = UUID.fromString("49535343-8841-43f4-a8d4-ecbe34729bb3")
    val NOTIFY_CHARACTERISTIC: UUID = UUID.fromString("49535343-1e4d-4bd9-ba61-23c647249616")

    /** QZ assumes 15 levels for Domyos bikes on this protocol. */
    const val DEFAULT_MAX_RESISTANCE = 15

    /** The BLE link carries at most 20 bytes per write, so longer packets are split. */
    const val CHUNK_SIZE = 20

    /** Keep-alive / poll. The bike answers with a status packet. */
    val NOOP: ByteArray = bytesOf(0xf0, 0xac, 0x9c)

    // Init sequence ("changyow" variant, the one QZ uses). Each inner list is one step;
    // only the last packet of a step waits for the bike to answer.
    private val INIT_1 = bytesOf(0xf0, 0xc8, 0x01, 0xb9)
    private val INIT_2 = bytesOf(0xf0, 0xc9, 0xb9)
    private val START_1 = bytesOf(0xf0, 0xa3, 0x93)
    private val START_2 = bytesOf(0xf0, 0xa4, 0x94)
    private val START_3 = bytesOf(0xf0, 0xa5, 0x95)
    private val START_4 = bytesOf(0xf0, 0xab, 0x9b)
    private val START_5 = bytesOf(0xf0, 0xc4, 0x03, 0xb7)
    private val START_6 = bytesOf(
        0xf0, 0xad, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
        0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0x01, 0xff,
    )
    private val START_7 = bytesOf(0xff, 0xff, 0x8b) // "power on bt icon"
    private val START_8 = bytesOf(
        0xf0, 0xcb, 0x02, 0x00, 0x08, 0xff, 0xff, 0xff, 0xff, 0xff,
        0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0x01, 0x00,
    )
    private val START_9 = bytesOf(0x00, 0x01, 0xff, 0xff, 0xff, 0xff, 0xb6) // "power on bt word"
    private val START_10 = bytesOf(
        0xf0, 0xad, 0xff, 0xff, 0x00, 0x05, 0xff, 0xff, 0xff, 0xff,
        0xff, 0xff, 0xff, 0x00, 0x00, 0xff, 0xff, 0xff, 0x01, 0xff,
    )
    private val START_11 = bytesOf(0xff, 0xff, 0x94)
    private val START_12 = bytesOf(
        0xf0, 0xcb, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
        0xff, 0xff, 0xff, 0xff, 0x01, 0x00, 0x14, 0x01, 0xff, 0xff,
    )
    private val START_13 = bytesOf(0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xbd)

    fun initSteps(startTape: Boolean): List<List<ByteArray>> {
        val steps = mutableListOf(
            listOf(INIT_1),
            listOf(INIT_2),
            listOf(START_1),
            listOf(START_2),
            listOf(START_3),
            listOf(START_4),
            listOf(START_5),
            listOf(START_6, START_7),
            listOf(START_8, START_9),
            listOf(START_10, START_11),
        )
        if (startTape) steps += listOf(START_12, START_13)
        return steps
    }

    /** The last byte of every packet is the sum of all previous bytes, modulo 256. */
    fun withChecksum(packet: IntArray): ByteArray {
        var sum = 0
        for (i in 0 until packet.size - 1) sum += packet[i]
        packet[packet.size - 1] = sum and 0xFF
        return ByteArray(packet.size) { packet[it].toByte() }
    }

    fun hasValidChecksum(packet: ByteArray): Boolean {
        if (packet.size < 2) return false
        var sum = 0
        for (i in 0 until packet.size - 1) sum += packet[i].toInt() and 0xFF
        return (sum and 0xFF) == (packet.last().toInt() and 0xFF)
    }

    fun chunk(packet: ByteArray): List<ByteArray> =
        (packet.indices step CHUNK_SIZE).map { start ->
            packet.copyOfRange(start, minOf(start + CHUNK_SIZE, packet.size))
        }

    fun resistancePacket(level: Int): ByteArray {
        val p = intArrayOf(
            0xf0, 0xad, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
            0xff, 0xff, 0xff, 0xff, 0xff, 0x00, 0x01, 0xff, 0xff, 0xff, 0x00,
        )
        p[10] = level.coerceIn(1, 255)
        return withChecksum(p)
    }

    /**
     * What the console shows while the app is connected. Mirrors QZ with its default settings
     * ("display calories" on, which sends speed, cadence and calories with one extra decimal).
     */
    fun displayPacket(elapsedS: Int, speedKmh: Double, heartRate: Int, cadenceRpm: Int, kcal: Int): ByteArray {
        val p = intArrayOf(
            0xf0, 0xcb, 0x03, 0x00, 0x00, 0xff, 0x01, 0x00, 0x00, 0x02, 0x01, 0x00, 0x00, 0x00,
            0x01, 0x00, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0xff, 0xff, 0xff, 0xff, 0x00,
        )
        val elapsed = elapsedS.coerceAtLeast(0)
        p[3] = (elapsed / 60) and 0xFF
        p[4] = (elapsed % 60) and 0xFF
        val speed = (speedKmh.coerceAtLeast(0.0) * DISPLAY_MULTIPLIER).toInt().coerceAtMost(0xFFFF)
        p[7] = (speed shr 8) and 0xFF
        p[8] = speed and 0xFF
        p[9] = when {
            speedKmh < 10.0 -> 0x02
            speedKmh < 100.0 -> 0x01
            else -> 0x00
        }
        p[12] = heartRate.coerceIn(0, 255)
        val cadence = (cadenceRpm.coerceAtLeast(0) * DISPLAY_MULTIPLIER).coerceAtMost(0xFFFF)
        p[15] = (cadence shr 8) and 0xFF
        p[16] = cadence and 0xFF
        val calories = (kcal.coerceAtLeast(0) * DISPLAY_MULTIPLIER).coerceAtMost(0xFFFF)
        p[19] = (calories shr 8) and 0xFF
        p[20] = calories and 0xFF
        return withChecksum(p)
    }

    /** Distance shown on the console (QZ sends this before the display packet by default). */
    fun distancePacket(distanceKm: Double): ByteArray {
        val p = intArrayOf(
            0xf0, 0xcd, 0x01, 0x00, 0x00, 0x01, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
            0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0x00,
        )
        val tenths = (distanceKm.coerceAtLeast(0.0) * 10).toInt().coerceAtMost(0xFFFF)
        p[3] = (tenths shr 8) and 0xFF
        p[4] = tenths and 0xFF
        return withChecksum(p)
    }

    private const val DISPLAY_MULTIPLIER = 10

    enum class Button { NONE, START, STOP }

    data class Status(
        val speedKmh: Double,
        val cadenceRpm: Int,
        /**
         * Power as the console computes it from resistance and cadence (bytes 4–5). QZ ignores
         * these bytes; on the EB 900 they are clearly watts, and the console's own speed is
         * derived from them. 0 while the pedals stand still.
         */
        val consolePowerW: Int,
        val kcal: Int,
        val distanceKm: Double,
        val resistance: Int,
        val heartRate: Int,
        val button: Button,
    )

    /**
     * Parses a complete 26-byte status packet. Layout as far as known (EB 900, firmware
     * "3221_V1.0 21051101"): 3 cadence (again), 4–5 power W, 6–7 speed km/h × 10, 9 cadence,
     * 10–11 kcal, 12–13 distance km × 10, 14 resistance, 18 heart rate, 20 unknown (climbs to
     * about 0xc6 while pedalling, falls slowly when stopped; perhaps the generator voltage),
     * 22 console button.
     */
    fun parseStatus(packet: ByteArray): Status? {
        if (packet.size != 26) return null
        fun u(i: Int) = packet[i].toInt() and 0xFF
        val kcal = if (u(10) == 0xFF) 0 else (u(10) shl 8) or u(11) // 0xFFFF right after start-up
        return Status(
            speedKmh = ((u(6) shl 8) or u(7)) / 10.0,
            cadenceRpm = u(9),
            consolePowerW = (u(4) shl 8) or u(5),
            kcal = kcal,
            distanceKm = ((u(12) shl 8) or u(13)) / 10.0,
            resistance = u(14).coerceAtLeast(1),
            heartRate = u(18),
            button = when (u(22)) {
                0x06 -> Button.START
                0x07 -> Button.STOP
                else -> Button.NONE
            },
        )
    }

    /**
     * Status packets are 26 bytes and arrive either whole or as 20 + 6 bytes.
     * Feed every notification in; a complete 26-byte packet comes out.
     */
    class Reassembler {
        private var last: ByteArray? = null

        /** True while the first 20 bytes of a split packet have arrived but the rest has not. */
        val waitingForContinuation: Boolean
            get() = last?.let { it.size == 20 && startsWithSplitHeader(it) } ?: false

        fun feed(chunk: ByteArray): ByteArray? {
            val prev = last
            var value = chunk
            if (prev != null && prev.size == 20 && isContinuation(prev, chunk.size)) {
                value = prev + chunk
            }
            last = value
            return if (value.size == 26) value else null
        }

        private fun isContinuation(prev: ByteArray, size: Int): Boolean {
            val b1 = prev[1].toInt() and 0xFF
            if ((prev[0].toInt() and 0xFF) != 0xf0) return false
            return (b1 == 0xbc && size == 6) || ((b1 == 0xdb || b1 == 0xdd) && size == 7)
        }

        private fun startsWithSplitHeader(p: ByteArray): Boolean {
            val b1 = p[1].toInt() and 0xFF
            return (p[0].toInt() and 0xFF) == 0xf0 && (b1 == 0xbc || b1 == 0xdb || b1 == 0xdd)
        }
    }
}
