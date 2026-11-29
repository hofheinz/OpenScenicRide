// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openscenicride.app.util.bytesOf
import org.openscenicride.app.util.toHex

class FtmsTest {
    @Test
    fun parsesSpeedCadenceAndPower() {
        val d = Ftms.parseIndoorBikeData(bytesOf(0x44, 0x00, 0x28, 0x0A, 0xA0, 0x00, 0x96, 0x00))!!
        assertEquals(26.0, d.instantSpeedKmh!!, 0.001)
        assertEquals(80.0, d.instantCadenceRpm!!, 0.001)
        assertEquals(150, d.instantPowerW)
        assertNull(d.resistanceLevel)
    }

    @Test
    fun moreDataBitMeansNoSpeed() {
        val d = Ftms.parseIndoorBikeData(bytesOf(0x21, 0x02, 0x08, 0x00, 0x8C))!!
        assertNull(d.instantSpeedKmh)
        assertEquals(8, d.resistanceLevel)
        assertEquals(140, d.heartRateBpm)
    }

    @Test
    fun parsesFeatures() {
        val f = Ftms.parseFeatures(bytesOf(0x86, 0x44, 0x00, 0x00, 0x04, 0x20, 0x00, 0x00))!!
        assertTrue(f.canSetResistance)
        assertTrue(f.canSimulate)
        assertTrue(f.reportsPower)
    }

    @Test
    fun buildsSimulationPacket() {
        assertEquals("11 00 00 26 02 28 19", Ftms.indoorBikeSimulation(5.5).toHex())
        assertEquals("11 00 00 d4 fe 28 19", Ftms.indoorBikeSimulation(-3.0).toHex())
    }

    @Test
    fun parsesControlResponse() {
        val r = Ftms.parseControlResponse(bytesOf(0x80, 0x04, 0x05))!!
        assertEquals(Ftms.OP_SET_TARGET_RESISTANCE, r.requestOpCode)
        assertEquals(Ftms.RESULT_CONTROL_NOT_PERMITTED, r.resultCode)
    }
}
