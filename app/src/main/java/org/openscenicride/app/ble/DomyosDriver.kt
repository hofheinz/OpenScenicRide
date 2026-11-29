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
    @Volatile private var latest: DomyosProtocol.Status? = null

    /** The level the app wants. The console resets itself to 1 now and then; this is restored. */
    @Volatile private var target: Int? = null
    private var lastResistanceSentMs = 0L
    private val restoreAtMs = ArrayList<Long>()

    // Console state, as seen in the status packets. Only the connection thread touches these.
    private var stoppedSinceMs = 0L
    private var consoleStartState = false
    private var consoleStartSinceMs = 0L
    private var startSequenceSent = false
    private var lastButton = DomyosProtocol.Button.NONE
    private var consecutiveWriteFailures = 0

    /** Set once the console has reported a plausible power figure; from then on it is trusted. */
    private var consoleReportsPower = false

    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var startedAtMs = 0L
    private var lastStatusLogMs = 0L

    override fun requestResistance(level: Int) {
        val l = level.coerceIn(resistanceRange)
        target = l
        pendingResistance.set(l)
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
            scheduleRestore(startedAtMs)
            onReady()

            var tick = 0
            while (isActive) {
                delay(TICK_MS)
                tick++
                val now = SystemClock.elapsedRealtime()
                // The console reports byte 22 = 06 while it sits in its "start" state, and keeps
                // doing so for as long as the pedals stand still. QZ re-runs the whole start-up
                // sequence for every such packet, which on the EB 900 makes the console beep and
                // reset every few seconds (log of 29 November). Send the start sequence at most
                // once per episode, and only if the rider pedals while the state persists.
                if (consoleStartState && !startSequenceSent && (latest?.cadenceRpm ?: 0) > 0 &&
                    now - consoleStartSinceMs > START_SEQUENCE_AFTER_MS
                ) {
                    startSequenceSent = true
                    AppLog.d(TAG, "The console stays in its start state while pedalling; sending the start sequence once")
                    runInit(startTape = true)
                    scheduleRestore(SystemClock.elapsedRealtime())
                }
                if (reassembler.waitingForContinuation) continue

                checkResistance(now)
                val level = pendingResistance.getAndSet(null)
                if (level != null) {
                    AppLog.d(TAG, "Setting resistance to $level")
                    lastResistanceSentMs = now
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
            // When the console shuts down, every write fails until Android notices the lost link
            // (a few seconds later). Give up early instead of flooding the log; the connection
            // then reconnects.
            if (++consecutiveWriteFailures >= MAX_CONSECUTIVE_WRITE_FAILURES) {
                error("The bike stopped accepting commands")
            }
            return false
        }
        consecutiveWriteFailures = 0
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
        trackConsoleState(status, now)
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

    /**
     * Restores the target level once the console may have reset it: after every start-up
     * sequence, when the console enters its start state, and when pedalling resumes after a stop.
     * Sending the current level again is harmless, so it is sent twice, the second time a few
     * seconds later in case the console was still settling.
     */
    private fun scheduleRestore(now: Long) {
        restoreAtMs.clear()
        restoreAtMs.add(now + RESTORE_FIRST_DELAY_MS)
        restoreAtMs.add(now + RESTORE_SECOND_DELAY_MS)
    }

    private fun checkResistance(now: Long) {
        val t = target ?: return
        if (restoreAtMs.isNotEmpty() && now >= restoreAtMs[0]) {
            restoreAtMs.removeAt(0)
            if (pendingResistance.compareAndSet(null, t)) AppLog.d(TAG, "Restoring resistance $t")
            return
        }
        // Watchdog for resets nobody announced: the bike reports the lowest level while the app
        // wants more. Other differences are left alone; they may come from the console's buttons.
        val s = latest ?: return
        if (s.cadenceRpm > 0 && s.resistance == resistanceRange.first && t > resistanceRange.first &&
            now - lastResistanceSentMs > WATCHDOG_MS
        ) {
            if (pendingResistance.compareAndSet(null, t)) {
                AppLog.d(TAG, "The bike is back at level ${s.resistance} instead of $t; sending $t again")
                lastResistanceSentMs = now
            }
        }
    }

    private fun trackConsoleState(status: DomyosProtocol.Status, now: Long) {
        if (status.cadenceRpm > 0) {
            if (stoppedSinceMs != 0L && now - stoppedSinceMs >= RESUME_AFTER_STOP_MS) {
                AppLog.d(TAG, "Pedalling again after ${(now - stoppedSinceMs) / 1000} s; restoring the resistance")
                scheduleRestore(now)
            }
            stoppedSinceMs = 0L
        } else if (stoppedSinceMs == 0L) {
            stoppedSinceMs = now
        }

        val start = status.button == DomyosProtocol.Button.START
        if (start && !consoleStartState) {
            consoleStartSinceMs = now
            startSequenceSent = false
            AppLog.d(TAG, "The console reports its start state (byte 22 = 06)")
            scheduleRestore(now)
        } else if (!start && consoleStartState) {
            AppLog.d(TAG, "The console left its start state")
        }
        consoleStartState = start
        if (status.button == DomyosProtocol.Button.STOP && lastButton != DomyosProtocol.Button.STOP) {
            AppLog.d(TAG, "The console reports stop (byte 22 = 07)")
        }
        lastButton = status.button
    }

    companion object {
        private const val TAG = "Domyos"
        private const val TICK_MS = 300L
        private const val DISPLAY_EVERY_TICKS = 3
        private const val RESPONSE_TIMEOUT_MS = 300L

        // The EB 900 usually answers within 120 ms but sometimes takes up to a second, and it
        // answers init step 6 (f0 ab) only some of the time; the bike works either way.
        // Second ride: answers often arrive 600–700 ms after the request, so wait a full second.
        private const val INIT_RESPONSE_TIMEOUT_MS = 1000L
        private const val INIT_ATTEMPTS = 2
        private const val MAX_CONSECUTIVE_WRITE_FAILURES = 4
        private const val START_SEQUENCE_AFTER_MS = 5000L
        private const val RESUME_AFTER_STOP_MS = 2000L
        private const val RESTORE_FIRST_DELAY_MS = 300L
        private const val RESTORE_SECOND_DELAY_MS = 3500L
        private const val WATCHDOG_MS = 4000L
        private const val MAX_PLAUSIBLE_WATTS = 2500
        private const val STATUS_LOG_INTERVAL_MS = 1000L
    }
}
