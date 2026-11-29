// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.openscenicride.app.BuildConfig
import org.openscenicride.app.ble.BikeConnection
import org.openscenicride.app.ble.BikeScanner
import org.openscenicride.app.log.AppLog
import org.openscenicride.app.sim.ResistanceMapper
import org.openscenicride.app.sim.RiderPhysics

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val scanner = BikeScanner(app)
    val connection = BikeConnection(app)

    data class SavedBike(val address: String, val name: String)

    private val _savedBike = MutableStateFlow(loadSavedBike())
    val savedBike: StateFlow<SavedBike?> = _savedBike.asStateFlow()

    private val _protocol = MutableStateFlow(loadProtocol())
    val protocol: StateFlow<BikeConnection.Protocol> = _protocol.asStateFlow()

    /** The test ride: a grade you set by hand, and the virtual speed that results from it. */
    data class SimState(
        val gradePercent: Double = 0.0,
        val autoResistance: Boolean = false,
        val useBikeSimulation: Boolean = false,
        val flatLevel: Int = 5,
        val requestedLevel: Int? = null,
        val virtualSpeedKmh: Double = 0.0,
        val virtualDistanceKm: Double = 0.0,
    )

    private val _sim = MutableStateFlow(SimState(flatLevel = prefs.getInt(KEY_FLAT_LEVEL, 5)))
    val sim: StateFlow<SimState> = _sim.asStateFlow()

    private val physics = RiderPhysics()
    private var scanTimeout: Job? = null

    init {
        AppLog.d(
            TAG,
            "OpenScenicRide ${BuildConfig.VERSION_NAME} on ${Build.MANUFACTURER} ${Build.MODEL}, " +
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        )
        viewModelScope.launch { runPhysics() }
        viewModelScope.launch {
            // Re-apply the grade whenever a bike becomes ready, so auto resistance starts right away.
            connection.status.collect { status ->
                if (status is BikeConnection.Status.Connected) {
                    _sim.update { it.copy(requestedLevel = null) }
                    applyGrade()
                }
            }
        }
    }

    fun startScan() {
        scanTimeout?.cancel()
        scanner.start()
        scanTimeout = viewModelScope.launch {
            delay(SCAN_DURATION_MS)
            scanner.stop()
        }
    }

    fun stopScan() {
        scanTimeout?.cancel()
        scanner.stop()
    }

    fun connect(address: String, name: String?) {
        stopScan()
        val displayName = name ?: address
        prefs.edit().putString(KEY_BIKE_ADDRESS, address).putString(KEY_BIKE_NAME, displayName).apply()
        _savedBike.value = SavedBike(address, displayName)
        physics.reset()
        _sim.update { it.copy(virtualSpeedKmh = 0.0, virtualDistanceKm = 0.0, requestedLevel = null) }
        connection.connect(address, displayName, _protocol.value)
    }

    fun disconnect() = connection.disconnect()

    fun setProtocol(protocol: BikeConnection.Protocol) {
        _protocol.value = protocol
        prefs.edit().putString(KEY_PROTOCOL, protocol.name).apply()
    }

    fun changeResistance(delta: Int) {
        val status = connection.status.value as? BikeConnection.Status.Connected ?: return
        val current = _sim.value.requestedLevel
            ?: connection.data.value.resistanceLevel
            ?: _sim.value.flatLevel
        val next = (current + delta).coerceIn(status.resistanceRange)
        _sim.update { it.copy(requestedLevel = next) }
        connection.setResistance(next)
    }

    fun setGrade(percent: Double) {
        _sim.update { it.copy(gradePercent = percent) }
        applyGrade()
    }

    fun setAutoResistance(on: Boolean) {
        _sim.update { it.copy(autoResistance = on) }
        applyGrade()
    }

    fun setUseBikeSimulation(on: Boolean) {
        _sim.update { it.copy(useBikeSimulation = on, requestedLevel = null) }
        applyGrade()
    }

    fun changeFlatLevel(delta: Int) {
        val status = connection.status.value as? BikeConnection.Status.Connected
        val range = status?.resistanceRange ?: 1..32
        val next = (_sim.value.flatLevel + delta).coerceIn(range)
        prefs.edit().putInt(KEY_FLAT_LEVEL, next).apply()
        _sim.update { it.copy(flatLevel = next) }
        applyGrade()
    }

    private fun applyGrade() {
        val s = _sim.value
        val status = connection.status.value as? BikeConnection.Status.Connected ?: return
        if (!s.autoResistance) return
        if (s.useBikeSimulation && status.canSimulateGrade) {
            connection.setSimulationGrade(s.gradePercent)
            return
        }
        val range = status.resistanceRange
        val mapper = ResistanceMapper(
            minLevel = range.first,
            maxLevel = range.last,
            flatLevel = s.flatLevel.coerceIn(range),
            levelsPerPercent = if (range.last > 20) 2.0 else 1.0,
        )
        val level = mapper.levelFor(s.gradePercent)
        if (level != s.requestedLevel) {
            _sim.update { it.copy(requestedLevel = level) }
            connection.setResistance(level)
        }
    }

    private suspend fun runPhysics() {
        var last = SystemClock.elapsedRealtime()
        while (viewModelScope.isActive) {
            delay(PHYSICS_STEP_MS)
            val now = SystemClock.elapsedRealtime()
            val dt = (now - last) / 1000.0
            last = now
            val data = connection.data.value
            val fresh = connection.status.value is BikeConnection.Status.Connected &&
                now - data.timestampMs < STALE_DATA_MS
            val power = if (fresh) data.powerW ?: 0.0 else 0.0
            val speedMs = physics.step(power, _sim.value.gradePercent, dt)
            _sim.update {
                it.copy(
                    virtualSpeedKmh = speedMs * 3.6,
                    virtualDistanceKm = it.virtualDistanceKm + speedMs * dt / 1000.0,
                )
            }
        }
    }

    private fun loadSavedBike(): SavedBike? {
        val address = prefs.getString(KEY_BIKE_ADDRESS, null) ?: return null
        return SavedBike(address, prefs.getString(KEY_BIKE_NAME, null) ?: address)
    }

    private fun loadProtocol(): BikeConnection.Protocol =
        prefs.getString(KEY_PROTOCOL, null)
            ?.let { name -> BikeConnection.Protocol.entries.firstOrNull { it.name == name } }
            ?: BikeConnection.Protocol.AUTO

    override fun onCleared() {
        scanner.stop()
        connection.shutdown()
    }

    companion object {
        private const val TAG = "App"
        private const val KEY_BIKE_ADDRESS = "bikeAddress"
        private const val KEY_BIKE_NAME = "bikeName"
        private const val KEY_PROTOCOL = "protocol"
        private const val KEY_FLAT_LEVEL = "flatLevel"
        private const val SCAN_DURATION_MS = 15_000L
        private const val PHYSICS_STEP_MS = 250L
        private const val STALE_DATA_MS = 3_000L
    }
}
