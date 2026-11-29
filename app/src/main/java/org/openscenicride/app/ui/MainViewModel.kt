// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.openscenicride.app.BuildConfig
import org.openscenicride.app.ble.BikeConnection
import org.openscenicride.app.ble.BikeScanner
import org.openscenicride.app.imagery.PanoramaxProvider
import org.openscenicride.app.imagery.PhotoCoverage
import org.openscenicride.app.imagery.StreetImage
import org.openscenicride.app.log.AppLog
import org.openscenicride.app.route.Route
import org.openscenicride.app.sim.ResistanceMapper
import org.openscenicride.app.sim.RiderPhysics
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.roundToInt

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

    private val _sim = MutableStateFlow(
        SimState(
            flatLevel = prefs.getInt(KEY_FLAT_LEVEL, 5),
            autoResistance = prefs.getBoolean(KEY_AUTO_RESISTANCE, false),
        ),
    )
    val sim: StateFlow<SimState> = _sim.asStateFlow()

    /** The route being ridden, if any. While there is one, its grade replaces the hand-set grade. */
    data class RideState(
        val route: Route? = null,
        /** Metres ridden along the route; survives reconnects and app restarts. */
        val progressM: Double = 0.0,
        val loading: Boolean = false,
        val error: String? = null,
    ) {
        val finished: Boolean get() = route != null && progressM >= route.lengthM
    }

    private val _ride = MutableStateFlow(RideState())
    val ride: StateFlow<RideState> = _ride.asStateFlow()

    /** The last opened GPX file is kept here so the route is still there after a restart. */
    private val routeFile = File(app.filesDir, "routes/current.gpx")
    private var lastProgressSaveMs = 0L

    /** Identifies the current GPX file (checksum and size), so cached photos match their route. */
    private var routeKey: String? = null

    /** Street-level photos found along the current route, and how well they cover it. */
    data class PhotoState(
        val checking: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val report: PhotoCoverage.Report? = null,
        val failedRequests: Int = 0,
        val error: String? = null,
    )

    private val _photos = MutableStateFlow(PhotoState())
    val photos: StateFlow<PhotoState> = _photos.asStateFlow()

    /** Kept for the photo player (milestone 3); also cached on disk next to the route. */
    private var routeImages: List<StreetImage> = emptyList()
    private val photoFile = File(app.filesDir, "routes/current-photos.json")
    private var photoJob: Job? = null

    private val physics = RiderPhysics()
    private var scanTimeout: Job? = null

    init {
        AppLog.d(
            TAG,
            "OpenScenicRide ${BuildConfig.VERSION_NAME} on ${Build.MANUFACTURER} ${Build.MODEL}, " +
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        )
        viewModelScope.launch { restoreRoute() }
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
        if (_ride.value.route != null) return // the route sets the grade
        _sim.update { it.copy(gradePercent = percent) }
        applyGrade()
    }

    // ------------------------------------------------------------------------------- routes

    fun openRoute(uri: Uri) {
        if (_ride.value.loading) return
        _ride.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            val app = getApplication<Application>()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = app.contentResolver.openInputStream(uri)?.use { input ->
                        val data = input.readBytes()
                        if (data.size > MAX_GPX_BYTES) error("The file is larger than ${MAX_GPX_BYTES / 1_000_000} MB")
                        data
                    } ?: error("The file could not be opened")
                    val fallbackName = displayName(uri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Route"
                    val route = Route.fromGpx(bytes, fallbackName)
                    routeFile.parentFile?.mkdirs()
                    routeFile.writeBytes(bytes)
                    photoFile.delete()
                    route to keyOf(bytes)
                }
            }
            result
                .onSuccess { (route, key) ->
                    AppLog.d(TAG, "Opened route ${describe(route)}")
                    resetPhotos(key)
                    prefs.edit().putString(KEY_ROUTE_NAME, route.name).putFloat(KEY_ROUTE_PROGRESS, 0f).apply()
                    _ride.value = RideState(route = route)
                    // Riding a route almost always means the resistance should follow it.
                    if (!_sim.value.autoResistance) setAutoResistance(true)
                    followRoute(route, 0.0)
                }
                .onFailure { e ->
                    AppLog.e(TAG, "Could not open the route", e)
                    _ride.update { it.copy(loading = false, error = e.message ?: "The route could not be read") }
                }
        }
    }

    fun restartRoute() {
        val route = _ride.value.route ?: return
        _ride.update { it.copy(progressM = 0.0) }
        saveProgress(0.0)
        physics.reset()
        followRoute(route, 0.0)
        AppLog.d(TAG, "Route restarted")
    }

    fun closeRoute() {
        _ride.value = RideState()
        resetPhotos(null)
        routeFile.delete()
        photoFile.delete()
        prefs.edit().remove(KEY_ROUTE_NAME).remove(KEY_ROUTE_PROGRESS).apply()
        _sim.update { it.copy(gradePercent = 0.0) }
        applyGrade()
        AppLog.d(TAG, "Route closed")
    }

    private suspend fun restoreRoute() {
        if (!routeFile.exists()) return
        val name = prefs.getString(KEY_ROUTE_NAME, null) ?: "Route"
        val (route, key) = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = routeFile.readBytes()
                Route.fromGpx(bytes, name) to keyOf(bytes)
            }
                .onFailure { AppLog.e(TAG, "The saved route could not be read", it) }
                .getOrNull()
        } ?: return
        if (_ride.value.route != null) return // the user opened another route meanwhile
        resetPhotos(key)
        val progress = prefs.getFloat(KEY_ROUTE_PROGRESS, 0f).toDouble().coerceIn(0.0, route.lengthM)
        AppLog.d(TAG, "Restored route ${describe(route)} at ${(progress / 1000).fmt(2)} km")
        _ride.value = RideState(route = route, progressM = progress)
        followRoute(route, progress)
        restorePhotos(route, key)
    }

    // ------------------------------------------------------------------------------- photos

    /**
     * Asks Panoramax for photos along the route, in ~250 m pieces, a few requests at a time.
     * The result is cached with the route and summarised in the log.
     */
    fun checkPhotos() {
        val route = _ride.value.route ?: return
        val key = routeKey ?: return
        if (_photos.value.checking) return
        val boxes = PhotoCoverage.queryBoxes(route)
        _photos.value = PhotoState(checking = true, total = boxes.size)
        AppLog.d(TAG, "Asking Panoramax for photos along \"${route.name}\" in ${boxes.size} areas")
        photoJob = viewModelScope.launch {
            val provider = PanoramaxProvider(userAgent = USER_AGENT)
            val found = ConcurrentHashMap<String, StreetImage>()
            val failures = AtomicInteger()
            val firstError = AtomicReference<String?>(null)
            val startedMs = SystemClock.elapsedRealtime()
            withContext(Dispatchers.IO) {
                val permits = Semaphore(PHOTO_PARALLEL_REQUESTS)
                boxes.map { box ->
                    async {
                        permits.withPermit {
                            try {
                                val images = provider.search(box, PHOTO_SEARCH_LIMIT)
                                if (images.size >= PHOTO_SEARCH_LIMIT) {
                                    AppLog.w(TAG, "Panoramax: $PHOTO_SEARCH_LIMIT photos (the limit) in $box")
                                }
                                for (img in images) found.putIfAbsent(img.id, img)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failures.incrementAndGet()
                                firstError.compareAndSet(null, e.message ?: e::class.java.simpleName)
                                AppLog.w(TAG, "Panoramax search failed for $box: ${e.message ?: e::class.java.simpleName}")
                            }
                            _photos.update { it.copy(done = it.done + 1) }
                        }
                    }
                }.awaitAll()
            }
            if (_ride.value.route !== route) return@launch // another route was opened meanwhile
            val failed = failures.get()
            AppLog.d(TAG, "Panoramax searches done in ${(SystemClock.elapsedRealtime() - startedMs) / 1000} s, $failed of ${boxes.size} failed")
            if (failed * 3 > boxes.size) {
                _photos.value = PhotoState(
                    error = "Could not reach Panoramax ($failed of ${boxes.size} searches failed: ${firstError.get()}). " +
                        "Check the internet connection and try again.",
                )
                return@launch
            }
            val images = found.values.toList()
            withContext(Dispatchers.IO) {
                runCatching { photoFile.writeText(PhotoCoverage.toJson(key, images)) }
                    .onFailure { AppLog.e(TAG, "Could not cache the photo list", it) }
            }
            val report = withContext(Dispatchers.Default) { PhotoCoverage.analyse(route, images) }
            routeImages = images
            logCoverage(route, images, report)
            _photos.value = PhotoState(report = report, failedRequests = failed)
        }
    }

    private fun resetPhotos(key: String?) {
        photoJob?.cancel()
        photoJob = null
        routeKey = key
        routeImages = emptyList()
        _photos.value = PhotoState()
    }

    private suspend fun restorePhotos(route: Route, key: String) {
        val images = withContext(Dispatchers.IO) {
            if (!photoFile.exists()) return@withContext null
            runCatching { PhotoCoverage.fromJson(photoFile.readText(), key) }.getOrNull()
        } ?: return
        val report = withContext(Dispatchers.Default) { PhotoCoverage.analyse(route, images) }
        if (routeKey != key) return
        routeImages = images
        _photos.value = PhotoState(report = report)
        AppLog.d(
            TAG,
            "Restored ${images.size} cached Panoramax photos: forward coverage ${pct(report.forwardFraction)}",
        )
    }

    private fun logCoverage(route: Route, images: List<StreetImage>, r: PhotoCoverage.Report) {
        AppLog.d(
            TAG,
            "Panoramax: ${images.size} photos in the search areas, ${r.nearbyCount} within " +
                "${PhotoCoverage.MATCH_RADIUS_M.roundToInt()} m of the route (${r.panoramaCount} of them 360°), " +
                "taken ${r.oldest ?: "?"} to ${r.newest ?: "?"}",
        )
        AppLog.d(TAG, "Photos along ${pct(r.coveredFraction)} of the route, facing forward along ${pct(r.forwardFraction)}")
        AppLog.d(
            TAG,
            "Forward coverage per km: " +
                r.forwardPerKm().mapIndexed { km, f -> "$km:${(f * 100).roundToInt()}%" }.joinToString(" "),
        )
        AppLog.d(TAG, "Licences: ${r.licenses}; hosts: ${r.hosts}")
        // A few example photos, so their quality can be judged from the log.
        for (share in listOf(0.25, 0.5, 0.75)) {
            val p = route.at(route.lengthM * share)
            val nearest = images.minByOrNull { (it.lat - p.lat) * (it.lat - p.lat) + (it.lon - p.lon) * (it.lon - p.lon) * 0.4 }
            if (nearest != null) {
                AppLog.d(
                    TAG,
                    "Example at ${(route.lengthM * share / 1000).fmt(1)} km: ${nearest.sdUrl ?: nearest.id} " +
                        "(${if (nearest.isPanorama) "360°" else "flat, azimuth ${nearest.azimuthDeg?.roundToInt()}"}, " +
                        "${nearest.capturedAt?.take(10)}, ${nearest.license})",
                )
            }
        }
    }

    private fun pct(f: Double) = "${(f * 100).roundToInt()} %"

    private fun keyOf(bytes: ByteArray): String =
        CRC32().apply { update(bytes) }.value.toString(16) + "-" + bytes.size

    /** Takes the grade from the route at [progressM]; the end of the route is flat. */
    private fun followRoute(route: Route, progressM: Double) {
        val grade = if (progressM >= route.lengthM) 0.0 else route.at(progressM).gradePercent
        if (abs(grade - _sim.value.gradePercent) >= GRADE_CHANGE_THRESHOLD) {
            _sim.update { it.copy(gradePercent = grade) }
            applyGrade()
        }
    }

    private fun saveProgress(progressM: Double) {
        prefs.edit().putFloat(KEY_ROUTE_PROGRESS, progressM.toFloat()).apply()
    }

    private fun displayName(uri: Uri): String? = try {
        getApplication<Application>().contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    private fun describe(route: Route): String =
        "\"${route.name}\": ${(route.lengthM / 1000).fmt(1)} km, ${route.pointCount} points, " +
            "${route.totalAscentM.fmt(0)} m up, elevation ${if (route.hasElevation) "from the file" else "missing (flat)"}"

    private fun Double.fmt(decimals: Int): String = String.format(Locale.US, "%.${decimals}f", this)

    fun setAutoResistance(on: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_RESISTANCE, on).apply()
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
            if (connection.status.value !is BikeConnection.Status.Connected) {
                // No bike (asleep, reconnecting, not connected): the virtual rider stands still,
                // rather than rolling on down a descent during a break.
                if (physics.speedMs > 0.0) physics.reset()
                if (_sim.value.virtualSpeedKmh != 0.0) _sim.update { it.copy(virtualSpeedKmh = 0.0) }
                continue
            }
            val fresh = now - data.timestampMs < STALE_DATA_MS
            val power = if (fresh) data.powerW ?: 0.0 else 0.0
            val speedMs = physics.step(power, _sim.value.gradePercent, dt)
            _sim.update {
                it.copy(
                    virtualSpeedKmh = speedMs * 3.6,
                    virtualDistanceKm = it.virtualDistanceKm + speedMs * dt / 1000.0,
                )
            }
            val ride = _ride.value
            val route = ride.route
            if (route != null && speedMs > 0.0 && !ride.finished) {
                val progress = (ride.progressM + speedMs * dt).coerceAtMost(route.lengthM)
                _ride.update { it.copy(progressM = progress) }
                followRoute(route, progress)
                if (progress >= route.lengthM) {
                    AppLog.d(TAG, "Route finished")
                    saveProgress(progress)
                } else if (now - lastProgressSaveMs > PROGRESS_SAVE_INTERVAL_MS) {
                    lastProgressSaveMs = now
                    saveProgress(progress)
                }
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
        private const val KEY_AUTO_RESISTANCE = "autoResistance"
        private const val KEY_ROUTE_NAME = "routeName"
        private const val KEY_ROUTE_PROGRESS = "routeProgressM"
        private const val MAX_GPX_BYTES = 30_000_000
        private const val GRADE_CHANGE_THRESHOLD = 0.1
        private const val PROGRESS_SAVE_INTERVAL_MS = 10_000L
        private const val PHOTO_PARALLEL_REQUESTS = 3
        private const val PHOTO_SEARCH_LIMIT = 1000
        private val USER_AGENT =
            "OpenScenicRide/${BuildConfig.VERSION_NAME} (+https://github.com/hofheinz/OpenScenicRide)"
        private const val SCAN_DURATION_MS = 15_000L
        private const val PHYSICS_STEP_MS = 250L
        private const val STALE_DATA_MS = 3_000L
    }
}
