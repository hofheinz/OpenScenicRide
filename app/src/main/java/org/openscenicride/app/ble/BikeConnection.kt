// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.openscenicride.app.log.AppLog
import java.util.concurrent.Executors

/**
 * Owns the connection to one bike: connects, picks the protocol, runs the driver and reports
 * status and data. All Bluetooth logic runs on one background thread, so drivers never race.
 */
@SuppressLint("MissingPermission")
class BikeConnection(private val context: Context) {

    enum class Protocol { AUTO, FTMS, DOMYOS }

    sealed interface Status {
        data object Idle : Status
        data class Connecting(val deviceName: String, val step: String) : Status
        data class Connected(
            val deviceName: String,
            val driverLabel: String,
            val resistanceRange: IntRange,
            val canSimulateGrade: Boolean,
        ) : Status
        /**
         * The bike was connected and dropped out, usually because the self-powered console went
         * to sleep when the rider stopped pedalling. The app keeps trying until it is back.
         */
        data class Reconnecting(val last: Connected) : Status
        data class Failed(val message: String) : Status
    }

    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bike-connection").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _data = MutableStateFlow(BikeData())
    val data: StateFlow<BikeData> = _data.asStateFlow()

    private var job: Job? = null
    @Volatile private var driver: BikeDriver? = null

    /** The last level the app asked for, handed to the next driver after a reconnect. */
    @Volatile private var lastRequestedLevel: Int? = null
    @Volatile private var client: GattClient? = null

