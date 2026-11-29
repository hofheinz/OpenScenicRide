// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Context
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
    @Volatile private var client: GattClient? = null

    fun connect(address: String, name: String, protocol: Protocol) {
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

        var connected: GattClient? = null
        for (attempt in 1..CONNECT_ATTEMPTS) {
            _status.value = Status.Connecting(
                name,
                if (attempt == 1) "Connecting…" else "Connecting, attempt $attempt of $CONNECT_ATTEMPTS…",
            )
            val candidate = GattClient(context, device)
            if (candidate.connect()) {
                connected = candidate
                break
            }
            candidate.close()
            delay(RETRY_DELAY_MS)
        }
        val c = connected ?: error(
            "Could not connect to $name. Keep pedalling so the console stays on, and close other apps that use the bike.",
        )
        client = c

        _status.value = Status.Connecting(name, "Reading the bike's services…")
        delay(SETTLE_DELAY_MS)
        val services = c.discoverServices() ?: error("The bike did not list its services")
        logServices(services)
        logDeviceInfo(c)

        val hasDomyos = services.any { it.uuid == DomyosProtocol.SERVICE }
        val hasFtms = services.any { it.uuid == Uuids.FTMS_SERVICE }
        AppLog.d(TAG, "Domyos service: $hasDomyos, FTMS service: $hasFtms, protocol setting: $protocol")

        val d: BikeDriver = when (protocol) {
            Protocol.DOMYOS ->
                if (hasDomyos) DomyosDriver(c) else error("$name does not offer the Domyos protocol. Try FTMS.")
            Protocol.FTMS ->
                if (hasFtms) FtmsDriver(c, name) else error("$name does not offer FTMS. Try the Domyos protocol.")
            Protocol.AUTO -> when {
                hasDomyos -> DomyosDriver(c)
                hasFtms -> FtmsDriver(c, name)
                else -> error("$name offers neither FTMS nor the Domyos protocol")
            }
        }
        driver = d
        AppLog.d(TAG, "Using ${d.label}")
        _status.value = Status.Connecting(name, "Starting ${d.label}…")

        coroutineScope {
            launch {
                c.state.first { it == GattClient.State.DISCONNECTED }
                error("The connection to $name was lost. Pedal to wake the console and connect again.")
            }
            d.run(
                onReady = {
                    AppLog.d(TAG, "Ready: resistance ${d.resistanceRange}, grade simulation ${d.canSimulateGrade}")
                    _status.value = Status.Connected(name, d.label, d.resistanceRange, d.canSimulateGrade)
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
    }
}
