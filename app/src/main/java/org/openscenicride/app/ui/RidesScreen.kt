// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.openscenicride.app.imagery.Sequences


/**
 * "Photo rides": find stretches that someone photographed for Panoramax near a place, and ride
 * along one of them, with photos all the way.
 */
@Composable
fun RidesScreen(vm: MainViewModel) {
    val rides by vm.rides.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf(vm.lastRidesPlace) }
    val colors = MaterialTheme.colorScheme
    val busy = rides.searching || rides.building != null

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
private fun SequenceCard(sequence: Sequences.Summary, building: Boolean, enabled: Boolean, onRide: () -> Unit) {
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
        Button(onClick = onRide, enabled = enabled) {
            Text(if (building) "Building the ride…" else "Ride this")
        }
    }
}

