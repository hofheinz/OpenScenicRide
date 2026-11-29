// SPDX-License-Identifier: GPL-3.0-only
//
// Domyos-specific FTMS handling (plain resistance levels 1–32, at most one resistance command
// every 1.5 s, back-off after "control not permitted") follows QZ / qdomyos-zwift,
// src/devices/ftmsbike/ftmsbike.cpp, Copyright Roberto Viola and contributors, GNU GPL v3.
package org.openscenicride.app.ble

import android.bluetooth.BluetoothGattCharacteristic
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.openscenicride.app.log.AppLog
import org.openscenicride.app.sim.PowerEstimator
import org.openscenicride.app.util.toHex
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

class FtmsDriver(private val client: GattClient, deviceName: String?) : BikeDriver {

    private val isDomyos = deviceName?.uppercase(Locale.ROOT)?.startsWith("DOMYOS") == true

    override val label: String = if (isDomyos) "FTMS (Domyos)" else "FTMS"

    private var range: IntRange = if (isDomyos) 1..32 else 1..20
    override val resistanceRange: IntRange get() = range

    private var simulationSupported = false
    override val canSimulateGrade: Boolean get() = simulationSupported

    private sealed interface Command {
        data class Resistance(val level: Int) : Command
        data class Grade(val percent: Double) : Command
    }

    private val pending = AtomicReference<Command?>(null)

    @Volatile private var responseWaiter: CompletableDeferred<Ftms.ControlResponse>? = null

    private var controlPoint: BluetoothGattCharacteristic? = null
    private var controlGranted = false
    private var lastCommandMs = 0L
    private var backoffUntilMs = 0L
    private var failedAttempts = 0
    private var commandedResistance: Int? = null
    private var bikeMeasuresPower = false
    private var lastDataLogMs = 0L
    private var startedAtMs = 0L
    private var merged = BikeData()

    override fun requestResistance(level: Int) {
        pending.set(Command.Resistance(level.coerceIn(range)))
    }

    override fun requestSimulationGrade(gradePercent: Double) {
        pending.set(Command.Grade(gradePercent))
    }

