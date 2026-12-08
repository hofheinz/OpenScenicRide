// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import kotlin.math.cos
import kotlinx.coroutines.coroutineScope
import android.graphics.BitmapFactory
import android.graphics.Bitmap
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
import org.openscenicride.app.geo.OpenMeteo
import org.openscenicride.app.imagery.GeoBox
import org.openscenicride.app.imagery.KartaViewProvider
import org.openscenicride.app.imagery.PhotoSources
import org.openscenicride.app.imagery.PanoramaxProvider
import org.openscenicride.app.imagery.PhotoCoverage
import org.openscenicride.app.imagery.PhotoLoader
import org.openscenicride.app.imagery.RideFrames
import org.openscenicride.app.imagery.Sequences
import org.openscenicride.app.imagery.StreetImage
import org.openscenicride.app.imagery.photoUrls
import org.openscenicride.app.library.OfflinePhotos
import org.openscenicride.app.library.RideLibrary
import org.openscenicride.app.ride.RideService
import org.openscenicride.app.ride.Run
import org.openscenicride.app.ride.RunRecorder
import org.openscenicride.app.sim.World
import org.openscenicride.app.route.BRouter
import org.openscenicride.app.route.Climb
import org.openscenicride.app.scene.Heightmap
import org.openscenicride.app.scene.Landscape
import org.openscenicride.app.scene.MapFeatures
import org.openscenicride.app.scene.OsmTiles
import org.openscenicride.app.scene.VectorTile
import org.openscenicride.app.scene.Palette
import org.openscenicride.app.scene.TerrainTiles
import org.openscenicride.app.log.AppLog
import org.openscenicride.app.route.GeoPoint
import org.openscenicride.app.route.GpxWriter
import org.openscenicride.app.route.Route
import org.openscenicride.app.util.Http
import org.openscenicride.app.sim.ResistanceMapper
import org.openscenicride.app.sim.RiderPhysics
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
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
        /** Moving time of the current run from the start; null when the route was not started from 0. */
        val movingSeconds: Double? = null,
        /** Said at the finish: time, personal best or gap to it. */
        val finishNote: String? = null,
    ) {
        val finished: Boolean get() = route != null && progressM >= route.lengthM
    }

    /** The best earlier run of this route, raced as a ghost. */
    data class GhostState(
        /** Where the ghost is now (m along the route). */
        val distanceM: Double,
        /** Seconds behind (+) or ahead (−) of the ghost at this point of the route. */
        val gapS: Double?,
        val bestSeconds: Double,
    )

    private val _ghost = MutableStateFlow<GhostState?>(null)
    val ghost: StateFlow<GhostState?> = _ghost.asStateFlow()
    private var recorder: RunRecorder? = null
    private var ghostRun: Run? = null

    /** Where the ride happens (Earth, Moon, Mars, Storm): physics and resistance. */
    private val _world = MutableStateFlow(
        prefs.getString(KEY_WORLD, null)?.let { n -> World.entries.firstOrNull { it.name == n } } ?: World.EARTH,
    )
    val world: StateFlow<World> = _world.asStateFlow()
    private var worldClockS = 0.0
    private var lastWindUpdateMs = 0L

    fun setWorld(world: World) {
        if (world == _world.value) return
        _world.value = world
        prefs.edit().putString(KEY_WORLD, world.name).apply()
        AppLog.d(TAG, "World: ${world.label}")
        val route = _ride.value.route
        // A run is timed in one world: start it again if nothing was ridden yet, else it stops counting.
        if (route != null && _ride.value.progressM == 0.0) armRun(route, routeKey) else recorder?.invalidate()
        applyGrade()
        recolourLandscape()
    }

    /** Starts timing a run from the route's start, with the best earlier run as the ghost. */
    private fun armRun(route: Route, key: String?) {
        recorder = RunRecorder(route.lengthM, _world.value.name, System.currentTimeMillis())
        ghostRun = null
        _ghost.value = null
        _ride.update { it.copy(movingSeconds = 0.0, finishNote = null) }
        if (key == null) return
        val world = _world.value.name
        viewModelScope.launch {
            val best = withContext(Dispatchers.IO) { runCatching { rideLibrary.bestRun(key, world) }.getOrNull() }
            if (routeKey != key || best == null) return@launch
            ghostRun = best
            _ghost.value = GhostState(0.0, 0.0, best.movingSeconds)
            AppLog.d(TAG, "Ghost: best run ${Run.clock(best.movingSeconds)} (${best.world})")
        }
    }

    private fun finishRun(rec: RunRecorder) {
        recorder = null
        val run = rec.finish()
        if (!rec.valid || !run.finished) return
        val key = routeKey ?: return
        val previous = ghostRun
        val worldText = if (run.world == World.EARTH.name) "" else " on ${_world.value.label}"
        AppLog.d(TAG, "Run finished in ${Run.clock(run.movingSeconds)}$worldText (best before: ${previous?.movingSeconds?.let { Run.clock(it) }})")
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { rideLibrary.saveRun(key, run) } }
            refreshLibrary()
            val time = Run.clock(run.movingSeconds)
            val note = when {
                previous == null -> "Finished in $time$worldText. Next time you race this ride as a ghost."
                run.movingSeconds < previous.movingSeconds ->
                    "New personal best$worldText: $time (${Run.gap(run.movingSeconds - previous.movingSeconds)})!"
                else -> "Finished in $time$worldText, ${Run.gap(run.movingSeconds - previous.movingSeconds)} " +
                    "behind your best (${Run.clock(previous.movingSeconds)})."
            }
            _ride.update { it.copy(finishNote = note) }
        }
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

    /** Searching an area for photo sequences to ride along ("photo rides"). */
    data class PhotoRidesState(
        val searching: Boolean = false,
        val step: String? = null,
        val done: Int = 0,
        val total: Int = 0,
        val place: OpenMeteo.Place? = null,
        val sequences: List<Sequences.Summary> = emptyList(),
        val searched: Boolean = false,
        /** Id of the sequence being turned into a route, if any. */
        val building: String? = null,
        val error: String? = null,
        /** The sequence being previewed (slideshow and map), if any. */
        val preview: PreviewState? = null,
        /** Better lengths than the search's estimate, as they become known, by sequence id. */
        val details: Map<String, SequenceDetail> = emptyMap(),
        /** Where sequences are loaded: the search area with a margin, so a ride stays near the place. */
        val area: GeoBox? = null,
        /** Photo collections (photos from different days) left out of the list. */
        val scatteredHidden: Int = 0,
        /** Services that did not answer while others did (their results are missing). */
        val sourceNote: String? = null,
    )

    /**
     * What is known about a sequence's length beyond the search sample: the catalogue's own
     * figures, and the length of the stretch that would actually be ridden once it was loaded.
     */
    data class SequenceDetail(
        val lengthKm: Double? = null,
        val photoCount: Int? = null,
        val rideLengthM: Double? = null,
        /** The whole sequence lies within the search area, so its catalogue length is the ride's. */
        val wholeInArea: Boolean = false,
    )

    /** A sequence loaded for a look before riding it. */
    data class PreviewState(
        /** The sequence id (search results) or the ride id (library). */
        val key: String,
        val title: String,
        /** Set for search results; null for rides from the library. */
        val summary: Sequences.Summary? = null,
        val loading: Boolean = true,
        /** The photos of the stretch that would be ridden, in order. */
        val run: List<StreetImage> = emptyList(),
        val frames: List<Sequences.Frame> = emptyList(),
        val path: List<Pair<Double, Double>> = emptyList(),
        val error: String? = null,
    )

    /** Rides kept on the phone: history (automatic) and favourites (by hand). */
    private val rideLibrary = RideLibrary(File(app.filesDir, "library"))
    private val _library = MutableStateFlow<List<RideLibrary.Entry>>(emptyList())
    val library: StateFlow<List<RideLibrary.Entry>> = _library.asStateFlow()

    /** Search radius (km) and road filter of the Rides tab; remembered between sessions. */
    private val _ridesRadiusKm = MutableStateFlow(prefs.getInt(KEY_RIDES_RADIUS_KM, DEFAULT_RIDES_RADIUS_KM))
    val ridesRadiusKm: StateFlow<Int> = _ridesRadiusKm.asStateFlow()
    private val _roadFilter = MutableStateFlow(
        prefs.getString(KEY_ROAD_FILTER, null)
            ?.let { name -> Sequences.RoadFilter.entries.firstOrNull { it.name == name } }
            ?: Sequences.RoadFilter.ALL,
    )
    val roadFilter: StateFlow<Sequences.RoadFilter> = _roadFilter.asStateFlow()

    /** Which photo services the ride search uses (both by default). */
    private val _photoSources = MutableStateFlow(
        prefs.getString(KEY_PHOTO_SOURCES, null)?.let { n -> PhotoSources.entries.firstOrNull { it.name == n } } ?: PhotoSources.BOTH,
    )
    val photoSources: StateFlow<PhotoSources> = _photoSources.asStateFlow()

    fun setPhotoSources(sources: PhotoSources) {
        _photoSources.value = sources
        prefs.edit().putString(KEY_PHOTO_SOURCES, sources.name).apply()
    }

    /** Order of the search results: nearest first (default) or longest first. */
    private val _sortNearest = MutableStateFlow(prefs.getBoolean(KEY_SORT_NEAREST, true))
    val sortNearest: StateFlow<Boolean> = _sortNearest.asStateFlow()

    fun setSortNearest(nearest: Boolean) {
        _sortNearest.value = nearest
        prefs.edit().putBoolean(KEY_SORT_NEAREST, nearest).apply()
    }

    /** Downloads and caches street photos; shared by the preview and (soon) the ride player. */
    private val photoLoaderLazy = lazy { PhotoLoader(getApplication(), USER_AGENT) }
    val photoLoader: PhotoLoader by photoLoaderLazy

    /** The last sequence loaded, so "Ride this" after a preview does not download it again. */
    private var loadedSequence: Pair<String, List<StreetImage>>? = null
    private var previewJob: Job? = null

    private val _rides = MutableStateFlow(PhotoRidesState())
    val rides: StateFlow<PhotoRidesState> = _rides.asStateFlow()

    /** Goes up by one whenever a photo ride is ready, so the UI can switch to the Bike tab. */
    private val _rideReady = MutableStateFlow(0)
    val rideReady: StateFlow<Int> = _rideReady.asStateFlow()

    /** Kept for the photo player (milestone 3); also cached on disk next to the route. */
    private var routeImages: List<StreetImage> = emptyList()
    private val photoFile = File(app.filesDir, "routes/current-photos.json")
    private var photoJob: Job? = null

    private val physics = RiderPhysics()
    private var rideServiceRunning = false
    private var scanTimeout: Job? = null

    init {
        AppLog.d(
            TAG,
            "OpenScenicRide ${BuildConfig.VERSION_NAME} on ${Build.MANUFACTURER} ${Build.MODEL}, " +
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        )
        viewModelScope.launch { restoreRoute() }
        viewModelScope.launch { refreshLibrary() }
        viewModelScope.launch { runPhysics() }
        viewModelScope.launch {
            // Keep the ride alive in the background while a bike is (or is becoming) connected.
            connection.status.collect { status ->
                val bike = when (status) {
                    is BikeConnection.Status.Connecting -> status.deviceName
                    is BikeConnection.Status.Connected -> status.deviceName
                    is BikeConnection.Status.Reconnecting -> status.last.deviceName
                    else -> null
                }
                if (bike != null && !rideServiceRunning) {
                    rideServiceRunning = true
                    RideService.start(getApplication(), bike)
                } else if (bike == null && rideServiceRunning) {
                    rideServiceRunning = false
                    RideService.stop(getApplication())
                }
            }
        }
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
            try {
                val app = getApplication<Application>()
                val (bytes, fallbackName) = withContext(Dispatchers.IO) {
                    val data = app.contentResolver.openInputStream(uri)?.use { input ->
                        val d = input.readBytes()
                        if (d.size > MAX_GPX_BYTES) error("The file is larger than ${MAX_GPX_BYTES / 1_000_000} MB")
                        d
                    } ?: error("The file could not be opened")
                    data to (displayName(uri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Route")
                }
                installRoute(bytes, fallbackName, details = { route ->
                    RideLibrary.Details(route.name, RideLibrary.SOURCE_FILE, route.lengthM, route.totalAscentM)
                })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Could not open the route", e)
                _ride.update { it.copy(loading = false, error = e.message ?: "The route could not be read") }
            }
        }
    }

    /**
     * Makes [bytes] (a GPX file) the current route: parses it, keeps a copy, resets progress and
     * photos. [photos], when given, are the photos already known along it (photo rides).
     */
    private suspend fun installRoute(
        bytes: ByteArray,
        fallbackName: String,
        photos: List<StreetImage>? = null,
        /** How to describe the ride in the library; null to leave the library alone. */
        details: ((Route) -> RideLibrary.Details)? = null,
    ): Route {
        val key = keyOf(bytes)
        val route = withContext(Dispatchers.IO) {
            val r = Route.fromGpx(bytes, fallbackName)
            routeFile.parentFile?.mkdirs()
            routeFile.writeBytes(bytes)
            photoFile.delete()
            if (photos != null) photoFile.writeText(PhotoCoverage.toJson(key, photos))
            if (details != null) {
                runCatching { rideLibrary.record(bytes, photos, details(r), System.currentTimeMillis()) }
                    .onFailure { AppLog.e(TAG, "Could not add the ride to the history", it) }
            }
            r
        }
        if (details != null) refreshLibrary()
        AppLog.d(TAG, "Opened route ${describe(route)}")
        resetPhotos(key)
        prefs.edit().putString(KEY_ROUTE_NAME, route.name).putFloat(KEY_ROUTE_PROGRESS, 0f).apply()
        _ride.value = RideState(route = route)
        armRun(route, key)
        // Riding a route almost always means the resistance should follow it.
        if (!_sim.value.autoResistance) setAutoResistance(true)
        followRoute(route, 0.0)
        if (photos != null) {
            val report = withContext(Dispatchers.Default) { PhotoCoverage.analyse(route, photos) }
            routeImages = photos
            logCoverage(route, photos, report)
            _photos.value = PhotoState(report = report)
            updateRideFrames(route, photos, key)
        }
        return route
    }

    /**
     * Makes the section from [fromM] to [toM] of the current route a route of its own: written as
     * GPX, kept in the history (the full route stays there too), with the same photos.
     */
    fun trimRoute(fromM: Double, toM: Double) {
        val route = _ride.value.route ?: return
        if (toM - fromM < Route.MIN_LENGTH_M) return
        val photos = routeImages.takeIf { it.isNotEmpty() }
        viewModelScope.launch {
            try {
                val fromKm = (fromM / 1000).fmt(1)
                val toKm = (toM / 1000).fmt(1)
                val baseName = route.name.replace(Regex(" \\(km [0-9.]+–[0-9.]+\\)$"), "")
                val name = "$baseName (km $fromKm–$toKm)"
                val gpx = withContext(Dispatchers.Default) {
                    GpxWriter.write(name, "Section km $fromKm–$toKm of “${route.name}”.", route.slice(fromM, toM)).toByteArray()
                }
                val old = routeKey?.let { key -> _library.value.firstOrNull { it.id == key } }
                AppLog.d(TAG, "Route shortened to km $fromKm–$toKm")
                installRoute(gpx, name, photos = photos, details = { r ->
                    (old?.details ?: RideLibrary.Details(name, RideLibrary.SOURCE_FILE, 0.0, 0.0))
                        .copy(name = name, lengthM = r.lengthM, ascentM = r.totalAscentM)
                })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Could not shorten the route", e)
                _ride.update { it.copy(error = "Could not shorten the route: ${e.message}") }
            }
        }
    }

    /** Puts the rider at [distanceM] along the route (before or during a ride). */
    fun jumpTo(distanceM: Double) {
        val route = _ride.value.route ?: return
        val d = distanceM.coerceIn(0.0, route.lengthM)
        _ride.update { it.copy(progressM = d) }
        // Back to the start: a new run; anywhere else: this run no longer counts.
        if (d == 0.0) armRun(route, routeKey) else recorder?.invalidate()
        saveProgress(d)
        followRoute(route, d)
        AppLog.d(TAG, "Moved to ${(d / 1000).fmt(2)} km")
    }

    fun restartRoute() {
        val route = _ride.value.route ?: return
        _ride.update { it.copy(progressM = 0.0) }
        saveProgress(0.0)
        armRun(route, routeKey)
        physics.reset()
        followRoute(route, 0.0)
        AppLog.d(TAG, "Route restarted")
    }

    fun closeRoute() {
        _rideViewOpen.value = false
        recorder = null
        ghostRun = null
        _ghost.value = null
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
        if (progress == 0.0) armRun(route, key)
        followRoute(route, progress)
        restorePhotos(route, key)
    }

    // ------------------------------------------------------------------------------- photos

    /** Photos from several services over several areas, and how each service fared. */
    private class MultiSearch(
        val photos: Collection<StreetImage>,
        /** Searches per service that failed, and the first error of each. */
        val failures: Map<String, Int>,
        val firstErrors: Map<String, String>,
        val requestsPerService: Int,
        val full: Int,
    ) {
        fun failed(service: String) = (failures[service] ?: 0) * 3 > requestsPerService
    }

    /**
     * Searches every box with every service, a few requests at a time. A service failing does
     * not fail the others; [onDone] is called after each request.
     */
    private suspend fun searchAll(services: Set<String>, boxes: List<GeoBox>, limit: Int, onDone: () -> Unit): MultiSearch {
        val providers = services.map { PhotoSources.provider(it, USER_AGENT) }
        val found = ConcurrentHashMap<String, StreetImage>()
        val failures = ConcurrentHashMap<String, AtomicInteger>()
        val firstErrors = ConcurrentHashMap<String, String>()
        val full = AtomicInteger()
        withContext(Dispatchers.IO) {
            val permits = Semaphore(PHOTO_PARALLEL_REQUESTS)
            providers.flatMap { p -> boxes.map { p to it } }.map { (provider, box) ->
                async {
                    permits.withPermit {
                        try {
                            val images = provider.search(box, limit)
                            if (images.size >= limit) full.incrementAndGet()
                            for (img in images) found.putIfAbsent(img.id, img)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            val n = failures.getOrPut(provider.name) { AtomicInteger() }.incrementAndGet()
                            val message = e.message ?: e::class.java.simpleName
                            firstErrors.putIfAbsent(provider.name, message)
                            if (n <= 2) AppLog.w(TAG, "${provider.name} search failed for $box: $message")
                        }
                        onDone()
                    }
                }
            }.awaitAll()
        }
        val counts = found.values.groupingBy { it.source }.eachCount()
        AppLog.d(
            TAG,
            "Searched ${boxes.size} areas with ${services.joinToString()}: " +
                services.joinToString { "$it ${counts[it] ?: 0} photos, ${failures[it]?.get() ?: 0} failed" },
        )
        return MultiSearch(found.values, failures.mapValues { it.value.get() }, firstErrors, boxes.size, full.get())
    }

    /** "KartaView did not answer (…)" for the services that failed, or null. */
    private fun failureNote(search: MultiSearch, services: Set<String>): String? =
        services.filter { search.failed(it) }.takeIf { it.isNotEmpty() }?.joinToString("; ") {
            "$it did not answer (${search.firstErrors[it]})"
        }

    /**
     * Asks Panoramax and KartaView for photos along the route, in ~250 m pieces, a few
     * requests at a time.
     * The result is cached with the route and summarised in the log.
     */
    fun checkPhotos() {
        val route = _ride.value.route ?: return
        val key = routeKey ?: return
        if (_photos.value.checking) return
        val boxes = PhotoCoverage.queryBoxes(route)
        val services = PhotoSources.BOTH.names
        _photos.value = PhotoState(checking = true, total = boxes.size * services.size)
        AppLog.d(TAG, "Asking ${services.joinToString(" and ")} for photos along \"${route.name}\" in ${boxes.size} areas")
        photoJob = viewModelScope.launch {
            val startedMs = SystemClock.elapsedRealtime()
            val search = searchAll(services, boxes, PHOTO_SEARCH_LIMIT) { _photos.update { it.copy(done = it.done + 1) } }
            if (_ride.value.route !== route) return@launch // another route was opened meanwhile
            val failed = search.failures.values.sum()
            AppLog.d(TAG, "Photo searches done in ${(SystemClock.elapsedRealtime() - startedMs) / 1000} s, $failed failed")
            if (services.all { search.failed(it) }) {
                _photos.value = PhotoState(
                    error = "Could not reach the photo services (${failureNote(search, services)}). " +
                        "Check the internet connection and try again.",
                )
                return@launch
            }
            failureNote(search, services)?.let { AppLog.w(TAG, it) }
            val images = search.photos.toList()
            withContext(Dispatchers.IO) {
                runCatching { photoFile.writeText(PhotoCoverage.toJson(key, images)) }
                    .onFailure { AppLog.e(TAG, "Could not cache the photo list", it) }
            }
            val report = withContext(Dispatchers.Default) { PhotoCoverage.analyse(route, images) }
            routeImages = images
            logCoverage(route, images, report)
            _photos.value = PhotoState(report = report, failedRequests = failed)
            updateRideFrames(route, images, key)
            withContext(Dispatchers.IO) {
                runCatching { if (rideLibrary.contains(key)) rideLibrary.savePhotos(key, images) }
            }
            refreshLibrary()
        }
    }

    // ---------------------------------------------------------------------------- photo rides

    /**
     * Looks up [query] as a place, samples the chosen photo services around it and lists the
     * photo sequences found, longest first.
     */
    fun setRidesRadius(km: Int) {
        _ridesRadiusKm.value = km
        prefs.edit().putInt(KEY_RIDES_RADIUS_KM, km).apply()
    }

    fun setRoadFilter(filter: Sequences.RoadFilter) {
        _roadFilter.value = filter
        prefs.edit().putString(KEY_ROAD_FILTER, filter.name).apply()
    }

    fun findPhotoRides(query: String) {
        val q = query.trim()
        if (q.isEmpty() || _rides.value.searching || _rides.value.building != null) return
        viewModelScope.launch {
            _rides.value = PhotoRidesState(searching = true, step = "Looking up “$q”…")
            try {
                val place = withContext(Dispatchers.IO) { OpenMeteo(USER_AGENT).findPlace(q) }
                if (place == null) {
                    _rides.value = PhotoRidesState(searched = true, error = "No place called “$q” was found.")
                    return@launch
                }
                // Larger areas use larger cells, so a search stays at 16 to 100 requests.
                val radiusM = _ridesRadiusKm.value * 1000.0
                val cells = kotlin.math.ceil(2 * radiusM / DISCOVERY_CELL_M).toInt().coerceIn(4, 10)
                val cellM = 2 * radiusM / cells
                val perCell = if (cellM > 2500.0) DISCOVERY_LIMIT_PER_LARGE_CELL else DISCOVERY_LIMIT_PER_CELL
                val boxes = Sequences.discoveryBoxes(place.lat, place.lon, radiusM, cellM)
                AppLog.d(
                    TAG,
                    "Photo rides: ${place.name} (${place.detail}) at ${place.lat}, ${place.lon}; " +
                        "${_ridesRadiusKm.value} km around, ${boxes.size} searches",
                )
                val services = _photoSources.value.names
                _rides.update {
                    it.copy(place = place, step = "Searching ${services.joinToString(" and ")} around ${place.name}…", total = boxes.size * services.size)
                }
                val search = searchAll(services, boxes, perCell) { _rides.update { it.copy(done = it.done + 1) } }
                if (services.all { search.failed(it) }) {
                    _rides.value = PhotoRidesState(place = place, searched = true, error = "Could not search: ${failureNote(search, services)}.")
                    return@launch
                }
                val sourceNote = failureNote(search, services)
                val all = withContext(Dispatchers.Default) {
                    // Sampled photos of one sequence are often a cell apart; count gaps that size.
                    Sequences.summarise(search.photos, place.lat, place.lon, sampleMaxGapM = maxOf(2000.0, 2 * cellM))
                        .filter { it.estimatedLengthM >= MIN_SEQUENCE_SEEN_M }
                }
                val (scattered, summaries) = all.partition { it.scattered }
                for (sq in scattered) {
                    AppLog.d(TAG, "  left out ${sq.id} (${sq.host}): photos over ${sq.timeSpanHours?.roundToInt()} h, a collection, not a ride")
                }
                AppLog.d(
                    TAG,
                    "Photo rides: ${search.photos.size} photos sampled, ${search.failures.values.sum()} searches failed, ${search.full} areas " +
                        "hit the sample limit; ${summaries.size} sequences of ${MIN_SEQUENCE_SEEN_M.roundToInt()} m or more",
                )
                for (sq in summaries.take(10)) {
                    AppLog.d(
                        TAG,
                        "  ${sq.id}: ~${(sq.estimatedLengthM / 1000).fmt(1)} km estimated (≥${(sq.lengthSeenM / 1000).fmt(1)} km seen), " +
                            "${sq.photosSeen} photos, ${sq.source}, " +
                            "${(sq.panoramaShare * 100).roundToInt()} % 360°, ${sq.firstDate}, ${sq.host}, " +
                            "${sq.typicalSpeedKmh?.roundToInt() ?: "?"} km/h (${sq.travel.label}), " +
                            "${(sq.distanceFromCentreM / 1000).fmt(1)} km from the centre",
                    )
                }
                val listed = summaries.take(MAX_SEQUENCES_LISTED)
                val known = _rides.value.details
                // Load sequences within the area searched (plus 1 km), so a ride stays near the place
                // even when its sequence goes on for hundreds of kilometres, and so the length
                // estimate (made from the same area) matches the ride.
                val loadRadiusM = radiusM + LOAD_MARGIN_M
                val dLat = loadRadiusM / 111_195.0
                val dLon = loadRadiusM / (111_195.0 * kotlin.math.cos(Math.toRadians(place.lat)))
                val area = GeoBox(place.lon - dLon, place.lat - dLat, place.lon + dLon, place.lat + dLat)
                _rides.value = PhotoRidesState(
                    place = place, sequences = listed, searched = true, details = known,
                    area = area, scatteredHidden = scattered.size, sourceNote = sourceNote,
                )
                // The catalogue lengths are a Panoramax feature.
                fetchSequenceDetails(listed.filter { it.source == PanoramaxProvider.NAME }, area)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Photo ride search failed", e)
                _rides.value = PhotoRidesState(searched = true, error = e.message ?: "The search failed")
            }
        }
    }

    /**
     * Asks the catalogue for each listed sequence's metadata, a few at a time, so the list can
     * show real lengths instead of estimates. Best effort: failures only leave the estimate.
     */
    private fun fetchSequenceDetails(listed: List<Sequences.Summary>, area: GeoBox) {
        viewModelScope.launch {
            val provider = PanoramaxProvider(userAgent = USER_AGENT)
            val permits = Semaphore(PHOTO_PARALLEL_REQUESTS)
            val keysLogged = AtomicInteger()
            val found = AtomicInteger()
            withContext(Dispatchers.IO) {
                listed.map { summary ->
                    async {
                        permits.withPermit {
                            try {
                                val info = provider.sequenceInfo(summary.id)
                                if (keysLogged.getAndIncrement() == 0) {
                                    AppLog.d(TAG, "Sequence metadata fields: ${info.keys.sorted().joinToString(", ")}")
                                }
                                if (info.lengthKm != null || info.photoCount != null) {
                                    found.incrementAndGet()
                                    val e = info.extent
                                    val inside = e != null && e.west >= area.west && e.east <= area.east &&
                                        e.south >= area.south && e.north <= area.north
                                    _rides.update { state ->
                                        val old = state.details[summary.id] ?: SequenceDetail()
                                        val new = old.copy(lengthKm = info.lengthKm, photoCount = info.photoCount, wholeInArea = inside)
                                        state.copy(details = state.details + (summary.id to new))
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                if (keysLogged.getAndIncrement() == 0) {
                                    AppLog.w(TAG, "Sequence metadata not available: ${e.message ?: e::class.java.simpleName}")
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
            AppLog.d(TAG, "Sequence metadata: lengths or photo counts for ${found.get()} of ${listed.size} sequences")
        }
    }

    /** Loads a sequence for a look: photos along the stretch that would be ridden, and a map. */
    fun previewSequence(summary: Sequences.Summary) {
        if (_rides.value.building != null || _rides.value.searching) return
        previewJob?.cancel()
        _rides.update { it.copy(preview = PreviewState(summary.id, summaryTitle(summary), summary), error = null) }
        previewJob = viewModelScope.launch {
            try {
                val ordered = loadSequence(summary)
                checkPhotosArrive(summary, ordered)
                val run = Sequences.longestRun(ordered)
                val frames = withContext(Dispatchers.Default) { Sequences.frames(run, spacingM = PREVIEW_FRAME_SPACING_M) }
                val path = Sequences.ridePath(ordered)
                AppLog.d(
                    TAG,
                    "Preview of ${summary.id}: ${ordered.size} photos, ride stretch ${run.size} photos, " +
                        "${frames.size} slideshow frames; first photo ${run.firstOrNull()?.sdUrl}",
                )
                _rides.update {
                    if (it.preview?.key != summary.id) it
                    else it.copy(preview = it.preview.copy(loading = false, run = run, frames = frames, path = path))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Could not load sequence ${summary.id} for a preview", e)
                _rides.update {
                    if (it.preview?.key != summary.id) it
                    else it.copy(preview = it.preview.copy(loading = false, error = e.message ?: "Could not load the photos"))
                }
            }
        }
    }

    fun closePreview() {
        previewJob?.cancel()
        _rides.update { it.copy(preview = null) }
    }

    /** A ride built from a sequence, ready to install or keep. */
    private class BuiltRide(
        val gpx: ByteArray,
        val name: String,
        val photos: List<StreetImage>,
        val details: (Route) -> RideLibrary.Details,
        val elevationNote: String?,
    )

    /**
     * Builds a ride from a sequence: loads its photos near the place (or reuses the preview's),
     * takes the longest stretch without gaps, adds elevations from Open-Meteo and writes GPX.
     * If the elevation service fails, the ride is flat with a note.
     */
    private suspend fun buildSequenceRide(summary: Sequences.Summary): BuiltRide {
        val ordered = loadSequence(summary)
        checkPhotosArrive(summary, ordered)
        val path = Sequences.ridePath(ordered)
        if (path.size < 2) error("This sequence has too few photos in a row to ride along")

        // The elevation model has 90 m cells; ask for a point every 90 m and let the
        // route interpolate the rest. 11 km is then ~125 points (2 requests), not ~730.
        val sampled = OpenMeteo.sampleForElevation(path)
        _rides.update { it.copy(step = "Fetching elevations (${sampled.size} points)…") }
        var elevationNote: String? = null
        val elevationAt = HashMap<Int, Double>()
        try {
            val values = withContext(Dispatchers.IO) {
                OpenMeteo(USER_AGENT).elevations(sampled.map { path[it] }) { seconds ->
                    AppLog.w(TAG, "Elevation service busy; waiting $seconds s")
                    _rides.update { it.copy(step = "The elevation service is busy; trying again in $seconds s…") }
                }
            }
            sampled.forEachIndexed { k, i -> values[k]?.let { elevationAt[i] = it } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e(TAG, "No elevations for this ride; it will be flat", e)
            elevationNote = "The elevation service did not answer (${e.message}), so this ride is flat. " +
                "Build it again later to get its hills."
        }
        val points = path.mapIndexed { i, (lat, lon) -> GeoPoint(lat, lon, elevationAt[i]) }
        val placeName = _rides.value.place?.name
        val name = listOfNotNull("Photo ride" + (placeName?.let { " near $it" } ?: ""), summary.firstDate).joinToString(", ")
        val description = "Along ${summary.source} sequence ${summary.id} (photos by ${summary.source} contributors, " +
            "CC BY-SA 4.0). ${OpenMeteo.ELEVATION_CREDIT}."
        val gpx = GpxWriter.write(name, description, points).toByteArray()
        AppLog.d(
            TAG,
            "Photo ride from sequence ${summary.id}: ${ordered.size} photos, ${path.size} route points, ${elevationAt.size} elevations",
        )
        val speed = Sequences.typicalSpeedKmh(ordered) ?: summary.typicalSpeedKmh
        return BuiltRide(gpx, name, ordered, { route ->
            RideLibrary.Details(
                name = name,
                source = if (summary.source == KartaViewProvider.NAME) RideLibrary.SOURCE_KARTAVIEW else RideLibrary.SOURCE_PANORAMAX,
                lengthM = route.lengthM,
                ascentM = route.totalAscentM,
                sequenceId = summary.id,
                place = placeName,
                capturedOn = summary.firstDate,
                travel = Sequences.Travel.of(speed).name,
                typicalSpeedKmh = speed,
                panoramaShare = summary.panoramaShare,
            )
        }, elevationNote)
    }

    /** Builds a ride from a sequence and makes it the current route. */
    fun rideSequence(summary: Sequences.Summary) {
        if (_rides.value.building != null || _rides.value.searching) return
        _rides.update { it.copy(building = summary.id, step = "Loading the photos of this sequence…", error = null) }
        viewModelScope.launch {
            try {
                val built = buildSequenceRide(summary)
                installRoute(built.gpx, built.name, photos = built.photos, details = built.details)
                if (built.elevationNote != null) _ride.update { it.copy(error = built.elevationNote) }
                _rides.update { it.copy(building = null, step = null, preview = null) }
                _rideReady.update { it + 1 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Could not build a ride from sequence ${summary.id}", e)
                _rides.update { it.copy(building = null, step = null, error = "Could not build this ride: ${e.message}") }
            }
        }
    }

    /** Builds a ride from a sequence and keeps it as a favourite, without riding it now. */
    fun saveSequenceAsFavorite(summary: Sequences.Summary) {
        if (_rides.value.building != null || _rides.value.searching) return
        _rides.update { it.copy(building = summary.id, step = "Saving this ride as a favourite…", error = null) }
        viewModelScope.launch {
            try {
                val built = buildSequenceRide(summary)
                withContext(Dispatchers.IO) {
                    val route = Route.fromGpx(built.gpx, built.name)
                    val entry = rideLibrary.record(built.gpx, built.photos, built.details(route), System.currentTimeMillis())
                    rideLibrary.setFavorite(entry.id, true)
                }
                refreshLibrary()
                AppLog.d(TAG, "Saved sequence ${summary.id} as a favourite")
                _rides.update { it.copy(building = null, step = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Could not save sequence ${summary.id}", e)
                _rides.update { it.copy(building = null, step = null, error = "Could not save this ride: ${e.message}") }
            }
        }
    }

    /**
     * KartaView's photo storage fails for parts of its collection (its issues #398, #399, #406):
     * try a few photos spread over the stretch; if none loads, say so instead of showing a
     * preview or building a ride without photos.
     */
    private suspend fun checkPhotosArrive(summary: Sequences.Summary, ordered: List<StreetImage>) {
        if (summary.source != KartaViewProvider.NAME) return
        val run = Sequences.longestRun(ordered).ifEmpty { ordered }
        val probes = listOf(0, run.size / 2, run.size - 1).distinct().mapNotNull { run.getOrNull(it) }
        for (p in probes) if (photoLoader.loadFirst(p.photoUrls()) != null) return
        val why = probes.firstOrNull()?.photoUrls()?.firstNotNullOfOrNull { photoLoader.errorFor(it) } ?: "no answer"
        AppLog.w(TAG, "KartaView sequence ${summary.id}: none of ${probes.size} test photos loaded ($why)")
        error(
            "KartaView did not deliver the photos of this sequence ($why). Its photo storage has been failing " +
                "for parts of its collection since 2025; the app cannot fix that. Try another sequence, or Panoramax.",
        )
    }

    /** The library entry of the current route, if it is in the library. */
    fun currentLibraryEntry(entries: List<RideLibrary.Entry>): RideLibrary.Entry? = routeKey?.let { k -> entries.firstOrNull { it.id == k } }

    /** The library entry made from this sequence, if it was ridden or saved before. */
    fun libraryEntryFor(sequenceId: String): RideLibrary.Entry? =
        _library.value.firstOrNull { it.details.sequenceId == sequenceId }

    /** All photos of a sequence, in order; reused when the same sequence was loaded last. */
    private suspend fun loadSequence(summary: Sequences.Summary): List<StreetImage> {
        loadedSequence?.let { (id, photos) -> if (id == summary.id) return photos }
        val area = _rides.value.area
        val provider = PhotoSources.provider(summary.source, USER_AGENT)
        // KartaView can only be asked by area: page through the part where the sequence was seen
        // (plus 3 km), not the whole search area.
        val box = if (provider is KartaViewProvider) {
            val e = summary.extent
            if (e != null && area != null) {
                val m = 3000.0 / 111_195.0
                GeoBox(maxOf(area.west, e.west - m * 1.6), maxOf(area.south, e.south - m), minOf(area.east, e.east + m * 1.6), minOf(area.north, e.north + m))
            } else {
                area
            }
        } else {
            area
        }
        var photos = withContext(Dispatchers.IO) { provider.sequence(summary.id, SEQUENCE_LIMIT, box) }
        if (photos.isEmpty() && area != null && provider is PanoramaxProvider) {
            // In case the catalogue does not combine the two filters: load without the area.
            AppLog.w(TAG, "Sequence ${summary.id}: nothing within the search area; loading without it")
            photos = withContext(Dispatchers.IO) { provider.sequence(summary.id, SEQUENCE_LIMIT) }
        }
        if (photos.size >= SEQUENCE_LIMIT) AppLog.w(TAG, "Sequence ${summary.id} has $SEQUENCE_LIMIT photos or more; using the first ones")
        val ordered = withContext(Dispatchers.Default) { Sequences.order(photos) }
        AppLog.d(
            TAG,
            "Loaded sequence ${summary.id}: ${photos.size} photos, ordered by " +
                (if (photos.isNotEmpty() && photos.all { it.rank != null }) "rank" else "capture time") +
                ", ${(Sequences.pathLength(ordered) / 1000).fmt(1)} km",
        )
        val rideLength = Sequences.pathLength(Sequences.longestRun(ordered))
        if (rideLength < Sequences.MIN_RIDE_M) {
            AppLog.w(TAG, "Sequence ${summary.id}: longest stretch near the place is ${rideLength.roundToInt()} m; not a ride")
            error(
                "Its photos near ${_rides.value.place?.name ?: "this place"} do not form a continuous ride " +
                    "(the longest stretch is ${rideLength.roundToInt()} m). It may be a collection of single photos, " +
                    "for example from a mapping app.",
            )
        }
        loadedSequence = summary.id to ordered
        _rides.update { state ->
            val old = state.details[summary.id] ?: SequenceDetail()
            state.copy(details = state.details + (summary.id to old.copy(rideLengthM = rideLength)))
        }
        return ordered
    }

    // ------------------------------------------------------------------------------ library

    private suspend fun refreshLibrary() {
        _library.value = withContext(Dispatchers.IO) {
            runCatching { rideLibrary.list() }.onFailure { AppLog.e(TAG, "Could not read the ride library", it) }.getOrDefault(emptyList())
        }
    }

    private fun libraryAction(what: String, action: (RideLibrary) -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { action(rideLibrary) }.onFailure { AppLog.e(TAG, "Library: could not $what", it) }
            }
            refreshLibrary()
        }
    }

    fun setFavorite(entry: RideLibrary.Entry, favorite: Boolean) = libraryAction("change a favourite") { it.setFavorite(entry.id, favorite) }

    fun deleteRide(entry: RideLibrary.Entry) = libraryAction("delete a ride") { it.delete(entry.id) }

    /** Removes all rides from the history except favourites. */
    fun clearHistory() = libraryAction("clear the history") { it.clearHistory() }

    /** Makes a ride from the library the current route, with its photos, without any download. */
    fun rideFromLibrary(entry: RideLibrary.Entry) {
        if (_rides.value.building != null) return
        _rides.update { it.copy(building = entry.id, step = "Opening the ride…", error = null) }
        viewModelScope.launch {
            try {
                val (gpx, photos) = withContext(Dispatchers.IO) {
                    val bytes = rideLibrary.gpx(entry.id) ?: error("The ride's route file is missing")
                    bytes to photosFor(entry.id)
                }
                installRoute(gpx, entry.details.name, photos = photos)
                withContext(Dispatchers.IO) { rideLibrary.touch(entry.id, System.currentTimeMillis()) }
                refreshLibrary()
                AppLog.d(TAG, "Ride from the library: ${entry.details.name} (${photos?.size ?: 0} photos)")
                _rides.update { it.copy(building = null, step = null, preview = null) }
                _rideReady.update { it + 1 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Could not open ${entry.id} from the library", e)
                _rides.update { it.copy(building = null, step = null, error = "Could not open this ride: ${e.message}") }
            }
        }
    }

    /**
     * Previews a ride from the library. Photo rides show their sequence as before; other routes
     * show, along the route, the nearest of the photos found for it (if any were).
     */
    fun previewFromLibrary(entry: RideLibrary.Entry) {
        if (_rides.value.building != null || _rides.value.searching) return
        previewJob?.cancel()
        _rides.update { it.copy(preview = PreviewState(entry.id, entry.details.name), error = null) }
        previewJob = viewModelScope.launch {
            try {
                val ready = withContext(Dispatchers.IO) {
                    val bytes = rideLibrary.gpx(entry.id) ?: error("The ride's route file is missing")
                    val route = Route.fromGpx(bytes, entry.details.name)
                    val photos = photosFor(entry.id).orEmpty()
                    // Along the stored route, so a shortened ride previews just its section.
                    Triple(photos, Sequences.framesAlongRoute(route, photos, PREVIEW_FRAME_SPACING_M), route.pathPoints())
                }
                val (run, frames, path) = ready
                _rides.update {
                    if (it.preview?.key != entry.id) it
                    else it.copy(preview = it.preview.copy(loading = false, run = run, frames = frames, path = path))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Could not preview ${entry.id}", e)
                _rides.update {
                    if (it.preview?.key != entry.id) it
                    else it.copy(preview = it.preview.copy(loading = false, error = "Could not open this ride: ${e.message}"))
                }
            }
        }
    }

    // ----------------------------------------------------------------------- offline photos

    /** Saving a favourite's photos for offline riding: progress by ride id. */
    data class OfflineProgress(val done: Int, val total: Int)

    private val _offline = MutableStateFlow<Map<String, OfflineProgress>>(emptyMap())
    val offline: StateFlow<Map<String, OfflineProgress>> = _offline.asStateFlow()

    /** Rough size of a ride's offline photos before saving them: one every [OFFLINE_SPACING_M]. */
    fun offlineEstimateBytes(entry: RideLibrary.Entry): Long =
        (entry.details.lengthM / OFFLINE_SPACING_M).toLong().coerceAtLeast(1) * OfflinePhotos.TYPICAL_BYTES

    /**
     * Keeps the photos of a ride on the phone, so it can be previewed and ridden without a
     * connection: for each photo the ride view would show (one every ~20 m), the forward view
     * is cut out and stored as a small JPEG. The full photos are downloaded once, not cached.
     */
    fun keepOffline(entry: RideLibrary.Entry) {
        if (_offline.value.containsKey(entry.id)) return
        _offline.update { it + (entry.id to OfflineProgress(0, 0)) }
        viewModelScope.launch {
            try {
                val (photos, targets) = withContext(Dispatchers.Default) {
                    val bytes = withContext(Dispatchers.IO) { rideLibrary.gpx(entry.id) } ?: error("The ride's route file is missing")
                    val route = Route.fromGpx(bytes, entry.details.name)
                    val all = withContext(Dispatchers.IO) { rideLibrary.photos(entry.id) }.orEmpty()
                    // The photo for each ~20 m, facing the way the route goes there.
                    val frames = Sequences.framesAlongRoute(route, all, OFFLINE_SPACING_M, skipRepeats = true)
                    val firstHeading = LinkedHashMap<Int, Double>()
                    for (f in frames) firstHeading.putIfAbsent(f.photoIndex, f.headingDeg)
                    all to firstHeading
                }
                if (targets.isEmpty()) error("No photos are known along this ride")
                _offline.update { it + (entry.id to OfflineProgress(0, targets.size)) }
                AppLog.d(TAG, "Keeping ${targets.size} photos offline for \"${entry.details.name}\"")
                val saved = ConcurrentHashMap<String, Double>()
                val failed = AtomicInteger()
                withContext(Dispatchers.IO) {
                    val permits = Semaphore(PHOTO_PARALLEL_REQUESTS)
                    targets.map { (index, heading) ->
                        async {
                            permits.withPermit {
                                val photo = photos[index]
                                try {
                                    val urls = photo.photoUrls().ifEmpty { error("no photo address") }
                                    val bitmap = urls.firstNotNullOfOrNull { photoLoader.cached(it) }
                                        ?: urls.firstNotNullOfOrNull { url ->
                                            runCatching { OfflinePhotos.decode(Http.getBytes(url, USER_AGENT)) }.getOrNull()
                                        }
                                        ?: error("none of its addresses delivered an image")
                                    rideLibrary.saveOfflinePhoto(entry.id, photo.id, OfflinePhotos.forwardView(bitmap, photo, heading))
                                    saved[photo.id] = heading
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    if (failed.incrementAndGet() <= 3) AppLog.w(TAG, "Offline photo ${photo.id}: ${e.message}")
                                }
                                _offline.update { m ->
                                    val p = m[entry.id] ?: return@update m
                                    m + (entry.id to p.copy(done = p.done + 1))
                                }
                            }
                        }
                    }.awaitAll()
                    rideLibrary.saveOfflineIndex(entry.id, saved)
                }
                refreshLibrary()
                val kept = _library.value.firstOrNull { it.id == entry.id }
                AppLog.d(
                    TAG,
                    "Offline: ${saved.size} of ${targets.size} photos kept (${failed.get()} failed), " +
                        "${((kept?.offlineBytes ?: 0) / 1_000_000.0).fmt(1)} MB",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Could not keep the photos offline", e)
                _rides.update { it.copy(error = "Could not keep the photos offline: ${e.message}") }
            } finally {
                _offline.update { it - entry.id }
            }
        }
    }

    fun removeOffline(entry: RideLibrary.Entry) = libraryAction("remove offline photos") { it.deleteOffline(entry.id) }

    /** A ride's photos: the offline copies when kept, else the online ones. */
    private fun photosFor(entryId: String): List<StreetImage>? {
        val online = rideLibrary.photos(entryId) ?: return null
        return rideLibrary.offlinePhotos(entryId, online) ?: online
    }

    /** "Ride this" in the preview: a search result is built into a ride, a library ride opened. */
    fun rideFromPreview() {
        val preview = _rides.value.preview ?: return
        val summary = preview.summary
        if (summary != null) {
            rideSequence(summary)
        } else {
            _library.value.firstOrNull { it.id == preview.key }?.let { rideFromLibrary(it) }
        }
    }

    private fun summaryTitle(summary: Sequences.Summary): String =
        listOfNotNull("Photo ride", summary.firstDate).joinToString(", ")

    private fun resetPhotos(key: String?) {
        photoJob?.cancel()
        photoJob = null
        routeKey = key
        routeImages = emptyList()
        _photos.value = PhotoState()
        _rideFrames.value = null
        landscapeJob?.cancel()
        _landscape.value = LandscapeState()
    }

    // ---------------------------------------------------------------------------- landscape

    /** The 3D landscape of the current route: loading progress, the scene, or why not. */
    data class LandscapeState(
        val key: String? = null,
        val loading: Boolean = false,
        val step: String? = null,
        val scene: Landscape? = null,
        val error: String? = null,
    )

    private val _landscape = MutableStateFlow(LandscapeState())
    val landscape: StateFlow<LandscapeState> = _landscape.asStateFlow()
    private var landscapeJob: Job? = null
    private var terrain: Pair<String, Heightmap>? = null
    private var mapFeatures: Pair<String, MapFeatures>? = null

    /**
     * Prepares the landscape of the current route: terrain from the open Terrain Tiles around
     * the route (3 km margin), kept with the ride so it also works offline, made into a scene
     * in the colours of the current world.
     */
    fun loadLandscape() {
        val route = _ride.value.route ?: return
        val key = routeKey ?: return
        val now = _landscape.value
        if (now.key == key && (now.loading || now.scene != null)) return
        landscapeJob?.cancel()
        _landscape.value = LandscapeState(key, loading = true, step = "Loading the terrain…")
        landscapeJob = viewModelScope.launch {
            try {
                val map = terrain?.takeIf { it.first == key }?.second ?: withContext(Dispatchers.IO) { terrainFor(route, key) }
                terrain = key to map
                // The map is a bonus: without it (offline, OpenFreeMap down) the landscape still works.
                val features = mapFeatures?.takeIf { it.first == key }?.second ?: try {
                    withContext(Dispatchers.IO) { mapFor(route, key, map) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.e(TAG, "Landscape: no map features", e)
                    null
                }
                if (features != null) mapFeatures = key to features
                _landscape.update { it.copy(step = "Building the landscape…") }
                val scene = withContext(Dispatchers.Default) { Landscape(map, route, Palette.of(_world.value), features) }
                if (routeKey == key) _landscape.value = LandscapeState(key, scene = scene)
                AppLog.d(
                    TAG,
                    "Landscape: ${map.cols} × ${map.rows} terrain points, ${scene.count} triangles " +
                        "(${scene.routeFrom - scene.terrainCount} for the map's roads and rivers), ${scene.buildingCount} buildings, " +
                        "${scene.treeCount} trees" + if (features == null) "; no map" else "",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Could not load the landscape", e)
                if (routeKey == key) _landscape.value = LandscapeState(key, error = "Could not load the terrain: ${e.message}")
            }
        }
    }

    /** The scene again in the colours of another world (the terrain is kept). */
    private fun recolourLandscape() {
        val scene = _landscape.value.scene ?: return
        val key = _landscape.value.key
        viewModelScope.launch {
            val again = withContext(Dispatchers.Default) { Landscape(scene.map, scene.route, Palette.of(_world.value), scene.features) }
            if (_landscape.value.key == key) _landscape.value = LandscapeState(key, scene = again)
        }
    }

    /**
     * OpenStreetMap features around the route from OpenFreeMap's vector tiles (see [OsmTiles]),
     * kept with the ride (or under files/map/) so they also work offline.
     */
    private suspend fun mapFor(route: Route, key: String, map: Heightmap): MapFeatures {
        val file = rideLibrary.mapFile(key) ?: File(getApplication<Application>().filesDir, "map/$key.bin")
        if (file.isFile) {
            runCatching { file.inputStream().use { MapFeatures.read(it) } }.getOrNull()?.let { return it }
        }
        _landscape.update { it.copy(step = "Loading the map…") }
        val template = OsmTiles.templateFrom(Http.get(OsmTiles.TILEJSON_URL, USER_AGENT))
        val osm = OsmTiles(template)
        val plan = OsmTiles.plan(map.west, map.south, map.east, map.north, route.pathPoints(800))
        AppLog.d(TAG, "Map: ${plan.area.size} tiles at zoom ${plan.areaZoom}, ${plan.detail.size} at zoom ${OsmTiles.DETAIL_ZOOM} (${template.substringBefore("{z}")})")
        val keys = plan.area.map { Triple(plan.areaZoom, it.first, it.second) } + plan.detail.map { Triple(OsmTiles.DETAIL_ZOOM, it.first, it.second) }
        val tiles = ConcurrentHashMap<Triple<Int, Int, Int>, VectorTile>()
        val done = AtomicInteger()
        val failed = AtomicInteger()
        var bytes = 0L
        coroutineScope {
            val permits = Semaphore(PHOTO_PARALLEL_REQUESTS)
            keys.map { k ->
                async {
                    permits.withPermit {
                        try {
                            val raw = Http.getBytes(osm.url(k.first, k.second, k.third), USER_AGENT)
                            synchronized(tiles) { bytes += raw.size }
                            tiles[k] = VectorTile.decode(raw, OSM_LAYERS)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (failed.incrementAndGet() <= 3) AppLog.w(TAG, "Map tile ${k.first}/${k.second}/${k.third}: ${e.message}")
                        }
                        _landscape.update { it.copy(step = "Loading the map… ${done.incrementAndGet()} of ${keys.size}") }
                    }
                }
            }.awaitAll()
        }
        if (tiles.isEmpty()) error("no map tile could be loaded (${failed.get()} failed)")
        val features = withContext(Dispatchers.Default) { OsmTiles.features(plan, tiles, map.west, map.south, map.east, map.north) }
        AppLog.d(
            TAG,
            "Map: ${tiles.size} tiles, ${bytes / 1024} KB, ${failed.get()} failed: ${features.areas.size} areas, " +
                "${features.lines.size} lines, ${features.buildings.size} buildings",
        )
        // A map with missing tiles is shown but not kept, so the next ride tries again.
        if (failed.get() == 0) {
            file.parentFile?.mkdirs()
            file.outputStream().use { features.write(it) }
        }
        return features
    }

    private suspend fun terrainFor(route: Route, key: String): Heightmap {
        val file = rideLibrary.terrainFile(key) ?: File(getApplication<Application>().filesDir, "terrain/$key.bin")
        if (file.isFile) {
            runCatching { file.inputStream().use { Heightmap.read(it) } }.getOrNull()?.let { return it }
        }
        val path = route.pathPoints(800)
        val midLat = path.map { it.first }.average()
        val dLat = TERRAIN_MARGIN_M / 111_195.0
        val dLon = TERRAIN_MARGIN_M / (111_195.0 * cos(Math.toRadians(midLat)))
        val west = path.minOf { it.second } - dLon; val east = path.maxOf { it.second } + dLon
        val south = path.minOf { it.first } - dLat; val north = path.maxOf { it.first } + dLat
        val z = Heightmap.zoomFor(west, south, east, north)
        val tiles = Heightmap.tilesFor(west, south, east, north, z)
        AppLog.d(TAG, "Terrain: ${tiles.size} tiles at zoom $z")
        val done = AtomicInteger()
        val heights = ConcurrentHashMap<Pair<Int, Int>, FloatArray>()
        coroutineScope {
            val permits = Semaphore(PHOTO_PARALLEL_REQUESTS)
            tiles.map { (x, y) ->
                async {
                    permits.withPermit {
                        val bytes = Http.getBytes(TerrainTiles.url(z, x, y), USER_AGENT)
                        // Not premultiplied, so the encoded heights stay exact.
                        val options = BitmapFactory.Options().apply { inPremultiplied = false; inPreferredConfig = Bitmap.Config.ARGB_8888 }
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: error("a terrain tile could not be read")
                        val px = IntArray(Heightmap.TILE_SIZE * Heightmap.TILE_SIZE)
                        bmp.getPixels(px, 0, Heightmap.TILE_SIZE, 0, 0, Heightmap.TILE_SIZE, Heightmap.TILE_SIZE)
                        bmp.recycle()
                        heights[x to y] = FloatArray(px.size) { Heightmap.terrarium(px[it]) }
                        _landscape.update { it.copy(step = "Loading the terrain… ${done.incrementAndGet()} of ${tiles.size}") }
                    }
                }
            }.awaitAll()
        }
        val widthM = (east - west) * 111_195.0 * cos(Math.toRadians(midLat))
        val heightM = (north - south) * 111_195.0
        val cols = (widthM / TERRAIN_SPACING_M).toInt().coerceIn(40, TERRAIN_MAX_CELLS)
        val rows = (heightM / TERRAIN_SPACING_M).toInt().coerceIn(40, TERRAIN_MAX_CELLS)
        val map = Heightmap.fromTiles(z, heights, west, south, east, north, cols, rows)
        val lo = map.heights.min(); val hi = map.heights.max()
        AppLog.d(TAG, "Terrain: heights ${lo.roundToInt()} to ${hi.roundToInt()} m")
        if (lo < -500 || hi > 9000) error("the terrain data looks wrong (${lo.roundToInt()} to ${hi.roundToInt()} m)")
        file.parentFile?.mkdirs()
        file.outputStream().use { map.write(it) }
        return map
    }

    // ------------------------------------------------------------------------------- planning

    /**
     * A route planned on the map: tapped points (start, any points in between, finish; latitude,
     * longitude), the road BRouter found through them, and where the map should look.
     */
    data class PlanState(
        val points: List<Pair<Double, Double>> = emptyList(),
        val profile: BRouter.Profile = BRouter.Profile.ROAD,
        val routing: Boolean = false,
        val path: List<Pair<Double, Double>> = emptyList(),
        val lengthM: Double? = null,
        val ascentM: Double? = null,
        val error: String? = null,
        /** Where to centre the map (after a place search), with a counter so the same place can be shown again. */
        val focus: Pair<Double, Double>? = null,
        val focusCount: Int = 0,
        val placeName: String? = null,
        val searching: Boolean = false,
        val opening: Boolean = false,
    )

    private val _plan = MutableStateFlow(PlanState())
    val plan: StateFlow<PlanState> = _plan.asStateFlow()
    private var planJob: Job? = null
    private var planGpx: ByteArray? = null

    /** Adds a point at the end: the first is the start, each later one the new finish. */
    fun planAddPoint(lat: Double, lon: Double) {
        if (_plan.value.points.size >= MAX_PLAN_POINTS) {
            _plan.update { it.copy(error = "At most $MAX_PLAN_POINTS points; undo one or start again.") }
            return
        }
        _plan.update { it.copy(points = it.points + (lat to lon), error = null) }
        replan()
    }

    fun planUndo() {
        _plan.update { it.copy(points = it.points.dropLast(1), error = null) }
        replan()
    }

    fun planClear() {
        planJob?.cancel()
        planGpx = null
        _plan.update { PlanState(profile = it.profile, focus = it.focus, focusCount = it.focusCount, placeName = it.placeName) }
    }

    fun planProfile(profile: BRouter.Profile) {
        if (profile == _plan.value.profile) return
        _plan.update { it.copy(profile = profile) }
        replan()
    }

    /** Centres the planning map on a place found by name (Open-Meteo's place search). */
    fun planSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        _plan.update { it.copy(searching = true, error = null) }
        viewModelScope.launch {
            try {
                val place = withContext(Dispatchers.IO) { OpenMeteo(USER_AGENT).findPlace(q) }
                AppLog.d(TAG, "Plan: place \"$q\" -> ${place?.let { "${it.name} (${it.detail}) ${it.lat.fmt(4)}, ${it.lon.fmt(4)}" } ?: "nothing"}")
                _plan.update {
                    if (place == null) it.copy(searching = false, error = "No place called \"$q\" found.")
                    else it.copy(searching = false, focus = place.lat to place.lon, focusCount = it.focusCount + 1, placeName = place.name)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Plan: place search failed", e)
                _plan.update { it.copy(searching = false, error = "The place search failed: ${e.message}") }
            }
        }
    }

    /** Asks BRouter for the road through the points, after a short pause so quick taps make one request. */
    private fun replan() {
        planJob?.cancel()
        planGpx = null
        val state = _plan.value
        if (state.points.size < 2) {
            _plan.update { it.copy(routing = false, path = emptyList(), lengthM = null, ascentM = null) }
            return
        }
        _plan.update { it.copy(routing = true, error = null) }
        planJob = viewModelScope.launch {
            delay(PLAN_DEBOUNCE_MS)
            val url = BRouter.url(state.points, state.profile)
            try {
                val gpx = withContext(Dispatchers.IO) { Http.get(url, USER_AGENT, "application/gpx+xml") }.toByteArray()
                val route = withContext(Dispatchers.Default) { Route.fromGpx(gpx, "Planned route") }
                planGpx = gpx
                AppLog.d(TAG, "Plan: ${state.points.size} points, ${state.profile.id}: ${(route.lengthM / 1000).fmt(1)} km, +${route.totalAscentM.roundToInt()} m")
                _plan.update {
                    it.copy(routing = false, path = route.pathPoints(600), lengthM = route.lengthM, ascentM = route.totalAscentM)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val body = (e as? org.openscenicride.app.util.HttpStatusException)?.body
                AppLog.e(TAG, "Plan: BRouter failed for $url", e)
                val why = if (body != null) BRouter.explain(body) else "could not reach BRouter: ${e.message}"
                _plan.update { it.copy(routing = false, path = emptyList(), lengthM = null, ascentM = null, error = "No route: $why.") }
            }
        }
    }

    /** Rides the planned route: kept in the library like any ride, shown on the Bike tab. */
    fun ridePlan() {
        val gpxIn = planGpx ?: return
        val state = _plan.value
        if (state.opening) return
        _plan.update { it.copy(opening = true) }
        viewModelScope.launch {
            try {
                val raw = withContext(Dispatchers.Default) { Route.fromGpx(gpxIn, "Planned route") }
                val km = (raw.lengthM / 1000).fmt(1)
                val name = listOfNotNull("Planned route", state.placeName?.let { "near $it" }, "$km km").joinToString(", ")
                val gpx = GpxWriter.write(
                    name,
                    "Planned in OpenScenicRide (${state.profile.title}). Route: BRouter, © OpenStreetMap contributors (ODbL).",
                    raw.slice(0.0, raw.lengthM),
                ).toByteArray()
                installRoute(gpx, name, photos = null, details = { r ->
                    RideLibrary.Details(name, RideLibrary.SOURCE_PLANNED, r.lengthM, r.totalAscentM, place = state.placeName)
                })
                _rideReady.update { it + 1 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Plan: could not open the planned route", e)
                _plan.update { it.copy(error = "Could not open the route: ${e.message}") }
            } finally {
                _plan.update { it.copy(opening = false) }
            }
        }
    }

    /** Where the planning map starts: the current route's start, else null (the map's own default). */
    fun planStartView(): Pair<Double, Double>? = _ride.value.route?.at(0.0)?.let { it.lat to it.lon }

    // ------------------------------------------------------------------------------- climbs

    /**
     * Rides a famous climb: its road from BRouter (with elevations), kept in the library like
     * any ride; the ride view then shows it as a landscape.
     */
    fun rideClimb(climb: Climb) {
        if (_rides.value.building != null) return
        _rides.update { it.copy(building = climb.name, step = "Asking BRouter for the road up ${climb.name}…", error = null) }
        viewModelScope.launch {
            try {
                val gpxText = withContext(Dispatchers.IO) { Http.get(climb.brouterUrl(), USER_AGENT, "application/gpx+xml") }
                val raw = Route.fromGpx(gpxText.toByteArray(), climb.name)
                val name = "${climb.name} from ${climb.from}"
                val gpx = GpxWriter.write(
                    name,
                    "${climb.name} (${climb.country}) from ${climb.from}. Route: BRouter, © OpenStreetMap contributors (ODbL).",
                    raw.slice(0.0, raw.lengthM),
                ).toByteArray()
                val km = raw.lengthM / 1000
                AppLog.d(TAG, "Climb ${climb.name}: ${km.fmt(1)} km, +${raw.totalAscentM.roundToInt()} m (classic ${climb.classicKm} km, +${climb.classicGainM} m)")
                installRoute(gpx, name, photos = null, details = { r ->
                    RideLibrary.Details(name, RideLibrary.SOURCE_CLIMB, r.lengthM, r.totalAscentM, place = climb.from)
                })
                if (kotlin.math.abs(km - climb.classicKm) > climb.classicKm * 0.25) {
                    _ride.update {
                        it.copy(
                            error = "BRouter's road is ${km.fmt(1)} km long, the classic climb ${climb.classicKm} km: " +
                                "it may take another road.",
                        )
                    }
                }
                _rides.update { it.copy(building = null, step = null) }
                _rideReady.update { it + 1 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Could not get the climb ${climb.name}", e)
                _rides.update { it.copy(building = null, step = null, error = "Could not get the road for ${climb.name}: ${e.message}") }
            }
        }
    }

    // ---------------------------------------------------------------------------- ride view

    private val _rideFrames = MutableStateFlow<RideFrames?>(null)
    val rideFrames: StateFlow<RideFrames?> = _rideFrames.asStateFlow()

    private val _rideViewOpen = MutableStateFlow(false)
    val rideViewOpen: StateFlow<Boolean> = _rideViewOpen.asStateFlow()

    fun openRideView() {
        if (_ride.value.route == null) return
        _rideViewOpen.value = true
        AppLog.d(TAG, "Ride view opened (${_rideFrames.value?.frames?.size ?: 0} photo frames)")
    }

    fun closeRideView() {
        _rideViewOpen.value = false
    }

    private suspend fun updateRideFrames(route: Route, photos: List<StreetImage>, key: String) {
        val frames = withContext(Dispatchers.Default) {
            Sequences.framesAlongRoute(route, photos, RideFrames.SPACING_M, skipRepeats = false)
        }
        if (routeKey != key) return
        _rideFrames.value = RideFrames(key, photos, frames)
        AppLog.d(
            TAG,
            "Ride view: photo frames along ${(frames.size * RideFrames.SPACING_M / 1000).fmt(1)} of " +
                "${(route.lengthM / 1000).fmt(1)} km",
        )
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
        updateRideFrames(route, images, key)
        AppLog.d(
            TAG,
            "Restored ${images.size} cached street photos: forward coverage ${pct(report.forwardFraction)}",
        )
    }

    private fun logCoverage(route: Route, images: List<StreetImage>, r: PhotoCoverage.Report) {
        AppLog.d(
            TAG,
            "Street photos: ${images.size} in the search areas (${r.sources}), ${r.nearbyCount} within " +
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
        // In another world the bike resists like the Earth grade that feels the same.
        val grade = _world.value.effectiveGrade(s.gradePercent, physics.speedMs, worldClockS)
        if (s.useBikeSimulation && status.canSimulateGrade) {
            connection.setSimulationGrade(grade)
            return
        }
        val range = status.resistanceRange
        val mapper = ResistanceMapper(
            minLevel = range.first,
            maxLevel = range.last,
            flatLevel = s.flatLevel.coerceIn(range),
            levelsPerPercent = if (range.last > 20) 2.0 else 1.0,
        )
        val level = mapper.levelFor(grade)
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
            worldClockS += dt
            val world = _world.value
            physics.params = world.physics(RiderPhysics.Params(), worldClockS)
            val speedMs = physics.step(power, _sim.value.gradePercent, dt)
            // Gusts change the resistance even on a steady grade.
            if (world.headwindMs != 0.0 && now - lastWindUpdateMs > WIND_UPDATE_MS) {
                lastWindUpdateMs = now
                applyGrade()
            }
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
                recorder?.let { rec ->
                    rec.update(progress, dt, moving = speedMs > MOVING_SPEED_MS)
                    _ride.update { it.copy(movingSeconds = rec.movingSeconds) }
                    ghostRun?.let { g ->
                        _ghost.value = GhostState(
                            distanceM = g.distanceAt(rec.movingSeconds),
                            gapS = g.timeAt(progress)?.let { rec.movingSeconds - it },
                            bestSeconds = g.movingSeconds,
                        )
                    }
                    if (progress >= route.lengthM) finishRun(rec)
                }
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
        if (rideServiceRunning) RideService.stop(getApplication())
        if (photoLoaderLazy.isInitialized()) photoLoader.close()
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
        private const val KEY_WORLD = "world"
        private const val WIND_UPDATE_MS = 3000L
        private const val MOVING_SPEED_MS = 0.3
        private const val TERRAIN_MARGIN_M = 3000.0
        private const val MAX_PLAN_POINTS = 25
        private val OSM_LAYERS = setOf("landcover", "landuse", "water", "waterway", "transportation", "building")
        private const val PLAN_DEBOUNCE_MS = 1200L
        private const val TERRAIN_SPACING_M = 70.0
        private const val TERRAIN_MAX_CELLS = 220
        private const val MAX_GPX_BYTES = 30_000_000
        private const val GRADE_CHANGE_THRESHOLD = 0.1
        private const val PROGRESS_SAVE_INTERVAL_MS = 10_000L
        /** Margin around the search area within which sequences are loaded. */
        private const val LOAD_MARGIN_M = 1000.0

        private const val PHOTO_PARALLEL_REQUESTS = 3
        private const val PHOTO_SEARCH_LIMIT = 1000
        private const val OFFLINE_SPACING_M = 20.0
        private const val PREVIEW_FRAME_SPACING_M = 30.0
        private const val KEY_RIDES_RADIUS_KM = "ridesRadiusKm"
        private const val KEY_ROAD_FILTER = "roadFilter"
        private const val KEY_SORT_NEAREST = "ridesSortNearest"
        private const val KEY_PHOTO_SOURCES = "photoSources"
        const val DEFAULT_RIDES_RADIUS_KM = 5
        val RIDES_RADIUS_CHOICES_KM = listOf(2, 5, 10, 20)
        private const val DISCOVERY_CELL_M = 1500.0
        private const val DISCOVERY_LIMIT_PER_CELL = 40
        private const val DISCOVERY_LIMIT_PER_LARGE_CELL = 80
        private const val MIN_SEQUENCE_SEEN_M = 300.0
        private const val MAX_SEQUENCES_LISTED = 20
        private const val SEQUENCE_LIMIT = 6000
        private val USER_AGENT =
            "OpenScenicRide/${BuildConfig.VERSION_NAME} (+https://github.com/hofheinz/OpenScenicRide)"
        private const val SCAN_DURATION_MS = 15_000L
        private const val PHYSICS_STEP_MS = 250L
        private const val STALE_DATA_MS = 3_000L
    }
}
