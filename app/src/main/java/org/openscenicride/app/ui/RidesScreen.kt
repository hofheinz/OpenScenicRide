// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Slider
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.openscenicride.app.imagery.Sequences
import kotlin.math.roundToInt


/**
 * "Photo rides": find stretches that someone photographed for Panoramax near a place, and ride
 * along one of them, with photos all the way.
 */
@Composable
fun RidesScreen(vm: MainViewModel) {
    val rides by vm.rides.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    val busy = rides.searching || rides.building != null

    rides.preview?.let { preview ->
        PreviewScreen(
            vm,
            preview,
            detail = rides.details[preview.summary.id],
            building = rides.building == preview.summary.id,
            step = rides.step,
            error = rides.error,
        )
        return
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier.widthIn(max = MAX_CONTENT_WIDTH),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Photo rides", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Planned routes often have long stretches without street photos. Here you can find roads " +
                    "that someone photographed for Panoramax, and ride along them with photos all the way.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Place (town, city, village)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { vm.findPhotoRides(query) }, enabled = !busy && query.isNotBlank()) {
                Text("Search within 6 km")
            }

            if (busy) {
                Text(rides.step ?: "", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (rides.searching && rides.total > 0) {
                    LinearProgressIndicator(
                        progress = { rides.done.toFloat() / rides.total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            rides.error?.let { Notice(it, isError = true) }

            val place = rides.place
            if (rides.searched && !busy && rides.sequences.isEmpty() && rides.error == null) {
                Text(
                    "No photo sequences of 300 m or more within 6 km of ${place?.name ?: "this place"}.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (rides.sequences.isNotEmpty() && place != null) {
                Text(
                    "Near ${place.name}${if (place.detail.isNotEmpty()) " (${place.detail})" else ""}, longest first. " +
                        "Lengths marked “about” are estimates from a sample of photos; exact lengths replace them " +
                        "as they arrive, and “to ride” is the stretch a ride would follow.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            for (sequence in rides.sequences) {
                SequenceCard(
                    sequence = sequence,
                    detail = rides.details[sequence.id],
                    building = rides.building == sequence.id,
                    enabled = !busy,
                    onPreview = { vm.previewSequence(sequence) },
                    onRide = { vm.rideSequence(sequence) },
                )
            }

            Text(
                "Photos: Panoramax contributors (mostly CC BY-SA 4.0). Place search: GeoNames via Open-Meteo. " +
                    "Elevation: Copernicus DEM GLO-90 via Open-Meteo.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SequenceCard(
    sequence: Sequences.Summary,
    detail: MainViewModel.SequenceDetail?,
    building: Boolean,
    enabled: Boolean,
    onPreview: () -> Unit,
    onRide: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Panel {
        Text(
            "${lengthLabel(detail, sequence)} · ${(sequence.distanceFromCentreM / 1000).format(1)} km away",
            style = MaterialTheme.typography.titleMedium,
        )
        val kind = when {
            sequence.panoramaShare >= 0.5 -> "360° photos"
            sequence.panoramaShare > 0.0 -> "some 360° photos"
            else -> "flat photos"
        }
        Text(
            listOfNotNull(
                sequence.firstDate,
                kind,
                detail?.photoCount?.let { "$it photos" } ?: "${sequence.photosSeen} photos seen",
                sequence.host,
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onPreview, enabled = enabled) { Text("Preview") }
            Button(onClick = onRide, enabled = enabled) {
                Text(if (building) "Building the ride…" else "Ride this")
            }
        }
    }
}

/**
 * A look at a sequence before riding it: its photos as a slideshow, and where it goes.
 * Portrait: photo above the controls and map. Landscape: photo on the left, the rest beside it.
 */
@Composable
private fun PreviewScreen(
    vm: MainViewModel,
    preview: MainViewModel.PreviewState,
    detail: MainViewModel.SequenceDetail?,
    building: Boolean,
    step: String?,
    error: String?,
) {
    val colors = MaterialTheme.colorScheme
    val frames = preview.frames
    // The photo shown. While the slider is dragged, [dragValue] follows the finger and only the
    // position and map follow it; the photo catches up when the finger rests or lets go, so a
    // drag does not fire off (and show) dozens of half-loaded photos in turn.
    var frameIndex by rememberSaveable(preview.summary.id) { mutableStateOf(0) }
    var dragValue by remember { mutableStateOf<Float?>(null) }
    var playing by remember { mutableStateOf(false) }

    LaunchedEffect(dragValue) {
        val v = dragValue ?: return@LaunchedEffect
        delay(DRAG_SETTLE_MS)
        frameIndex = v.roundToInt()
    }

    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        val landscape = maxWidth > maxHeight
        val ready = !preview.loading && preview.error == null && frames.isNotEmpty()
        val shownIndex = frameIndex.coerceIn(0, (frames.size - 1).coerceAtLeast(0))
        val pointerIndex = (dragValue?.roundToInt() ?: shownIndex).coerceIn(0, (frames.size - 1).coerceAtLeast(0))

        val header: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = vm::closePreview) { Text("‹ Back") }
                Text(
                    "${lengthLabel(detail, preview.summary)} · ${preview.summary.firstDate ?: ""}",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        val photo: @Composable (Modifier) -> Unit = { modifier ->
            when {
                preview.error != null -> Notice(preview.error, isError = true)
                preview.loading -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Loading the photos of this sequence…", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                frames.isEmpty() -> Text("This sequence has no photos to show.", style = MaterialTheme.typography.bodyMedium)
                else -> {
                    val frame = frames[shownIndex]
                    StreetPhoto(vm.photoLoader, preview.run[frame.photoIndex], frame.headingDeg, modifier)
                }
            }
        }
        val controls: @Composable () -> Unit = {
            if (ready) {
                val shown = preview.run[frames[shownIndex].photoIndex]
                val pointer = frames[pointerIndex]
                val totalM = frames.last().distanceM
                Text(photoCredit(shown), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)

                // Load the next few photos ahead of time, so the slideshow does not wait.
                LaunchedEffect(shownIndex) {
                    for (k in 1..PREFETCH_AHEAD) {
                        val next = frames.getOrNull(shownIndex + k) ?: break
                        preview.run[next.photoIndex].sdUrl?.let { url -> launch { vm.photoLoader.load(url) } }
                    }
                }
                // Play: next photo once this one is loaded and has been shown for a moment.
                LaunchedEffect(playing, shownIndex) {
                    if (!playing) return@LaunchedEffect
                    shown.sdUrl?.let { vm.photoLoader.load(it) }
                    delay(SLIDE_MS)
                    if (shownIndex < frames.lastIndex) frameIndex = shownIndex + 1 else playing = false
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledTonalButton(onClick = { playing = !playing }) { Text(if (playing) "Pause" else "Play") }
                    Text(
                        "${(pointer.distanceM / 1000).format(1)} of ${(totalM / 1000).format(1)} km",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                Slider(
                    value = dragValue ?: shownIndex.toFloat(),
                    onValueChange = {
                        playing = false
                        dragValue = it
                    },
                    onValueChangeFinished = {
                        dragValue?.let { frameIndex = it.roundToInt() }
                        dragValue = null
                    },
                    valueRange = 0f..maxOf(1, frames.lastIndex).toFloat(),
                )
            }
        }
        val map: @Composable (Modifier) -> Unit = { modifier ->
            if (ready) {
                val p = preview.run[frames[pointerIndex].photoIndex]
                RouteMap(path = preview.path, position = p.lat to p.lon, modifier = modifier.clip(RoundedCornerShape(16.dp)))
            }
        }
        val actions: @Composable () -> Unit = {
            error?.let { Notice(it, isError = true) }
            if (building && step != null) {
                Text(step, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Button(
                onClick = { vm.rideSequence(preview.summary) },
                enabled = !building && !preview.loading && preview.error == null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (building) "Building the ride…" else "Ride this")
            }
        }

        if (landscape) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                photo(Modifier.weight(1.6f).fillMaxHeight())
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    header()
                    controls()
                    map(Modifier.fillMaxWidth().weight(1f))
                    actions()
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                header()
                photo(Modifier.fillMaxWidth().weight(1f))
                controls()
                map(Modifier.fillMaxWidth().height(180.dp))
                actions()
            }
        }
    }
}

private const val DRAG_SETTLE_MS = 300L

/**
 * The best length known for a sequence: the stretch that would be ridden (once loaded), else the
 * catalogue's own length, else the estimate from the search sample (marked as such).
 */
private fun lengthLabel(detail: MainViewModel.SequenceDetail?, sequence: Sequences.Summary): String = when {
    detail?.rideLengthM != null -> "${(detail.rideLengthM / 1000).format(1)} km to ride"
    detail?.lengthKm != null -> "${detail.lengthKm.format(1)} km"
    else -> "about ${(sequence.estimatedLengthM / 1000).format(1)} km"
}
private const val PREFETCH_AHEAD = 4
private const val SLIDE_MS = 1200L
