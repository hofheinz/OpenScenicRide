// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openscenicride.app.util.toHex

class DomyosProtocolTest {
    @Test
    fun allInitStepsHaveValidChecksums() {
        assertTrue(DomyosProtocol.hasValidChecksum(DomyosProtocol.NOOP))
        for (step in DomyosProtocol.initSteps(startTape = true)) {
            val whole = step.reduce { a, b -> a + b }
            assertTrue("bad checksum in init step of ${whole.size} bytes", DomyosProtocol.hasValidChecksum(whole))
        }
    }

    @Test
    fun resistancePacketIsSplitIntoTwoWrites() {
        val p = DomyosProtocol.resistancePacket(8)
        assertEquals(23, p.size)
        assertEquals(8, p[10].toInt())
        assertTrue(DomyosProtocol.hasValidChecksum(p))
        assertEquals(listOf(20, 3), DomyosProtocol.chunk(p).map { it.size })
    }

    @Test
    fun displayAndDistancePackets() {
        val d = DomyosProtocol.displayPacket(125, 23.4, 120, 85, 42)
        assertEquals(27, d.size)
        assertTrue(DomyosProtocol.hasValidChecksum(d))
        assertEquals(234, ((d[7].toInt() and 0xFF) shl 8) or (d[8].toInt() and 0xFF))
        val dist = DomyosProtocol.distancePacket(12.34)
        assertTrue(DomyosProtocol.hasValidChecksum(dist))
        assertEquals(123, dist[4].toInt())
    }

    @Test
    fun reassemblesAndParsesSplitStatus() {
        val raw = IntArray(26).also {
            it[0] = 0xf0; it[1] = 0xbc; it[7] = 0xEA; it[9] = 82; it[11] = 55
            it[13] = 31; it[14] = 7; it[22] = 0x06
        }
        val packet = DomyosProtocol.withChecksum(raw)
        val r = DomyosProtocol.Reassembler()
        assertNull(r.feed(packet.copyOfRange(0, 20)))
        assertTrue(r.waitingForContinuation)
        val full = r.feed(packet.copyOfRange(20, 26))!!
        assertFalse(r.waitingForContinuation)
        val s = DomyosProtocol.parseStatus(full)!!
        assertEquals(23.4, s.speedKmh, 0.001)
        assertEquals(82, s.cadenceRpm)
        assertEquals(7, s.resistance)
        assertEquals(55, s.kcal)
        assertEquals(3.1, s.distanceKm, 0.001)
        assertEquals(DomyosProtocol.Button.START, s.button)
    }

    // Real packets from the first ride on a Domyos EB 900 (29 November 2026).

    private fun hex(s: String): ByteArray = s.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun parsesRealEb900StatusIncludingConsolePower() {
        val packet = hex("f0 bc 00 3c 01 2d 01 60 00 3c 00 02 00 01 0f 00 01 00 00 00 9e 00 00 00 01 65")
        assertTrue(DomyosProtocol.hasValidChecksum(packet))
        val s = DomyosProtocol.parseStatus(packet)!!
        assertEquals(35.2, s.speedKmh, 0.001)
        assertEquals(60, s.cadenceRpm)
        assertEquals(301, s.consolePowerW)
        assertEquals(15, s.resistance)
        assertEquals(2, s.kcal)
        assertEquals(0.1, s.distanceKm, 0.001)
        assertEquals(DomyosProtocol.Button.NONE, s.button)
    }

    @Test
    fun consoleSpeedRisesWithConsolePower() {
        // On the EB 900 the console derives its speed from its power figure, so sorting a ride's
        // packets by power must also sort them by speed. That is how bytes 4–5 were identified.
        val packets = listOf(
            "f0 bc 00 2d 00 2a 00 a0 00 2d 00 00 00 00 01 00 01 00 00 00 28 00 00 00 01 fb",
            "f0 bc 00 3c 00 38 00 b4 00 3c 00 01 00 00 01 00 01 00 00 00 8b 00 00 00 01 9f",
            "f0 bc 00 3d 00 56 00 d5 00 3d 00 04 00 01 05 00 01 00 00 00 ba 00 00 00 01 17",
            "f0 bc 00 38 00 7b 00 f6 00 38 00 05 00 02 08 00 01 00 00 00 c3 00 00 00 01 61",
            "f0 bc 00 33 00 da 01 36 00 33 00 05 00 02 0d 00 01 00 00 00 be 00 00 00 01 f7",
            "f0 bc 00 3c 01 2d 01 60 00 3c 00 02 00 01 0f 00 01 00 00 00 9e 00 00 00 01 65",
        ).map { DomyosProtocol.parseStatus(hex(it))!! }
        assertEquals(listOf(42, 56, 86, 123, 218, 301), packets.map { it.consolePowerW })
        assertEquals(packets.map { it.speedKmh }.sorted(), packets.map { it.speedKmh })
        val stopped = DomyosProtocol.parseStatus(
            hex("f0 bc 00 00 00 00 00 00 00 00 00 08 00 03 05 00 01 00 00 00 c3 00 00 00 01 81"),
        )!!
        assertEquals(0, stopped.consolePowerW)
        assertEquals(0, stopped.cadenceRpm)
    }

    @Test
    fun resistancePacketMatchesWhatTheBikeAccepted() {
        // Sent on 29 November; the console echoed it with f0 bd and switched to level 15.
        assertEquals(
            "f0 ad ff ff ff ff ff ff ff ff 0f ff ff ff ff ff ff 00 01 ff ff ff 9c",
            DomyosProtocol.resistancePacket(15).toHex(),
        )
    }
}
