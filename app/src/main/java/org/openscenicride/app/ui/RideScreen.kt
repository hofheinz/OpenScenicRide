// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.openscenicride.app.Features
import org.openscenicride.app.ble.BikeConnection
import org.openscenicride.app.imagery.RideFrames
import org.openscenicride.app.scene.OsmTiles
import org.openscenicride.app.scene.TerrainTiles
import androidx.compose.runtime.saveable.rememberSaveable
import org.openscenicride.app.ride.Run
import org.openscenicride.app.sim.World
import org.openscenicride.app.imagery.StreetImage
import org.openscenicride.app.ui.theme.MetricTextStyle
import java.util.Locale


/**
 * The ride: the street photo for the current position fills the screen, turned to the direction
 * of travel, and moves on as the virtual rider does. A quiet overlay shows the figures that
 * matter while riding. Where the route has no photos, the map takes the photo's place.
 */
@Composable
fun RideScreen(vm: MainViewModel) {
    BackHandler { vm.closeRideView() }
    ImmersiveWhileShown()

    val ride by vm.ride.collectAsStateWithLifecycle()
    val sim by vm.sim.collectAsStateWithLifecycle()
    val data by vm.connection.data.collectAsStateWithLifecycle()
    val status by vm.connection.status.collectAsStateWithLifecycle()
    val rideFrames by vm.rideFrames.collectAsStateWithLifecycle()
    val ghost by vm.ghost.collectAsStateWithLifecycle()
    val world by vm.world.collectAsStateWithLifecycle()
    val landscape by vm.landscape.collectAsStateWithLifecycle()
    // Photos where the route has them, else the landscape; the rider can switch.
    var chosen by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val route = ride.route
    if (route == null) {
        LaunchedEffect(Unit) { vm.closeRideView() }
        return
    }
    val progress = ride.progressM
    val frames = rideFrames
    // "Move…": a slider over the whole route; the ride continues from where it is let go.
    var moving by remember { mutableStateOf(false) }
    var dragM by remember { mutableStateOf<Float?>(null) }
    val frame = frames?.at(progress)
    val photo = frame?.let { frames.photos[it.photoIndex] }

    // Load the photos of the next ~150 m before they are needed.
    LaunchedEffect(frames, frame?.photoIndex) {
        if (!Features.STREET_PHOTOS) return@LaunchedEffect
        val f = frames ?: return@LaunchedEffect
        val urls = ((1..PREFETCH_FRAMES).mapNotNull { k -> f.at(progress + k * RideFrames.SPACING_M) })
            .mapNotNull { f.photos[it.photoIndex].sdUrl }
            .distinct()
        for (url in urls) launch { vm.photoLoader.load(url) }
    }

    // The map lies under the photo once a stretch without photos has been met, and stays (a
    // map that comes and goes would be rebuilt each time); the photo fades out over it at a
    // gap and back in after it.
    var lastPhoto by remember { mutableStateOf<Pair<StreetImage, Double>?>(null) }
    val shownPhoto = if (frame != null && photo != null) photo to frame.headingDeg else lastPhoto
    var mapNeeded by remember(route) { mutableStateOf(false) }
    SideEffect {
        if (frame != null && photo != null) {
            if (lastPhoto?.first?.id != photo.id) lastPhoto = photo to frame.headingDeg
        } else {
            mapNeeded = true
        }
    }
    val photoAlpha by animateFloatAsState(if (photo != null) 1f else 0f, tween(PHOTO_FADE_MS), label = "photo-over-map")

    val hasPhotos = frames != null && frames.frames.isNotEmpty()
    val showLandscape = !Features.STREET_PHOTOS || (chosen ?: !hasPhotos)
    if (showLandscape) LaunchedEffect(route) { vm.loadLandscape() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val scene = landscape.scene
        if (showLandscape && scene != null) {
            LandscapeView(vm, scene, Modifier.fillMaxSize())
        } else if (showLandscape) {
            val path = remember(route) { route.pathPoints() }
            val here = route.at(progress)
            RouteMap(path = path, position = here.lat to here.lon, modifier = Modifier.fillMaxSize(), interactive = false)
        } else if (mapNeeded) {
            val path = remember(route) { route.pathPoints() }
            val here = route.at(progress)
            RouteMap(path = path, position = here.lat to here.lon, modifier = Modifier.fillMaxSize(), interactive = false)
        }
        if (!showLandscape) shownPhoto?.let { (p0, heading) ->
            val f = frames
            StreetPhoto(
                vm.photoLoader,
                p0,
                heading,
                Modifier.fillMaxSize().alpha(photoAlpha),
                cornerRadius = 0.dp,
                zoomFraction = { p ->
                    val index = f?.indexOf(p) ?: -1
                    if (f == null || index < 0) 1f else f.stretchFraction(index, progress)
                },
            )
        }

        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
            // Top left: the figure that matters most, and the road.
            OverlayPanel(Modifier.align(Alignment.TopStart)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        sim.virtualSpeedKmh.format(1),
                        style = MetricTextStyle,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(" km/h", style = MaterialTheme.typography.titleMedium, color = Color.White, modifier = Modifier.padding(bottom = 8.dp))
                }
                Text(
                    String.format(Locale.getDefault(), "%+.1f %% grade", sim.gradePercent) +
                        if (world != World.EARTH) " · ${world.label}" else "",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
                ride.movingSeconds?.takeIf { it > 0 }?.let { t ->
                    Text("Time ${Run.clock(t)}", style = MaterialTheme.typography.titleMedium, color = Color.White)
                }
                ghost?.gapS?.let { gap ->
                    Text(
                        "Ghost ${Run.gap(gap)}",
                        style = MaterialTheme.typography.titleLarge,
                        color = if (gap <= 0) MaterialTheme.colorScheme.primary else Color(0xFFFFB4A9),
                    )
                }
            }

            // Top right: photos or landscape, and leave.
            Row(modifier = Modifier.align(Alignment.TopEnd)) {
                if (Features.STREET_PHOTOS) {
                    TextButton(onClick = { chosen = !showLandscape }) {
                        Text(if (showLandscape) "Photos" else "Landscape", color = Color.White)
                    }
                }
                TextButton(onClick = vm::closeRideView) { Text("✕ Close", color = Color.White) }
            }

            // Bottom: the other figures, progress and the profile.
            OverlayPanel(Modifier.align(Alignment.BottomCenter).fillMaxWidth().widthIn(max = 900.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Figure("Power", data.powerW?.let { (if (data.powerIsEstimated) "≈" else "") + it.format(0) }, "W")
                    Figure("Cadence", data.cadenceRpm?.format(0), "rpm")
                    Figure("Heart", data.heartRateBpm?.toString(), "bpm")
                    Figure("Level", data.resistanceLevel?.toString(), "")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${(progress / 1000).format(2)} of ${(route.lengthM / 1000).format(1)} km" +
                            if (ride.finished) " · finished" else "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { moving = !moving }) { Text(if (moving) "Cancel" else "Move…", color = Color.White) }
                }
                if (moving) {
                    Text(
                        "Drag to choose where to continue: km ${((dragM ?: progress.toFloat()) / 1000f).toDouble().format(2)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White,
                    )
                    Slider(
                        value = dragM ?: progress.toFloat(),
                        onValueChange = { dragM = it },
                        onValueChangeFinished = {
                            dragM?.let { vm.jumpTo(it.toDouble()) }
                            dragM = null
                            moving = false
                        },
                        valueRange = 0f..route.lengthM.toFloat(),
                    )
                }
                ElevationProfile(route, dragM?.toDouble() ?: progress, Modifier.fillMaxWidth().height(44.dp), ghostM = ghost?.distanceM)
                if (ride.finished) ride.finishNote?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) }
                val note = when {
                    showLandscape && landscape.loading -> landscape.step ?: "Loading the terrain…"
                    showLandscape && landscape.error != null -> landscape.error
                    status is BikeConnection.Status.Reconnecting -> "The console is asleep; pedal to wake it."
                    status !is BikeConnection.Status.Connected -> "The bike is not connected, so the ride does not move."
                    showLandscape -> null
                    photo == null && frames != null && frames.frames.isNotEmpty() -> "No street photos on this stretch."
                    frames == null || frames.frames.isEmpty() -> "No street photos for this route; showing the map."
                    else -> null
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                if (showLandscape) {
                    Text(TerrainTiles.SHORT_CREDIT, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f), maxLines = 1)
                    if (landscape.scene?.features != null) {
                        Text(OsmTiles.CREDIT, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f), maxLines = 1)
                    }
                } else {
                    photo?.let {
                        Text(photoCredit(it), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f), maxLines = 1)
                    }
                }
            }
        }
    }
}

/** Hides the status and navigation bars while the ride view is shown; a swipe brings them back. */
@Composable
private fun ImmersiveWhileShown() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

@Composable
private fun OverlayPanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(alpha = 0.45f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
}

@Composable
private fun Figure(label: String, value: String?, unit: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.7f))
        Text(
            (value ?: "–") + if (unit.isNotEmpty()) " $unit" else "",
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
        )
    }
}

private const val PHOTO_FADE_MS = 700

/** How many frames (of 10 m) ahead to load. */
private const val PREFETCH_FRAMES = 15

