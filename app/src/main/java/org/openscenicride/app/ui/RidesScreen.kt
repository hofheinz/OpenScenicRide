// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
        PreviewScreen(vm, preview, building = rides.building == preview.summary.id, step = rides.step, error = rides.error)
        return
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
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
                    "Lengths are what the search saw; the ride may turn out longer.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        for (sequence in rides.sequences) {
            SequenceCard(
                sequence = sequence,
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

@Composable
private fun SequenceCard(
    sequence: Sequences.Summary,
    building: Boolean,
    enabled: Boolean,
    onPreview: () -> Unit,
    onRide: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Panel {
        Text(
            "≥ ${(sequence.lengthSeenM / 1000).format(1)} km · ${(sequence.distanceFromCentreM / 1000).format(1)} km away",
            style = MaterialTheme.typography.titleMedium,
        )
        val kind = when {
            sequence.panoramaShare >= 0.5 -> "360° photos"
            sequence.panoramaShare > 0.0 -> "some 360° photos"
            else -> "flat photos"
        }
        Text(
            listOfNotNull(sequence.firstDate, kind, "${sequence.photosSeen} photos seen", sequence.host).joinToString(" · "),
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

/** A look at a sequence before riding it: its photos as a slideshow, and where it goes. */
@Composable
private fun PreviewScreen(
    vm: MainViewModel,
    preview: MainViewModel.PreviewState,
    building: Boolean,
    step: String?,
    error: String?,
) {
    val colors = MaterialTheme.colorScheme
    val frames = preview.frames
    var frameIndex by rememberSaveable(preview.summary.id) { mutableStateOf(0) }
    var playing by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = vm::closePreview) { Text("‹ Back") }
            Text(
                "≥ ${(preview.summary.lengthSeenM / 1000).format(1)} km · ${preview.summary.firstDate ?: ""}",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
        }
        when {
            preview.error != null -> Notice(preview.error, isError = true)
            preview.loading -> {
                Text("Loading the photos of this sequence…", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            frames.isEmpty() -> Text("This sequence has no photos to show.", style = MaterialTheme.typography.bodyMedium)
            else -> {
                val index = frameIndex.coerceIn(0, frames.lastIndex)
                val frame = frames[index]
                val photo = preview.run[frame.photoIndex]
                val totalM = frames.last().distanceM

                StreetPhoto(vm.photoLoader, photo, frame.headingDeg, Modifier.fillMaxWidth().weight(1f))
                Text(photoCredit(photo), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)

                // Load the next few photos ahead of time, so the slideshow does not wait.
                LaunchedEffect(index) {
                    for (k in 1..PREFETCH_AHEAD) {
                        val next = frames.getOrNull(index + k) ?: break
                        preview.run[next.photoIndex].sdUrl?.let { url -> launch { vm.photoLoader.load(url) } }
                    }
                }
                // Play: next photo once this one is loaded and has been shown for a moment.
                LaunchedEffect(playing, index) {
                    if (!playing) return@LaunchedEffect
                    photo.sdUrl?.let { vm.photoLoader.load(it) }
                    delay(SLIDE_MS)
                    if (index < frames.lastIndex) frameIndex = index + 1 else playing = false
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledTonalButton(onClick = { playing = !playing }) { Text(if (playing) "Pause" else "Play") }
                    Text(
                        "${(frame.distanceM / 1000).format(1)} of ${(totalM / 1000).format(1)} km",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                Slider(
                    value = index.toFloat(),
                    onValueChange = {
                        playing = false
                        frameIndex = it.roundToInt()
                    },
                    valueRange = 0f..maxOf(1, frames.lastIndex).toFloat(),
                )
                RouteMap(
                    path = preview.path,
                    position = photo.lat to photo.lon,
                    modifier = Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(16.dp)),
                )
            }
        }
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
}

private const val PREFETCH_AHEAD = 4
private const val SLIDE_MS = 1200L