    override suspend fun run(onReady: () -> Unit, onData: (BikeData) -> Unit) {
        coroutineScope {
            val service = client.service(Uuids.FTMS_SERVICE) ?: error("The FTMS service is missing")

            launch(start = CoroutineStart.UNDISPATCHED) {
                client.notifications.collect { n -> onNotification(n, onData) }
            }

            service.getCharacteristic(Uuids.FTMS_FEATURE)?.let { c ->
                val raw = client.read(c)
                val features = raw?.let { Ftms.parseFeatures(it) }
                AppLog.d(TAG, "Features ${raw?.toHex() ?: "(unreadable)"}: ${features?.describe() ?: "unknown"}")
                if (features != null) simulationSupported = features.canSimulate
            }

            service.getCharacteristic(Uuids.SUPPORTED_RESISTANCE_RANGE)?.let { c ->
                val raw = client.read(c)
                val r = raw?.let { Ftms.parseRange(it) }
                AppLog.d(TAG, "Resistance range ${raw?.toHex() ?: "(unreadable)"}: $r")
                // The spec uses tenths; Domyos bikes are driven with plain levels 1–32 (as in QZ).
                if (r != null && !isDomyos && r.maxRaw > r.minRaw) {
                    val min = (r.minRaw / 10.0).roundToInt().coerceAtLeast(0)
                    val max = (r.maxRaw / 10.0).roundToInt().coerceAtLeast(min + 1)
                    range = min..max
                }
            }

            val bikeData = service.getCharacteristic(Uuids.INDOOR_BIKE_DATA)
                ?: error("The bike offers FTMS but no Indoor Bike Data")
            if (!client.enableNotifications(bikeData)) AppLog.w(TAG, "Could not subscribe to Indoor Bike Data")
            service.getCharacteristic(Uuids.FTMS_STATUS)?.let { client.enableNotifications(it) }
            service.getCharacteristic(Uuids.TRAINING_STATUS)?.let {
                if ((it.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) client.enableNotifications(it)
            }

            controlPoint = service.getCharacteristic(Uuids.FTMS_CONTROL_POINT)
            val cp = controlPoint
            if (cp == null) {
                AppLog.w(TAG, "No control point: this bike's resistance cannot be changed by the app")
            } else {
                client.enableNotifications(cp)
                requestControl()
            }

            startedAtMs = SystemClock.elapsedRealtime()
            onReady()

            while (isActive) {
                delay(LOOP_MS)
                val cmd = pending.get() ?: continue
                val now = SystemClock.elapsedRealtime()
                if (now < backoffUntilMs || now - lastCommandMs < MIN_COMMAND_INTERVAL_MS) continue
                if (controlPoint == null) {
                    pending.compareAndSet(cmd, null)
                    continue
                }
                if (!controlGranted && !requestControl()) {
                    backoffUntilMs = now + BACKOFF_MS
                    continue
                }
                lastCommandMs = now
                if (execute(cmd)) {
                    failedAttempts = 0
                    pending.compareAndSet(cmd, null)
                } else {
                    failedAttempts++
                    backoffUntilMs = SystemClock.elapsedRealtime() + BACKOFF_MS
                    if (failedAttempts >= MAX_ATTEMPTS) {
                        AppLog.w(TAG, "Giving up on $cmd after $failedAttempts attempts")
                        failedAttempts = 0
                        pending.compareAndSet(cmd, null)
                    }
                }
            }
        }
    }

    private suspend fun requestControl(): Boolean {
        val response = sendControl(Ftms.requestControl(), "request control") ?: return false
        controlGranted = response.succeeded
        if (controlGranted) sendControl(Ftms.startOrResume(), "start or resume")
        return controlGranted
    }

    /** Returns true when the command is finished with (accepted, or rejected for good). */
    private suspend fun execute(cmd: Command): Boolean {
        val packet: ByteArray
        val description: String
        when (cmd) {
            is Command.Resistance -> {
                packet = if (isDomyos) Ftms.targetResistanceRaw(cmd.level) else Ftms.targetResistanceTenths(cmd.level.toDouble())
                description = "set resistance ${cmd.level}"
            }
            is Command.Grade -> {
                packet = Ftms.indoorBikeSimulation(cmd.percent)
                description = String.format(Locale.US, "simulate %.1f %% grade", cmd.percent)
            }
        }
        val response = sendControl(packet, description) ?: return false
        return when (response.resultCode) {
            Ftms.RESULT_SUCCESS -> {
                if (cmd is Command.Resistance) commandedResistance = cmd.level
                true
            }
            Ftms.RESULT_CONTROL_NOT_PERMITTED -> {
                controlGranted = false
                false
            }
            else -> true // not supported or invalid: retrying will not help
        }
    }

    private suspend fun sendControl(packet: ByteArray, description: String): Ftms.ControlResponse? {
        val cp = controlPoint ?: return null
        val waiter = CompletableDeferred<Ftms.ControlResponse>()
        responseWaiter = waiter
        AppLog.d(TAG, ">> $description: ${packet.toHex()}")
        if (!client.write(cp, packet, withResponse = true)) {
            AppLog.w(TAG, "Write failed: $description")
            responseWaiter = null
            return null
        }
        val response = withTimeoutOrNull(RESPONSE_TIMEOUT_MS) { waiter.await() }
        responseWaiter = null
        if (response == null) AppLog.w(TAG, "No answer to: $description") else AppLog.d(TAG, "<< $description: $response")
        return response
    }

    private fun onNotification(n: GattClient.Notification, onData: (BikeData) -> Unit) {
        when (n.uuid) {
            Uuids.INDOOR_BIKE_DATA -> onBikeData(n.value, onData)
            Uuids.FTMS_CONTROL_POINT -> {
                val r = Ftms.parseControlResponse(n.value)
                if (r == null) AppLog.d(TAG, "<< control point ${n.value.toHex()}") else responseWaiter?.complete(r)
            }
            Uuids.FTMS_STATUS -> {
                AppLog.d(TAG, "<< machine status ${n.value.toHex()} (${Ftms.describeStatus(n.value)})")
                if (n.value.isNotEmpty() && (n.value[0].toInt() and 0xFF) == 0xFF) controlGranted = false
            }
            Uuids.TRAINING_STATUS -> AppLog.d(TAG, "<< training status ${n.value.toHex()}")
        }
    }

    private fun onBikeData(raw: ByteArray, onData: (BikeData) -> Unit) {
        val d = Ftms.parseIndoorBikeData(raw) ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastDataLogMs >= DATA_LOG_INTERVAL_MS) {
            lastDataLogMs = now
            AppLog.d(TAG, "<< bike data ${raw.toHex()} -> $d")
        }
        val measuredPower = d.instantPowerW
        if (measuredPower != null && measuredPower > 0) bikeMeasuresPower = true

        // Some bikes spread their values over several notifications, so keep the last known ones.
        val cadence = d.instantCadenceRpm ?: merged.cadenceRpm
        val resistance = d.resistanceLevel ?: commandedResistance ?: merged.resistanceLevel
        val power: Double?
        val estimated: Boolean
        if (bikeMeasuresPower && measuredPower != null) {
            power = measuredPower.toDouble()
            estimated = false
        } else if (bikeMeasuresPower) {
            power = merged.powerW
            estimated = false
        } else if (cadence != null && resistance != null) {
            // Domyos bikes often send no power at all, so estimate it like QZ does.
            power = PowerEstimator.domyosWatts(resistance, range.last, cadence)
            estimated = true
        } else {
            power = null
            estimated = false
        }

        merged = BikeData(
            speedKmh = d.instantSpeedKmh ?: merged.speedKmh,
            cadenceRpm = cadence,
            powerW = power,
            powerIsEstimated = estimated,
            resistanceLevel = resistance,
            heartRateBpm = d.heartRateBpm ?: merged.heartRateBpm,
            distanceKm = d.totalDistanceM?.let { it / 1000.0 } ?: merged.distanceKm,
            kcal = d.totalEnergyKcal ?: merged.kcal,
            elapsedS = d.elapsedTimeS ?: ((now - startedAtMs) / 1000).toInt(),
            timestampMs = now,
        )
        onData(merged)
    }

    companion object {
        private const val TAG = "FTMS"
        private const val LOOP_MS = 250L
        private const val MIN_COMMAND_INTERVAL_MS = 1500L
        private const val BACKOFF_MS = 3000L
        private const val RESPONSE_TIMEOUT_MS = 2000L
        private const val DATA_LOG_INTERVAL_MS = 1000L
        private const val MAX_ATTEMPTS = 4
    }
}
