// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.openscenicride.app.Features
import org.openscenicride.app.imagery.PhotoCoverage
import org.openscenicride.app.library.RideLibrary
import org.openscenicride.app.ride.Run
import org.openscenicride.app.route.Route
import org.openscenicride.app.sim.World
import kotlin.math.max
import kotlin.math.roundToInt

/** Open a GPX file, or show the route being ridden with its elevation profile and progress. */
@Composable
internal fun RoutePanel(
    vm: MainViewModel,
    ride: MainViewModel.RideState,
    /** True when the resistance does not follow the grade, so riders know why nothing changes. */
    showResistanceHint: Boolean = false,
) {
    // GPX files come with all sorts of MIME types (often application/octet-stream), so accept
    // any file and let the parser decide.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.openRoute(uri)
    }
    val openFile = { picker.launch(arrayOf("*/*")) }
    val colors = MaterialTheme.colorScheme
    val ghost by vm.ghost.collectAsStateWithLifecycle()
    val world by vm.world.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val libraryEntry = vm.currentLibraryEntry(library)
    val photos by vm.photos.collectAsStateWithLifecycle()

    Panel {
        val route = ride.route
        if (route == null) {
            Text("Ride a route", style = MaterialTheme.typography.titleMedium)
            Text(
                "Open a GPX file, for example from komoot, Strava, gpx.studio or BRouter-web, or open or " +
                    "share one from another app. The route's ups and downs then set the resistance.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            ride.error?.let { Notice(it, isError = true) }
            Button(onClick = openFile, enabled = !ride.loading) {
                Text(if (ride.loading) "Opening…" else "Open GPX file")
            }
        } else {
            // "Shorten…": choose a section with a range slider; the profile dims the rest.
            var trimming by remember(route) { mutableStateOf(false) }
            var section by remember(route) { mutableStateOf(0f..route.lengthM.toFloat()) }
            Text(route.name, style = MaterialTheme.typography.titleMedium, maxLines = 2)
            Text(
                "${(ride.progressM / 1000).format(1)} of ${(route.lengthM / 1000).format(1)} km · " +
                    "${route.totalAscentM.format(0)} m of climbing",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            val mapPath = remember(route) { route.pathPoints() }
            val here = route.at(ride.progressM)
            RouteMap(
                path = mapPath,
                position = here.lat to here.lon,
                modifier = Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(16.dp)),
                interactive = false,
            )
            ElevationProfile(
                route,
                ride.progressM,
                Modifier.fillMaxWidth().height(120.dp),
                selection = if (trimming) section.start.toDouble()..section.endInclusive.toDouble() else null,
                ghostM = ghost?.distanceM,
            )
            RunLine(ride, ghost, libraryEntry)
            if (Features.STREET_PHOTOS) photos.report?.let { CoverageStrip(it, Modifier.fillMaxWidth().height(8.dp)) }
            Text(
                "${route.minElevationM.format(0)}–${route.maxElevationM.format(0)} m above sea level",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            if (Features.STREET_PHOTOS) PhotoSection(photos, onCheck = vm::checkPhotos)
            if (!route.hasElevation) {
                Text(
                    "This file has no elevation data, so the route rides flat.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            ride.error?.let { Notice(it, isError = true) }
            if (showResistanceHint) {
                Text(
                    "The bike's resistance does not follow the route while “Change resistance with the grade” " +
                        "is off (below).",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.primary,
                )
            }
            if (ride.finished) {
                Text(
                    ride.finishNote ?: "Route finished. Well ridden!",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primary,
                )
            }
            ChoiceRow(
                label = "World",
                choices = World.entries,
                selected = world,
                text = { it.label },
                onSelect = vm::setWorld,
            )
            if (world != World.EARTH) {
                Text(world.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Button(onClick = vm::openRideView, modifier = Modifier.fillMaxWidth()) { Text("Start ride view") }
            if (trimming) {
                val length = section.endInclusive - section.start
                Text(
                    "Ride only km ${(section.start / 1000.0).format(1)} to ${(section.endInclusive / 1000.0).format(1)} " +
                        "(${(length / 1000.0).format(1)} km). The full route stays in the history.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                SectionSlider(section, route.lengthM.toFloat()) { section = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            vm.trimRoute(section.start.toDouble(), section.endInclusive.toDouble())
                            trimming = false
                        },
                        enabled = length >= Route.MIN_LENGTH_M && length < route.lengthM - 1f,
                    ) { Text("Use this section") }
                    TextButton(onClick = { trimming = false }) { Text("Cancel") }
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    OutlinedButton(onClick = vm::restartRoute) { Text("Restart") }
                    OutlinedButton(onClick = { trimming = true }) { Text("Shorten…") }
                    OutlinedButton(onClick = openFile, enabled = !ride.loading) { Text("Other route") }
                    TextButton(onClick = vm::closeRoute) { Text("Close") }
                }
            }
        }
    }
}

/** The route's elevation profile; the part already ridden is shaded and a marker shows the rider. */
@Composable
internal fun ElevationProfile(
    route: Route,
    progressM: Double,
    modifier: Modifier = Modifier,
    /** A section to highlight (metres); the rest of the profile is dimmed. */
    selection: ClosedFloatingPointRange<Double>? = null,
    /** Where the ghost (best earlier run) is, drawn as a second, paler marker. */
    ghostM: Double? = null,
) {
    val profile = remember(route) { route.profile(PROFILE_POINTS) }
    val colors = MaterialTheme.colorScheme
    val lineColor = colors.secondary
    val areaColor = colors.secondary.copy(alpha = 0.18f)
    val doneColor = colors.primary.copy(alpha = 0.30f)
    val markerColor = colors.primary
    val ghostColor = colors.onSurface.copy(alpha = 0.45f)
    val dimColor = colors.background.copy(alpha = 0.7f)
    val markerElevation = route.at(progressM).elevationM

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        // At least 50 m of vertical range, so gentle routes do not look like the Alps.
        val actual = route.maxElevationM - route.minElevationM
        val span = max(actual, MIN_VERTICAL_SPAN_M)
        val low = route.minElevationM - (span - actual) / 2
        fun x(i: Int) = w * i / (profile.size - 1)
        fun y(e: Double) = (h - 4f) - ((e - low) / span).toFloat() * (h - 12f)

        val line = Path()
        val area = Path()
        area.moveTo(0f, h)
        profile.forEachIndexed { i, e ->
            if (i == 0) line.moveTo(x(i), y(e)) else line.lineTo(x(i), y(e))
            area.lineTo(x(i), y(e))
        }
        area.lineTo(w, h)
        area.close()

        drawPath(area, color = areaColor)
        val px = (progressM / route.lengthM).toFloat().coerceIn(0f, 1f) * w
        clipRect(right = px) { drawPath(area, color = doneColor) }
        drawPath(line, color = lineColor, style = Stroke(width = 2.dp.toPx()))
        if (selection != null) {
            val x0 = (selection.start / route.lengthM).toFloat().coerceIn(0f, 1f) * w
            val x1 = (selection.endInclusive / route.lengthM).toFloat().coerceIn(0f, 1f) * w
            drawRect(dimColor, topLeft = Offset(0f, 0f), size = Size(x0, h))
            drawRect(dimColor, topLeft = Offset(x1, 0f), size = Size(w - x1, h))
        }
        if (ghostM != null) {
            val gx = (ghostM / route.lengthM).toFloat().coerceIn(0f, 1f) * w
            drawLine(ghostColor, Offset(gx, 0f), Offset(gx, h), strokeWidth = 1.5.dp.toPx())
            drawCircle(ghostColor, radius = 4.dp.toPx(), center = Offset(gx, y(route.at(ghostM).elevationM)))
        }
        drawLine(markerColor, Offset(px, 0f), Offset(px, h), strokeWidth = 1.5.dp.toPx())
        drawCircle(markerColor, radius = 5.dp.toPx(), center = Offset(px, y(markerElevation)))
    }
}

private const val PROFILE_POINTS = 300
private const val MIN_VERTICAL_SPAN_M = 50.0

/** What Panoramax and KartaView have along the route: a check button, progress, or the result. */
@Composable
private fun PhotoSection(photos: MainViewModel.PhotoState, onCheck: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val report = photos.report
    when {
        photos.checking -> {
            Text(
                "Looking for street photos along the route (Panoramax, KartaView)… ${photos.done} of ${photos.total}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            LinearProgressIndicator(
                progress = { if (photos.total == 0) 0f else photos.done.toFloat() / photos.total },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        report != null -> {
            Text(
                "Street photos: along ${percent(report.coveredFraction)} of the route, " +
                    "${percent(report.forwardFraction)} facing your way",
                style = MaterialTheme.typography.bodyMedium,
            )
            val years = listOfNotNull(report.oldest?.take(4), report.newest?.take(4)).distinct().joinToString("–")
            Text(
                "${report.nearbyCount} photos" +
                    (if (report.sources.isNotEmpty()) " (${report.sources.entries.joinToString { "${it.key} ${it.value}" }})" else "") +
                    (if (report.panoramaCount > 0) ", ${report.panoramaCount} of them 360°" else "") +
                    (if (years.isNotEmpty()) ", taken $years" else "") +
                    ". Green: photos looking ahead; blue: photos looking elsewhere.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            if (photos.failedRequests > 0) {
                Text(
                    "${photos.failedRequests} searches failed, so there may be more photos than shown.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                )
            }
            TextButton(onClick = onCheck) { Text("Check photos again") }
        }
        else -> {
            photos.error?.let { Notice(it, isError = true) }
            OutlinedButton(onClick = onCheck) { Text("Check street photos") }
        }
    }
}

/** One coloured cell per stretch of route: photos ahead, photos facing elsewhere, or none. */
@Composable
private fun CoverageStrip(report: PhotoCoverage.Report, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val ahead = colors.tertiary
    val elsewhere = colors.secondary.copy(alpha = 0.5f)
    val none = colors.outline.copy(alpha = 0.25f)
    Canvas(modifier) {
        val n = report.covered.size
        if (n == 0) return@Canvas
        val cell = size.width / n
        for (i in 0 until n) {
            val color = when {
                report.coveredForward[i] -> ahead
                report.covered[i] -> elsewhere
                else -> none
            }
            drawRect(color, topLeft = Offset(i * cell, 0f), size = Size(cell + 0.5f, size.height))
        }
    }
}

private fun percent(f: Double) = "${(f * 100).roundToInt()} %"

/** Two-thumb slider for choosing a section of the route, in metres. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SectionSlider(
    section: ClosedFloatingPointRange<Float>,
    lengthM: Float,
    onChange: (ClosedFloatingPointRange<Float>) -> Unit,
) {
    RangeSlider(value = section, onValueChange = onChange, valueRange = 0f..lengthM)
}

/** Time of the current run, the gap to the ghost, and the best time so far. */
@Composable
internal fun RunLine(ride: MainViewModel.RideState, ghost: MainViewModel.GhostState?, entry: RideLibrary.Entry?) {
    val parts = listOfNotNull(
        ride.movingSeconds?.takeIf { it > 0 }?.let { "Time ${Run.clock(it)}" },
        ghost?.gapS?.takeIf { ride.movingSeconds != null }?.let { "ghost ${Run.gap(it)}" },
        (ghost?.bestSeconds ?: entry?.bestSeconds)?.let { "best ${Run.clock(it)}" },
        entry?.runCount?.takeIf { it > 0 }?.let { "$it ${if (it == 1) "ride" else "rides"}" },
    )
    if (parts.isEmpty()) return
    val ahead = ghost?.gapS?.let { it <= 0 } ?: false
    Text(
        parts.joinToString(" · "),
        style = MaterialTheme.typography.bodyMedium,
        color = if (ahead) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
    )
}
