// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.openscenicride.app.Features
import org.openscenicride.app.imagery.PhotoSources
import org.openscenicride.app.route.BRouter
import org.openscenicride.app.route.Climb
import org.openscenicride.app.scene.OsmTiles
import org.openscenicride.app.scene.TerrainTiles
import org.openscenicride.app.imagery.Sequences
import org.openscenicride.app.library.RideLibrary
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private enum class RidesView(val title: String) {
    PLAN("Plan"), FIND("Photos"), CLIMBS("Climbs"), FAVORITES("Favourites"), HISTORY("History");

    companion object {
        /** The views offered: the photo search only while street photos are switched on. */
        val shown: List<RidesView> get() = entries.filter { it != FIND || Features.STREET_PHOTOS }
    }
}

/**
 * Rides: plan a route on the map, ride a famous climb, or pick a ride from the favourites or
 * the history. (With street photos switched on: also find stretches photographed for
 * Panoramax or KartaView near a place and ride along one.)
 */
@Composable
fun RidesScreen(vm: MainViewModel) {
    val rides by vm.rides.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    var view by rememberSaveable { mutableStateOf(RidesView.PLAN) }

    // Back closes the preview first (registered after the app's own handler, so it comes first).
    BackHandler(enabled = rides.preview != null) { vm.closePreview() }

    rides.preview?.let { preview ->
        val entry = library.firstOrNull { it.id == preview.key }
            ?: preview.summary?.let { s -> library.firstOrNull { it.details.sequenceId == s.id } }
        PreviewScreen(
            vm,
            preview,
            entry = entry,
            detail = preview.summary?.let { rides.details[it.id] },
            building = rides.building == preview.key,
            step = rides.step,
            error = rides.error,
        )
        return
    }

    val viewButtons: @Composable () -> Unit = {
        // One line, scrolling sideways when the screen is too narrow for all of them.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            RidesView.shown.forEach { v ->
                val count = when (v) {
                    RidesView.PLAN, RidesView.FIND, RidesView.CLIMBS -> null
                    RidesView.FAVORITES -> library.count { it.favorite }
                    RidesView.HISTORY -> library.size
                }
                val label = v.title + (count?.let { " ($it)" } ?: "")
                if (v == view) {
                    Button(onClick = { view = v }) { Text(label, maxLines = 1) }
                } else {
                    OutlinedButton(onClick = { view = v }) { Text(label, maxLines = 1) }
                }
            }
        }
    }

    // The planning map must not sit in a scrolling column (it would fight over the drags).
    if (view == RidesView.PLAN || (view == RidesView.FIND && !Features.STREET_PHOTOS)) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            viewButtons()
            PlanRoute(vm)
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier.widthIn(max = MAX_CONTENT_WIDTH),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            viewButtons()
            when (view) {
                RidesView.PLAN -> Unit
                RidesView.FIND -> FindRides(vm, rides, library)
                RidesView.CLIMBS -> ClimbList(vm, rides)
                RidesView.FAVORITES -> RideList(vm, library.filter { it.favorite }, rides, favoritesView = true)
                RidesView.HISTORY -> RideList(vm, library, rides, favoritesView = false)
            }
        }
    }
}

