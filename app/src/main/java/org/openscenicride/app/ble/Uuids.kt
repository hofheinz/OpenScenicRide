// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ble

import java.util.UUID

object Uuids {
    fun of16(short: Int): UUID =
        UUID.fromString("0000" + short.toString(16).padStart(4, '0') + "-0000-1000-8000-00805f9b34fb")

    val CCCD: UUID = of16(0x2902)

    val FTMS_SERVICE: UUID = of16(0x1826)
    val FTMS_FEATURE: UUID = of16(0x2ACC)
    val INDOOR_BIKE_DATA: UUID = of16(0x2AD2)
    val TRAINING_STATUS: UUID = of16(0x2AD3)
    val SUPPORTED_RESISTANCE_RANGE: UUID = of16(0x2AD6)
    val SUPPORTED_POWER_RANGE: UUID = of16(0x2AD8)
    val FTMS_CONTROL_POINT: UUID = of16(0x2AD9)
    val FTMS_STATUS: UUID = of16(0x2ADA)

    val DEVICE_INFO_SERVICE: UUID = of16(0x180A)
    val MANUFACTURER_NAME: UUID = of16(0x2A29)
    val MODEL_NUMBER: UUID = of16(0x2A24)
    val SERIAL_NUMBER: UUID = of16(0x2A25)
    val HARDWARE_REVISION: UUID = of16(0x2A27)
    val FIRMWARE_REVISION: UUID = of16(0x2A26)
    val SOFTWARE_REVISION: UUID = of16(0x2A28)

    private val names: Map<UUID, String> by lazy {
        mapOf(
            of16(0x1800) to "Generic Access",
            of16(0x1801) to "Generic Attribute",
            DEVICE_INFO_SERVICE to "Device Information",
            of16(0x180F) to "Battery",
            of16(0x180D) to "Heart Rate",
            of16(0x1816) to "Cycling Speed and Cadence",
            of16(0x1818) to "Cycling Power",
            FTMS_SERVICE to "Fitness Machine",
            FTMS_FEATURE to "Fitness Machine Feature",
            INDOOR_BIKE_DATA to "Indoor Bike Data",
            TRAINING_STATUS to "Training Status",
            SUPPORTED_RESISTANCE_RANGE to "Supported Resistance Level Range",
            SUPPORTED_POWER_RANGE to "Supported Power Range",
            FTMS_CONTROL_POINT to "Fitness Machine Control Point",
            FTMS_STATUS to "Fitness Machine Status",
            MANUFACTURER_NAME to "Manufacturer Name",
            MODEL_NUMBER to "Model Number",
            SERIAL_NUMBER to "Serial Number",
            HARDWARE_REVISION to "Hardware Revision",
            FIRMWARE_REVISION to "Firmware Revision",
            SOFTWARE_REVISION to "Software Revision",
            of16(0x2A00) to "Device Name",
            DomyosProtocol.SERVICE to "Domyos serial service",
            DomyosProtocol.WRITE_CHARACTERISTIC to "Domyos write",
            DomyosProtocol.NOTIFY_CHARACTERISTIC to "Domyos notify",
        )
    }

    fun describe(uuid: UUID): String = names[uuid]?.let { "$it ($uuid)" } ?: uuid.toString()
}
