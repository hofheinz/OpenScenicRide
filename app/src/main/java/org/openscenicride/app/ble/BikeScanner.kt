// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.openscenicride.app.log.AppLog
import java.util.Locale

/** Finds nearby bikes. Fitness machines are listed first. */
@SuppressLint("MissingPermission")
class BikeScanner(context: Context) {

    data class Found(
        val address: String,
        val name: String?,
        val rssi: Int,
        val advertisesFtms: Boolean,
        val looksLikeDomyos: Boolean,
    ) {
        val isLikelyBike: Boolean get() = advertisesFtms || looksLikeDomyos
    }

    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val found = LinkedHashMap<String, Found>()

    private val _results = MutableStateFlow<List<Found>>(emptyList())
    val results: StateFlow<List<Found>> = _results.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    val isBluetoothEnabled: Boolean get() = adapter?.isEnabled == true

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handle(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { handle(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            AppLog.e(TAG, "Scan failed with error $errorCode")
            _scanning.value = false
        }
    }

    fun start() {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            AppLog.w(TAG, "Cannot scan: Bluetooth is off or unavailable")
            return
        }
        synchronized(found) { found.clear() }
        _results.value = emptyList()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(null, settings, callback)
            _scanning.value = true
            AppLog.d(TAG, "Scan started")
        } catch (e: SecurityException) {
            AppLog.e(TAG, "Missing permission for scanning", e)
        }
    }

    fun stop() {
        if (!_scanning.value) return
        try {
            adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (e: Exception) {
            AppLog.w(TAG, "Stopping the scan failed: ${e.message}")
        }
        _scanning.value = false
        AppLog.d(TAG, "Scan stopped")
    }

    private fun handle(result: ScanResult) {
        val record = result.scanRecord
        val rawName = record?.deviceName ?: try {
            result.device.name
        } catch (e: SecurityException) {
            null
        }
        // Some devices pad their names with NUL characters ("iO Sense\u0000\u0000\u0000").
        val name = rawName?.trim { it.isWhitespace() || it == '\u0000' }?.takeIf { it.isNotEmpty() }
        val serviceUuids = record?.serviceUuids.orEmpty().map { it.uuid }
        val ftms = Uuids.FTMS_SERVICE in serviceUuids
        val domyos = name?.uppercase(Locale.ROOT)?.startsWith("DOMYOS") == true
        if (name == null && !ftms) return

        val entry = Found(result.device.address, name, result.rssi, ftms, domyos)
        val list = synchronized(found) {
            if (!found.containsKey(entry.address)) {
                AppLog.d(TAG, "Found ${name ?: "(no name)"} ${entry.address}, rssi ${result.rssi}, services $serviceUuids")
            }
            found[entry.address] = entry
            found.values.sortedWith(
                compareByDescending<Found> { it.isLikelyBike }.thenBy { it.name ?: "\uFFFF" },
            )
        }
        _results.value = list
    }

    companion object {
        private const val TAG = "Scan"
    }
}