@Composable
private fun FindRides(vm: MainViewModel, rides: MainViewModel.PhotoRidesState, library: List<RideLibrary.Entry>) {
    var query by rememberSaveable { mutableStateOf("") }
    val radiusKm by vm.ridesRadiusKm.collectAsStateWithLifecycle()
    val roadFilter by vm.roadFilter.collectAsStateWithLifecycle()
    val sortNearest by vm.sortNearest.collectAsStateWithLifecycle()
    val photoSources by vm.photoSources.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val busy = rides.searching || rides.building != null

    Text(
        "Planned routes often have long stretches without street photos. Here you can find roads " +
            "that someone photographed for Panoramax or KartaView, and ride along them with photos all the way.",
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
    ChoiceRow(
        label = "Within",
        choices = MainViewModel.RIDES_RADIUS_CHOICES_KM,
        selected = radiusKm,
        text = { "$it km" },
        onSelect = vm::setRidesRadius,
    )
    ChoiceRow(
        label = "Photos from",
        choices = PhotoSources.entries,
        selected = photoSources,
        text = { it.label },
        onSelect = vm::setPhotoSources,
    )
    ChoiceRow(
        label = "Roads",
        choices = Sequences.RoadFilter.entries,
        selected = roadFilter,
        text = { it.label },
        onSelect = vm::setRoadFilter,
    )
    ChoiceRow(
        label = "Order",
        choices = listOf(true, false),
        selected = sortNearest,
        text = { if (it) "Nearest first" else "Longest first" },
        onSelect = vm::setSortNearest,
    )
    Text(
        "The road type is judged by how fast the photos were taken: fast roads above " +
            "${Sequences.Travel.ROAD_MAX_KMH.roundToInt()} km/h, bike and foot below ${Sequences.Travel.BIKE_MAX_KMH.roundToInt()} km/h.",
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
    )
    Button(onClick = { vm.findPhotoRides(query) }, enabled = !busy && query.isNotBlank()) {
        Text("Search")
    }

    if (busy) {
        Text(rides.step ?: "", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        if (rides.searching && rides.total > 0) {
            LinearProgressIndicator(progress = { rides.done.toFloat() / rides.total }, modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
    rides.error?.let { Notice(it, isError = true) }
    if (!busy) rides.sourceNote?.let { Notice("Some results are missing: $it.", isError = false) }

    val place = rides.place
    val shown = rides.sequences.filter { roadFilter.accepts(it.travel) }.let { list ->
        if (sortNearest) {
            list.sortedBy { it.distanceFromCentreM }
        } else {
            list.sortedByDescending { shownLengthM(rides.details[it.id], it) }
        }
    }
    if (rides.searched && !busy && rides.error == null) {
        val hidden = rides.sequences.size - shown.size
        when {
            rides.sequences.isEmpty() -> Text(
                "No photo sequences of 300 m or more near ${place?.name ?: "this place"}. Try a larger area.",
                style = MaterialTheme.typography.bodyMedium,
            )
            shown.isEmpty() -> Text(
                "All $hidden sequences found are hidden by the road filter.",
                style = MaterialTheme.typography.bodyMedium,
            )
            hidden > 0 -> Text(
                "$hidden more ${if (hidden == 1) "sequence is" else "sequences are"} hidden by the road filter.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
    if (rides.searched && !busy && rides.scatteredHidden > 0) {
        Text(
            "${rides.scatteredHidden} photo ${if (rides.scatteredHidden == 1) "collection was" else "collections were"} " +
                "left out: their photos were taken on different days and places, so they are no ride.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
    if (shown.isNotEmpty() && place != null) {
        Text(
            "Near ${place.name}${if (place.detail.isNotEmpty()) " (${place.detail})" else ""}, " +
                "${if (sortNearest) "nearest" else "longest"} first. Distances are to the nearest photo. Lengths " +
                "“about … here” are estimated from a sample; “to ride” is the stretch a ride would follow.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
    for (sequence in shown) {
        val entry = library.firstOrNull { it.details.sequenceId == sequence.id }
        SequenceCard(
            sequence = sequence,
            detail = rides.details[sequence.id],
            building = rides.building == sequence.id,
            enabled = !busy,
            favorite = entry?.favorite == true,
            onPreview = { vm.previewSequence(sequence) },
            onRide = { vm.rideSequence(sequence) },
            onFavorite = {
                when {
                    entry == null -> vm.saveSequenceAsFavorite(sequence)
                    else -> vm.setFavorite(entry, !entry.favorite)
                }
            },
        )
    }

    Text(
        "Photos: Panoramax and KartaView contributors (CC BY-SA 4.0). Place search: GeoNames via Open-Meteo. " +
            "Elevation: Copernicus DEM GLO-90 via Open-Meteo.",
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
    )
}

/** A row of mutually exclusive choices, the selected one filled. */
@Composable
internal fun <T> ChoiceRow(label: String, choices: List<T>, selected: T, text: (T) -> String, onSelect: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // One line, scrolling sideways on narrow screens rather than wrapping a button.
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            choices.forEach { c ->
                if (c == selected) {
                    FilledTonalButton(onClick = { onSelect(c) }) { Text(text(c), maxLines = 1) }
                } else {
                    OutlinedButton(onClick = { onSelect(c) }) { Text(text(c), maxLines = 1) }
                }
            }
        }
    }
}

@Composable
private fun SequenceCard(
    sequence: Sequences.Summary,
    detail: MainViewModel.SequenceDetail?,
    building: Boolean,
    enabled: Boolean,
    favorite: Boolean,
    onPreview: () -> Unit,
    onRide: () -> Unit,
    onFavorite: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${lengthLabel(detail, sequence)} · ${(sequence.distanceFromCentreM / 1000).format(1)} km away",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            StarButton(favorite, enabled = enabled, onClick = onFavorite)
        }
        val kind = when {
            sequence.panoramaShare >= 0.5 -> "360° photos"
            sequence.panoramaShare > 0.0 -> "some 360° photos"
            else -> "flat photos"
        }
        Text(
            listOfNotNull(
                sequence.firstDate,
                sequence.source,
                travelText(sequence.travel, sequence.typicalSpeedKmh),
                kind,
                detail?.lengthKm?.let { "whole sequence ${it.format(1)} km" },
                detail?.photoCount?.let { "$it photos in all" } ?: "${sequence.photosSeen} photos seen",
                sequence.host,
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            OutlinedButton(onClick = onPreview, enabled = enabled) { Text("Preview", maxLines = 1) }
            Button(onClick = onRide, enabled = enabled) {
                Text(if (building) "Building…" else "Ride this", maxLines = 1)
            }
        }
    }
}

/** Favourites or history: rides kept on the phone, with what can be done with them. */
@Composable
private fun RideList(
    vm: MainViewModel,
    entries: List<RideLibrary.Entry>,
    rides: MainViewModel.PhotoRidesState,
    favoritesView: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val totalMb = entries.sumOf { it.sizeBytes } / 1_000_000.0
    Text(
        if (favoritesView) {
            "Rides you marked with a star. They stay until you remove them, and can keep their photos " +
                "on the phone to ride without a connection."
        } else {
            "Every route you opened or built, most recent first. The last " +
                "${RideLibrary.DEFAULT_MAX_HISTORY} are kept, plus all favourites."
        },
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant,
    )
    if (entries.isEmpty()) {
        Text(
            if (favoritesView) "No favourites yet. Tap the ☆ on a ride (in the search, a preview or the history)." else "No rides yet.",
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    Text(
        "${entries.size} ${if (entries.size == 1) "ride" else "rides"}, ${String.format("%.1f", totalMb)} MB on this phone " +
            "(route and photo list; the photos themselves are loaded when needed).",
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
    )
    rides.error?.let { Notice(it, isError = true) }
    if (!favoritesView && entries.any { !it.favorite }) {
        OutlinedButton(onClick = vm::clearHistory) { Text("Clear history (keeps favourites)") }
    }
    val busy = rides.building != null
    val offline by vm.offline.collectAsStateWithLifecycle()
    for (entry in entries) {
        RideCard(
            entry = entry,
            building = rides.building == entry.id,
            enabled = !busy,
            offlineProgress = offline[entry.id],
            offlineEstimateMb = vm.offlineEstimateBytes(entry) / 1_000_000.0,
            onKeepOffline = { vm.keepOffline(entry) },
            onRemoveOffline = { vm.removeOffline(entry) },
            onPreview = { vm.previewFromLibrary(entry) },
            onRide = { vm.rideFromLibrary(entry) },
            onFavorite = { vm.setFavorite(entry, !entry.favorite) },
            onDelete = { vm.deleteRide(entry) },
        )
    }
}

@Composable
private fun RideCard(
    entry: RideLibrary.Entry,
    building: Boolean,
    enabled: Boolean,
    offlineProgress: MainViewModel.OfflineProgress?,
    offlineEstimateMb: Double,
    onKeepOffline: () -> Unit,
    onRemoveOffline: () -> Unit,
    onPreview: () -> Unit,
    onRide: () -> Unit,
    onFavorite: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val d = entry.details
    Panel {
        if (entry.bestSeconds != null) {
            Text(
                "Best ${org.openscenicride.app.ride.Run.clock(entry.bestSeconds)} · ${entry.runCount} " +
                    if (entry.runCount == 1) "ride" else "rides",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(d.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, modifier = Modifier.weight(1f))
            StarButton(entry.favorite, onClick = onFavorite)
        }
        val travel = d.travel?.let { name -> Sequences.Travel.entries.firstOrNull { it.name == name } }
        Text(
            listOfNotNull(
                "${(d.lengthM / 1000).format(1)} km",
                "${d.ascentM.roundToInt()} m up",
                travel?.let { travelText(it, d.typicalSpeedKmh) },
                if (!Features.STREET_PHOTOS) null else if (entry.photoCount > 0) "${entry.photoCount} photos" else "no photos",
                d.capturedOn?.takeIf { Features.STREET_PHOTOS }?.let { "photos from $it" },
                "used ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(entry.lastUsedAt))}",
                String.format("%.1f MB", entry.sizeBytes / 1_000_000.0),
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onPreview, enabled = enabled) { Text("Preview") }
            Button(onClick = onRide, enabled = enabled) { Text(if (building) "Opening…" else "Ride") }
            TextButton(onClick = onDelete, enabled = enabled && offlineProgress == null) { Text("Remove") }
        }
        // Favourites can keep their photos on the phone, to ride without a connection.
        if (Features.STREET_PHOTOS && entry.favorite && entry.photoCount > 0) {
            when {
                offlineProgress != null -> {
                    Text(
                        if (offlineProgress.total == 0) {
                            "Preparing offline photos…"
                        } else {
                            "Keeping photos offline… ${offlineProgress.done} of ${offlineProgress.total}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    if (offlineProgress.total > 0) {
                        LinearProgressIndicator(
                            progress = { offlineProgress.done.toFloat() / offlineProgress.total },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                entry.offlineCount > 0 -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Photos kept offline: ${entry.offlineCount}, " +
                            String.format("%.1f MB", entry.offlineBytes / 1_000_000.0),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onRemoveOffline) { Text("Remove") }
                }
                else -> OutlinedButton(onClick = onKeepOffline, enabled = enabled) {
                    Text("Keep photos offline (≈ ${String.format("%.0f", offlineEstimateMb.coerceAtLeast(1.0))} MB)", maxLines = 1)
                }
            }
        }
    }
}

/** Famous climbs, ridden as a 3D landscape. */
@Composable
private fun ClimbList(vm: MainViewModel, rides: MainViewModel.PhotoRidesState) {
    val colors = MaterialTheme.colorScheme
    Text(
        "Famous climbs, ridden as a landscape: the road from OpenStreetMap (via BRouter), the mountains from open " +
            "elevation data. Try them on the Moon or in a storm too (World, in the route panel).",
        style = MaterialTheme.typography.bodyMedium,
    )
    rides.step?.takeIf { rides.building != null }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    rides.error?.let { Notice(it, isError = true) }
    for (climb in Climb.ALL) {
        Panel {
            Text(climb.name, style = MaterialTheme.typography.titleMedium)
            Text(
                "From ${climb.from}, ${climb.country} · ${climb.classicKm} km · +${climb.classicGainM} m · " +
                    String.format("%.1f %%", climb.averagePercent),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            Button(onClick = { vm.rideClimb(climb) }, enabled = rides.building == null) {
                Text(if (rides.building == climb.name) "Getting the road…" else "Ride this climb")
            }
        }
    }
    Text(
        "Roads © OpenStreetMap contributors (ODbL), routed by BRouter. ${OsmTiles.CREDIT}. " + TerrainTiles.ATTRIBUTION,
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
    )
}

/** A large star: filled for favourites. Big enough to hit on a bike. */
@Composable
internal fun StarButton(favorite: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled) {
        Text(
            if (favorite) "★" else "☆",
            fontSize = 30.sp,
            color = if (favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun travelText(travel: Sequences.Travel, kmh: Double?): String =
    if (kmh == null) travel.label else "${travel.label}, ~${kmh.roundToInt()} km/h"

/**
 * A look at a sequence before riding it: its photos as a slideshow, and where it goes.
 * Portrait: photo above the controls and map. Landscape: photo on the left, the rest beside it.
 */
@Composable
private fun PreviewScreen(
    vm: MainViewModel,
    preview: MainViewModel.PreviewState,
    entry: RideLibrary.Entry?,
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
    var frameIndex by rememberSaveable(preview.key) { mutableStateOf(0) }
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
                    preview.summary?.let { "${lengthLabel(detail, it)} · ${it.firstDate ?: ""}" } ?: preview.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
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
                frames.isEmpty() -> Text(
                    if (preview.summary != null) {
                        "This sequence has no photos to show."
                    } else {
                        "No photos are known along this ride. For a route from a GPX file, run “Check street photos” " +
                            "on the Bike tab first."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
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
            if (!preview.loading && preview.path.size >= 2) {
                val p = if (ready) preview.run[frames[pointerIndex].photoIndex].let { it.lat to it.lon } else null
                RouteMap(path = preview.path, position = p, modifier = modifier.clip(RoundedCornerShape(16.dp)))
            }
        }
        val actions: @Composable () -> Unit = {
            error?.let { Notice(it, isError = true) }
            if (building && step != null) {
                Text(step, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = vm::rideFromPreview,
                    enabled = !building && !preview.loading && preview.error == null,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (building) "Building the ride…" else "Ride this", maxLines = 1)
                }
                StarButton(
                    favorite = entry?.favorite == true,
                    enabled = !building && !preview.loading && preview.error == null,
                    onClick = {
                        val summary = preview.summary
                        when {
                            entry != null -> vm.setFavorite(entry, !entry.favorite)
                            summary != null -> vm.saveSequenceAsFavorite(summary)
                        }
                    },
                )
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
 * The length to show for a sequence: the stretch that would be ridden (once loaded), else the
 * estimate of what the search saw near the place.
 */
private fun lengthLabel(detail: MainViewModel.SequenceDetail?, sequence: Sequences.Summary): String {
    val km = (shownLengthM(detail, sequence) / 1000).format(1)
    return when {
        detail?.rideLengthM != null -> "$km km to ride"
        detail?.wholeInArea == true && detail.lengthKm != null -> "$km km"
        else -> "about $km km here"
    }
}

/**
 * The length shown on a card, and the one "Longest first" sorts by (build 11 sorted by another
 * one): the stretch a ride follows once loaded; else the catalogue's length when the whole
 * sequence lies in the area searched; else the estimate of what the search saw nearby (the
 * catalogue's length can cover far more than the place, or a scattered collection).
 */
private fun shownLengthM(detail: MainViewModel.SequenceDetail?, sequence: Sequences.Summary): Double = when {
    detail?.rideLengthM != null -> detail.rideLengthM
    detail?.wholeInArea == true && detail.lengthKm != null -> detail.lengthKm * 1000
    else -> sequence.estimatedLengthM
}
private const val PREFETCH_AHEAD = 4
private const val SLIDE_MS = 1200L

/**
 * Plan a route on the map: tap the start, then the finish; each further tap goes on from the
 * finish. BRouter finds the road (OpenStreetMap), and the ride shows it as a landscape.
 */
@Composable
private fun ColumnScope.PlanRoute(vm: MainViewModel) {
    val plan by vm.plan.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    var query by rememberSaveable { mutableStateOf("") }
    val startAt = remember { vm.planStartView() }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Go to a place") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Button(onClick = { vm.planSearch(query) }, enabled = query.isNotBlank() && !plan.searching) {
            Text(if (plan.searching) "…" else "Go")
        }
    }
    ChoiceRow("Roads for", BRouter.Profile.entries.toList(), plan.profile, { it.title }, vm::planProfile)
    RouteMap(
        path = plan.path,
        position = null,
        modifier = Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(16.dp)),
        interactive = true,
        points = plan.points,
        onTap = { lat, lon -> vm.planAddPoint(lat, lon) },
        focus = plan.focus,
        focusCount = plan.focusCount,
        startAt = startAt,
        fitPath = false,
    )
    val hint = when {
        plan.routing -> "Finding the road…"
        plan.points.isEmpty() -> "Tap the map where the ride starts."
        plan.points.size == 1 -> "Now tap where it ends."
        plan.lengthM != null -> "${((plan.lengthM ?: 0.0) / 1000).format(1)} km · ${plan.ascentM?.roundToInt() ?: 0} m up. " +
            "Tap again to go on from the finish."
        else -> null
    }
    hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    plan.error?.let { Notice(it, isError = true) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = vm::ridePlan, enabled = plan.lengthM != null && !plan.routing && !plan.opening) {
            Text(if (plan.opening) "Opening…" else "Ride this route", maxLines = 1)
        }
        OutlinedButton(onClick = vm::planUndo, enabled = plan.points.isNotEmpty()) { Text("Undo", maxLines = 1) }
        TextButton(onClick = vm::planClear, enabled = plan.points.isNotEmpty()) { Text("Clear", maxLines = 1) }
    }
    Text(
        "Roads © OpenStreetMap contributors (ODbL), routed by BRouter; up to about 100 km per route.",
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
        maxLines = 2,
    )
}
