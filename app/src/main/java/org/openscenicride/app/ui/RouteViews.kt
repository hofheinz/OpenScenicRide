// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp
import org.openscenicride.app.route.Route
import kotlin.math.max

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
            Text(route.name, style = MaterialTheme.typography.titleMedium, maxLines = 2)
            Text(
                "${(ride.progressM / 1000).format(1)} of ${(route.lengthM / 1000).format(1)} km · " +
                    "${route.totalAscentM.format(0)} m of climbing",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            ElevationProfile(route, ride.progressM, Modifier.fillMaxWidth().height(120.dp))
            Text(
                "${route.minElevationM.format(0)}–${route.maxElevationM.format(0)} m above sea level",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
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
                Text("Route finished. Well ridden!", style = MaterialTheme.typography.titleMedium, color = colors.primary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = vm::restartRoute) { Text("Restart") }
                OutlinedButton(onClick = openFile, enabled = !ride.loading) { Text("Other route") }
                TextButton(onClick = vm::closeRoute) { Text("Close") }
            }
        }
    }
}

/** The route's elevation profile; the part already ridden is shaded and a marker shows the rider. */
@Composable
internal fun ElevationProfile(route: Route, progressM: Double, modifier: Modifier = Modifier) {
    val profile = remember(route) { route.profile(PROFILE_POINTS) }
    val colors = MaterialTheme.colorScheme
    val lineColor = colors.secondary
    val areaColor = colors.secondary.copy(alpha = 0.18f)
    val doneColor = colors.primary.copy(alpha = 0.30f)
    val markerColor = colors.primary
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
        drawLine(markerColor, Offset(px, 0f), Offset(px, h), strokeWidth = 1.5.dp.toPx())
        drawCircle(markerColor, radius = 5.dp.toPx(), center = Offset(px, y(markerElevation)))
    }
}

private const val PROFILE_POINTS = 300
private const val MIN_VERTICAL_SPAN_M = 50.0
