// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.openscenicride.app.scene.Landscape
import org.openscenicride.app.scene.Marker
import org.openscenicride.app.scene.Renderer
import kotlin.math.sqrt

/**
 * The ride as a polygon landscape: about 20 times a second the scene is projected for a chase
 * camera behind the rider (see [Renderer]) and drawn into a bitmap at reduced resolution, off
 * the main thread, as one batch of triangles; the newest frame is shown, stretched to fit.
 */
@Composable
fun LandscapeView(vm: MainViewModel, scene: Landscape, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier) {
        val w = constraints.maxWidth.coerceAtLeast(1)
        val h = constraints.maxHeight.coerceAtLeast(1)
        // Fewer pixels on big screens: the look is polygonal anyway, and it keeps older tablets smooth.
        val scale = if (w.toLong() * h > 1_500_000L) 0.5f else 0.7f
        val rw = (w * scale).toInt().coerceAtLeast(160)
        val rh = (h * scale).toInt().coerceAtLeast(90)
        var frame by remember { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(scene, rw, rh) {
            val renderer = Renderer()
            val bitmaps = Array(3) { Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888) }
            var which = 0
            val sky = Paint().apply {
                shader = LinearGradient(0f, 0f, 0f, rh * 0.55f, scene.palette.skyTop, scene.palette.skyHorizon, Shader.TileMode.CLAMP)
            }
            val paint = Paint().apply { isAntiAlias = false }
            var hx = 0f
            var hy = 1f
            var first = true
            while (isActive) {
                val started = SystemClock.elapsedRealtime()
                val route = scene.route
                val progress = vm.ride.value.progressM.coerceIn(0.0, route.lengthM)
                val ghost = vm.ghost.value
                val bmp = bitmaps[which]
                withContext(Dispatchers.Default) {
                    // Heading over ±60 m of road, eased so hairpins swing the camera smoothly.
                    val a = route.at(progress - 60); val b = route.at(progress + 60)
                    var nx = scene.x(b.lon) - scene.x(a.lon); var ny = scene.y(b.lat) - scene.y(a.lat)
                    val nl = sqrt(nx * nx + ny * ny)
                    if (nl > 1f) {
                        nx /= nl; ny /= nl
                        if (first) { hx = nx; hy = ny; first = false } else { hx += (nx - hx) * 0.12f; hy += (ny - hy) * 0.12f }
                        val hl = sqrt(hx * hx + hy * hy).coerceAtLeast(1e-3f); hx /= hl; hy /= hl
                    }
                    val p = route.at(progress)
                    val px = scene.x(p.lon); val py = scene.y(p.lat)
                    val pz = scene.groundAt(px, py) + Landscape.ROAD_LIFT_M
                    val markers = buildList {
                        if (ghost != null) {
                            val g = route.at(ghost.distanceM)
                            val gx = scene.x(g.lon); val gy = scene.y(g.lat)
                            add(Marker(gx, gy, scene.groundAt(gx, gy) + Landscape.ROAD_LIFT_M, hx, hy, scene.palette.ghost))
                        }
                        add(Marker(px, py, pz, hx, hy, scene.palette.rider))
                    }
                    val cam = Renderer.chaseCamera(px, py, pz, hx, hy, scene::groundAt, rw.toFloat() / rh)
                    renderer.render(scene, cam, rw, rh, markers)
                    val canvas = Canvas(bmp)
                    canvas.drawRect(0f, 0f, rw.toFloat(), rh.toFloat(), sky)
                    // vertexCount counts floats (x and y): two per vertex.
                    canvas.drawVertices(
                        Canvas.VertexMode.TRIANGLES, renderer.vertexCount * 2, renderer.xy, 0,
                        null, 0, renderer.rgba, 0, null, 0, 0, paint,
                    )
                }
                frame = bmp.asImageBitmap()
                which = (which + 1) % bitmaps.size
                val spent = SystemClock.elapsedRealtime() - started
                delay((FRAME_MS - spent).coerceAtLeast(5))
            }
        }
        frame?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
    }
}

private const val FRAME_MS = 50L