    fun connect(address: String, name: String, protocol: Protocol) {
        lastRequestedLevel = null
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            try {
                runSession(address, name, protocol)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Session ended", e)
                _status.value = Status.Failed(e.message ?: e::class.java.simpleName)
            } finally {
                cleanUp()
            }
        }
    }

    fun disconnect() {
        AppLog.d(TAG, "Disconnecting on request")
        val current = job
        job = null
        _status.value = Status.Idle
        scope.launch {
            current?.cancelAndJoin()
            _status.value = Status.Idle
        }
    }

    fun setResistance(level: Int) {
        lastRequestedLevel = level
        driver?.requestResistance(level)
    }

    fun setSimulationGrade(gradePercent: Double) {
        driver?.requestSimulationGrade(gradePercent)
    }

    fun shutdown() {
        client?.disconnect()
        client?.close()
        scope.cancel()
    }

    private suspend fun runSession(address: String, name: String, protocol: Protocol) {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: error("This phone has no Bluetooth")
        if (!adapter.isEnabled) error("Bluetooth is turned off")
        val device = adapter.getRemoteDevice(address)
        _data.value = BikeData()

        // Once the bike has been ready, a lost connection is not the end of the session: the
        // console sleeps about 15 s after the pedals stop and wakes when they turn again.
        var lastReady: Status.Connected? = null
        var lostSinceMs = 0L
        while (true) {
            try {
                runConnection(device, name, protocol, reconnecting = lastReady) { ready ->
                    lastReady = ready
                    if (lostSinceMs != 0L) {
                        AppLog.d(TAG, "Back after ${(SystemClock.elapsedRealtime() - lostSinceMs) / 1000} s")
                    }
                    lostSinceMs = 0L
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val ready = lastReady ?: throw e
                if (!adapter.isEnabled) error("Bluetooth was turned off")
                val now = SystemClock.elapsedRealtime()
                if (lostSinceMs == 0L) {
                    lostSinceMs = now
                    AppLog.w(TAG, "${e.message} Reconnecting when the console wakes up.")
                } else {
                    AppLog.d(TAG, "Reconnect attempt failed: ${e.message}")
                }
                cleanUp()
                _data.value = BikeData()
                if (now - lostSinceMs > RECONNECT_GIVE_UP_MS) {
                    error(
                        "$name has been unreachable for ${RECONNECT_GIVE_UP_MS / 60_000} minutes. " +
                            "Pedal to wake the console and connect again.",
                    )
                }
                _status.value = Status.Reconnecting(ready)
                delay(RETRY_DELAY_MS)
            }
        }
    }

    /**
     * One connection from connect to loss. Returns only by throwing: when the link drops, when
     * something fails, or when the session is cancelled. While [reconnecting], it makes a single
     * connection attempt and leaves the status alone until the bike is ready again.
     */
    private suspend fun runConnection(
        device: BluetoothDevice,
        name: String,
        protocol: Protocol,
        reconnecting: Status.Connected?,
        onReady: (Status.Connected) -> Unit,
    ) {
        val attempts = if (reconnecting == null) CONNECT_ATTEMPTS else 1
        var connected: GattClient? = null
        for (attempt in 1..attempts) {
            if (reconnecting == null) {
                _status.value = Status.Connecting(
                    name,
                    if (attempt == 1) "Connecting…" else "Connecting, attempt $attempt of $CONNECT_ATTEMPTS…",
                )
            }
            val candidate = GattClient(context, device)
            if (candidate.connect()) {
                connected = candidate
                break
            }
            candidate.close()
            if (attempt < attempts) delay(RETRY_DELAY_MS)
        }
        val c = connected ?: error(
            "Could not connect to $name. Keep pedalling so the console stays on, and close other apps that use the bike.",
        )
        client = c

        if (reconnecting == null) _status.value = Status.Connecting(name, "Reading the bike's services…")
        delay(SETTLE_DELAY_MS)
        val services = c.discoverServices() ?: error("The bike did not list its services")
        if (reconnecting == null) {
            logServices(services)
            logDeviceInfo(c)
        }

        val hasDomyos = services.any { it.uuid == DomyosProtocol.SERVICE }
        val hasFtms = services.any { it.uuid == Uuids.FTMS_SERVICE }
        AppLog.d(TAG, "Domyos service: $hasDomyos, FTMS service: $hasFtms, protocol setting: $protocol")

        val d: BikeDriver = when (protocol) {
            Protocol.DOMYOS ->
                if (hasDomyos) DomyosDriver(c) else error("$name does not offer the Domyos protocol. Try FTMS.")
            Protocol.FTMS ->
                if (hasFtms) {
                    FtmsDriver(c, name)
                } else {
                    // The Domyos EB 900 advertises FTMS but has no FTMS service once connected.
                    error("$name does not offer FTMS, even if it advertises it. Use Automatic or Domyos.")
                }
            Protocol.AUTO -> when {
                hasDomyos -> DomyosDriver(c)
                hasFtms -> FtmsDriver(c, name)
                else -> error("$name offers neither FTMS nor the Domyos protocol")
            }
        }
        lastRequestedLevel?.let { level ->
            AppLog.d(TAG, "Resistance $level will be restored after the start-up sequence")
            d.requestResistance(level)
        }
        driver = d
        AppLog.d(TAG, "Using ${d.label}")
        if (reconnecting == null) _status.value = Status.Connecting(name, "Starting ${d.label}…")

        coroutineScope {
            launch {
                c.state.first { it == GattClient.State.DISCONNECTED }
                error("The connection to $name was lost.")
            }
            d.run(
                onReady = {
                    AppLog.d(TAG, "Ready: resistance ${d.resistanceRange}, grade simulation ${d.canSimulateGrade}")
                    val ready = Status.Connected(name, d.label, d.resistanceRange, d.canSimulateGrade)
                    onReady(ready)
                    _status.value = ready
                },
                onData = { _data.value = it },
            )
        }
    }

    private fun cleanUp() {
        driver = null
        val c = client
        client = null
        c?.disconnect()
        c?.close()
    }

    private fun logServices(services: List<BluetoothGattService>) {
        AppLog.d(TAG, "GATT table, ${services.size} services:")
        for (s in services) {
            AppLog.d(TAG, "  service ${Uuids.describe(s.uuid)}")
            for (ch in s.characteristics) {
                AppLog.d(TAG, "    characteristic ${Uuids.describe(ch.uuid)} [${GattClient.propertiesName(ch.properties)}]")
            }
        }
    }

    private suspend fun logDeviceInfo(c: GattClient) {
        val info = c.service(Uuids.DEVICE_INFO_SERVICE) ?: return
        val fields = listOf(
            Uuids.MANUFACTURER_NAME, Uuids.MODEL_NUMBER, Uuids.HARDWARE_REVISION,
            Uuids.FIRMWARE_REVISION, Uuids.SOFTWARE_REVISION,
        )
        for (uuid in fields) {
            val ch = info.getCharacteristic(uuid) ?: continue
            val value = c.read(ch) ?: continue
            AppLog.d(TAG, "Device info: ${Uuids.describe(uuid)} = \"${String(value, Charsets.UTF_8).trim()}\"")
        }
    }

    companion object {
        private const val TAG = "Bike"
        private const val CONNECT_ATTEMPTS = 3
        private const val RETRY_DELAY_MS = 1500L
        private const val SETTLE_DELAY_MS = 400L
        private const val RECONNECT_GIVE_UP_MS = 20 * 60_000L
    }
}
