// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.openscenicride.app.imagery.PanoramaCrop
import org.openscenicride.app.imagery.PhotoLoader
import org.openscenicride.app.imagery.StreetImage
import kotlin.math.roundToInt

/** Horizontal field of view used when a 360° panorama is turned into a forward view. */
const val PANORAMA_FOV_DEG = 100.0

/**
 * A street photo seen in the direction [headingDeg]: 360° panoramas are turned to face it,
 * flat photos are cropped to fill the view. A new photo fades in over the previous one.
 */
@Composable
fun StreetPhoto(
    loader: PhotoLoader,
    photo: StreetImage,
    headingDeg: Double,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
) {
    var shown by remember { mutableStateOf<Shown?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(photo.id) {
        val url = photo.sdUrl ?: photo.thumbUrl
        val bitmap = url?.let { loader.load(it) }
        if (bitmap != null) {
            shown = Shown(photo, bitmap.asImageBitmap(), headingDeg)
            failed = false
        } else {
            failed = true
        }
    }
    Box(modifier.clip(RoundedCornerShape(cornerRadius)).background(Color.Black)) {
        Crossfade(targetState = shown, animationSpec = tween(450), label = "street-photo") { current ->
            if (current != null) {
                // Each photo keeps the direction it was loaded for, also while it fades out.
                Canvas(Modifier.fillMaxSize()) { drawStreetPhoto(current.image, current.photo, current.headingDeg) }
            }
        }
        if (shown == null || failed) {
            Text(
                if (failed) "This photo could not be loaded" else "Loading photo…",
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}



private class Shown(val photo: StreetImage, val image: ImageBitmap, val headingDeg: Double)

private fun DrawScope.drawStreetPhoto(image: ImageBitmap, photo: StreetImage, headingDeg: Double) {
    val dstW = size.width.roundToInt()
    val dstH = size.height.roundToInt()
    if (dstW <= 0 || dstH <= 0) return
    val aspect = dstW.toDouble() / dstH
    if (photo.isPanorama) {
        val strips = PanoramaCrop.forPanorama(
            image.width, image.height, headingDeg, photo.azimuthDeg ?: headingDeg, PANORAMA_FOV_DEG, aspect,
        )
        var x = 0
        strips.forEachIndexed { i, s ->
            val w = if (i == strips.lastIndex) dstW - x else (s.dstWidthFraction * dstW).roundToInt()
            drawImage(
                image,
                srcOffset = IntOffset(s.srcLeft, s.srcTop),
                srcSize = IntSize(s.srcWidth, s.srcHeight),
                dstOffset = IntOffset(x, 0),
                dstSize = IntSize(w, dstH),
                filterQuality = FilterQuality.Medium,
            )
            x += w
        }
    } else {
        val s = PanoramaCrop.forFlat(image.width, image.height, aspect)
        drawImage(
            image,
            srcOffset = IntOffset(s.srcLeft, s.srcTop),
            srcSize = IntSize(s.srcWidth, s.srcHeight),
            dstOffset = IntOffset(0, 0),
            dstSize = IntSize(dstW, dstH),
            filterQuality = FilterQuality.Medium,
        )
    }
}

/** "Photo: Jane · CC-BY-SA-4.0 · Panoramax (panoramax.openstreetmap.fr) · 2024-08-08" */
fun photoCredit(photo: StreetImage): String = listOfNotNull(
    "Photo: ${photo.producer ?: "Panoramax contributor"}",
    photo.license ?: "licence unknown",
    "${photo.source}${photo.host?.let { " ($it)" } ?: ""}",
    photo.capturedAt?.take(10),
).joinToString(" · ")
