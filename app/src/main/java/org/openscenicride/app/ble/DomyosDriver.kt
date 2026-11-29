// SPDX-License-Identifier: GPL-3.0-only
//
// Behaviour (init retries, 300 ms poll, display update every second) follows QZ / qdomyos-zwift,
// src/devices/domyosbike/domyosbike.cpp, Copyright Roberto Viola and contributors, GNU GPL v3.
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
import java.util.concurrent.atomic.AtomicReference

class DomyosDriver(
    private val client: GattClient,
    private val maxLevel: Int = DomyosProtocol.DEFAULT_MAX_RESISTANCE,
) : BikeDriver {

    override val label: String = "Domyos protocol"
    override val resistanceRange: IntRange = 1..maxLevel
    override val canSimulateGrade: Boolean = false

    private val reassembler = DomyosProtocol.Reassembler()
    private val pendingResistance = AtomicReference<Int?>(null)

    @Volatile private var responseWaiter: CompletableDeferred<Unit>? = null
    @Volatile private var startPressed = false
    @Volatile private var latest: DomyosProtocol.Status? = null

    /** Set once the console has reported a plausible power figure; from then on it is trusted. */
    private var consoleReportsPower = false

    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var startedAtMs = 0L
    private var lastStatusLogMs = 0L

    override fun requestResistance(level: Int) {
        pendingResistance.set(level.coerceIn(resistanceRange))
    }

    override fun requestSimulationGrade(gradePercent: Double) {
        // Not available on this protocol; the app maps grade to resistance levels instead.
    }

    override suspend fun run(onReady: () -> Unit, onData: (BikeData) -> Unit) {
        coroutineScope {
            val service = client.service(DomyosProtocol.SERVICE) ?: error("The Domyos service is missing")
            val write = service.getCharacteristic(DomyosProtocol.WRITE_CHARACTERISTIC)
                ?: error("The Domyos write characteristic is missing")
            val notify = service.getCharacteristic(DomyosProtocol.NOTIFY_CHARACTERISTIC)
                ?: error("The Domyos notify characteristic is missing")
            writeCharacteristic = write

            launch(start = CoroutineStart.UNDISPATCHED) {
                client.notifications.collect { n ->
                    if (n.uuid == DomyosProtocol.NOTIFY_CHARACTERISTIC) onPacket(n.value, onData)
                }
            }
            if (!client.enableNotifications(notify)) error("Could not subscribe to the bike's data")

            runInit(startTape = false)
            startedAtMs = SystemClock.elapsedRealtime()
            onReady()

            var tick = 0
            while (isActive) {
                delay(TICK_MS)
                tick++
                if (startPressed) {
                    startPressed = false
                    AppLog.d(TAG, "Start button pressed on the console")
                    runInit(startTape = true)
                }
                if (reassembler.waitingForContinuation) continue

                val level = pendingResistance.getAndSet(null)
                if (level != null) {
                    AppLog.d(TAG, "Setting resistance to $level")
                    sendPacket(DomyosProtocol.resistancePacket(level), awaitResponse = true, logIt = true)
                    continue
                }

                if (tick % DISPLAY_EVERY_TICKS == 0) {
                    val s = latest
                    val elapsed = ((SystemClock.elapsedRealtime() - startedAtMs) / 1000).toInt()
                    sendPacket(DomyosProtocol.distancePacket(s?.distanceKm ?: 0.0), awaitResponse = true, logIt = false)
                    sendPacket(
                        DomyosProtocol.displayPacket(
                            elapsedS = elapsed,
                            speedKmh = s?.speedKmh ?: 0.0,
                            heartRate = s?.heartRate ?: 0,
                            cadenceRpm = s?.cadenceRpm ?: 0,
                            kcal = s?.kcal ?: 0,
                        ),
                        awaitResponse = true,
                        logIt = false,
                    )
                } else {
                    sendPacket(DomyosProtocol.NOOP, awaitResponse = true, logIt = false)
                }
            }
        }
    }

    private suspend fun runInit(startTape: Boolean) {
        val steps = DomyosProtocol.initSteps(startTape)
        AppLog.d(TAG, "Init sequence: ${steps.size} steps (startTape=$startTape)")
        for ((index, step) in steps.withIndex()) {
            var acknowledged = false
            for (attempt in 1..INIT_ATTEMPTS) {
                for ((j, packet) in step.withIndex()) {
                    acknowledged = writeChunk(
                        packet,
                        awaitResponse = j == step.lastIndex,
                        logIt = true,
                        timeoutMs = INIT_RESPONSE_TIMEOUT_MS,
                    )
                }
                if (acknowledged) break
                AppLog.w(TAG, "Init step ${index + 1}: no answer (attempt $attempt of $INIT_ATTEMPTS)")
            }
            if (!acknowledged) AppLog.w(TAG, "Init step ${index + 1} was never answered; carrying on")
        }
        AppLog.d(TAG, "Init sequence finished")
    }

    /** Splits [packet] into 20-byte writes; only the last one waits for the bike's answer. */
    private suspend fun sendPacket(packet: ByteArray, awaitResponse: Boolean, logIt: Boolean): Boolean {
        val chunks = DomyosProtocol.chunk(packet)
        var answered = false
        for ((i, c) in chunks.withIndex()) {
            answered = writeChunk(c, awaitResponse && i == chunks.lastIndex, logIt)
        }
        return answered
    }

    private suspend fun writeChunk(
        chunk: ByteArray,
        awaitResponse: Boolean,
        logIt: Boolean,
        timeoutMs: Long = RESPONSE_TIMEOUT_MS,
    ): Boolean {
        val characteristic = writeCharacteristic ?: return false
        val waiter = if (awaitResponse) CompletableDeferred<Unit>().also { responseWaiter = it } else null
        if (logIt) AppLog.d(TAG, ">> ${chunk.toHex()}")
        if (!client.write(characteristic, chunk, withResponse = true)) {
            AppLog.w(TAG, "Write failed: ${chunk.toHex()}")
            responseWaiter = null
            return false
        }
        if (waiter == null) return true
        val answered = withTimeoutOrNull(timeoutMs) { waiter.await() } != null
        responseWaiter = null
        return answered
    }

    private fun onPacket(chunk: ByteArray, onData: (BikeData) -> Unit) {
        // QZ treats any notification that is not exactly 20 bytes as "the bike answered".
        if (chunk.size != 20) responseWaiter?.complete(Unit)

        val full = reassembler.feed(chunk)
        if (full == null) {
            if (chunk.size != 20) AppLog.d(TAG, "<< ${chunk.size} bytes: ${chunk.toHex()}")
            return
        }
        val status = DomyosProtocol.parseStatus(full) ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastStatusLogMs >= STATUS_LOG_INTERVAL_MS) {
            lastStatusLogMs = now
            AppLog.d(TAG, "<< status ${full.toHex()} -> $status")
        }
        when (status.button) {
            DomyosProtocol.Button.START -> startPressed = true
            DomyosProtocol.Button.STOP -> AppLog.d(TAG, "Stop button pressed on the console")
            DomyosProtocol.Button.NONE -> Unit
        }
        latest = status
        val cadence = status.cadenceRpm.toDouble()
        if (!consoleReportsPower && status.consolePowerW in 1..MAX_PLAUSIBLE_WATTS) {
            consoleReportsPower = true
            AppLog.d(TAG, "The console reports power (${status.consolePowerW} W); using it instead of the estimate")
        }
        val power = if (consoleReportsPower) {
            status.consolePowerW.coerceAtMost(MAX_PLAUSIBLE_WATTS).toDouble()
        } else {
            PowerEstimator.domyosWatts(status.resistance, maxLevel, cadence)
        }
        onData(
            BikeData(
                speedKmh = status.speedKmh,
                cadenceRpm = cadence,
                powerW = power,
                powerIsEstimated = !consoleReportsPower,
                resistanceLevel = status.resistance,
                heartRateBpm = status.heartRate.takeIf { it > 0 },
                distanceKm = status.distanceKm,
                kcal = status.kcal,
                elapsedS = ((now - startedAtMs) / 1000).toInt(),
                timestampMs = now,
            ),
        )
    }

    companion object {
        private const val TAG = "Domyos"
        private const val TICK_MS = 300L
        private const val DISPLAY_EVERY_TICKS = 3
        private const val RESPONSE_TIMEOUT_MS = 300L

        // The EB 900 usually answers within 120 ms but sometimes takes up to a second, and it
        // never answers init step 6 (f0 ab). A longer wait with fewer attempts catches the slow
        // answers and costs about 3 s on the dead step instead of the 6–7 s that 8 × 300 ms took.
        private const val INIT_RESPONSE_TIMEOUT_MS = 600L
        private const val INIT_ATTEMPTS = 3
        private const val MAX_PLAUSIBLE_WATTS = 2500
        private const val STATUS_LOG_INTERVAL_MS = 1000L
    }
}
