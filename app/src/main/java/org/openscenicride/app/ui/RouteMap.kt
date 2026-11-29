// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale

/**
 * A map (MapLibre with OpenFreeMap tiles, no key) showing [path] as a line and [position] as a
 * dot. With [interactive] off it is a still picture that does not steal scrolling gestures.
 * The style shows the OpenStreetMap / OpenMapTiles attribution itself.
 */
@Composable
fun RouteMap(
    path: List<Pair<Double, Double>>,
    position: Pair<Double, Double>?,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).also { it.onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }

    // MapView needs the host's lifecycle forwarded, and must be destroyed when it leaves the UI.
    DisposableEffect(lifecycle, mapView) {
        var started = false
        var resumed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    mapView.onStart()
                    started = true
                }
                Lifecycle.Event.ON_RESUME -> {
                    mapView.onResume()
                    resumed = true
                }
                Lifecycle.Event.ON_PAUSE -> {
                    mapView.onPause()
                    resumed = false
                }
                Lifecycle.Event.ON_STOP -> {
                    mapView.onStop()
                    started = false
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (resumed) mapView.onPause()
            if (started) mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { m ->
            m.uiSettings.setAllGesturesEnabled(interactive)
            m.setStyle(Style.Builder().fromUri(STYLE_URL)) { s ->
                s.addSource(GeoJsonSource(ROUTE_SOURCE, EMPTY))
                s.addLayer(
                    LineLayer(ROUTE_LAYER, ROUTE_SOURCE).withProperties(
                        PropertyFactory.lineColor(ROUTE_COLOR),
                        PropertyFactory.lineWidth(5f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    ),
                )
                s.addSource(GeoJsonSource(POSITION_SOURCE, EMPTY))
                s.addLayer(
                    CircleLayer(POSITION_LAYER, POSITION_SOURCE).withProperties(
                        PropertyFactory.circleColor(POSITION_COLOR),
                        PropertyFactory.circleRadius(7f),
                        PropertyFactory.circleStrokeColor("#FFFFFF"),
                        PropertyFactory.circleStrokeWidth(2f),
                    ),
                )
                map = m
                style = s
            }
        }
    }

    LaunchedEffect(style, path) {
        val s = style ?: return@LaunchedEffect
        s.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.setGeoJson(if (path.size >= 2) lineGeoJson(path) else EMPTY)
        if (path.size >= 2) {
            val bounds = LatLngBounds.Builder().apply { path.forEach { include(LatLng(it.first, it.second)) } }.build()
            val padding = (32 * context.resources.displayMetrics.density).toInt()
            map?.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, padding))
        }
    }

    LaunchedEffect(style, position) {
        val s = style ?: return@LaunchedEffect
        s.getSourceAs<GeoJsonSource>(POSITION_SOURCE)?.setGeoJson(position?.let(::pointGeoJson) ?: EMPTY)
    }

    AndroidView(factory = { mapView }, modifier = modifier)
}

private const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
private const val ROUTE_SOURCE = "osr-route"
private const val ROUTE_LAYER = "osr-route-line"
private const val POSITION_SOURCE = "osr-position"
private const val POSITION_LAYER = "osr-position-dot"
private const val ROUTE_COLOR = "#2F6A85" // glacier, deep
private const val POSITION_COLOR = "#E0B45A" // larch
private const val EMPTY = """{"type":"FeatureCollection","features":[]}"""

private fun lineGeoJson(path: List<Pair<Double, Double>>): String =
    path.joinToString(",", prefix = """{"type":"Feature","properties":{},"geometry":{"type":"LineString","coordinates":[""", postfix = "]}}") {
        String.format(Locale.US, "[%.6f,%.6f]", it.second, it.first)
    }

private fun pointGeoJson(p: Pair<Double, Double>): String =
    String.format(Locale.US, """{"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":[%.6f,%.6f]}}""", p.second, p.first)
