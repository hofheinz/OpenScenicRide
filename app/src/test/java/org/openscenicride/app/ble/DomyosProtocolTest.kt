// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
