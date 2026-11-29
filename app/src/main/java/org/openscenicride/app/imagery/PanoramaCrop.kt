// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Which part of a photo to show. A 360° panorama (equirectangular: 360° across, 180° down) is
 * turned to face the direction of travel by cutting out a [fovDeg]-wide window around it; the
 * centre of the image looks towards the photo's azimuth. A flat photo is cropped to fill the view.
 */
object PanoramaCrop {

    /** A source rectangle and the share of the view's width it fills, left to right. */
    data class Strip(val srcLeft: Int, val srcTop: Int, val srcWidth: Int, val srcHeight: Int, val dstWidthFraction: Double)

    /**
     * Whether [photo], decoded as [width] × [height], is a 360° panorama. Panoramax says so;
     * KartaView does not, so an image from there exactly twice as wide as high counts as one
     * (equirectangular panoramas always are; phone photos are 4:3 or 16:9).
     */
    fun isPanorama(photo: StreetImage, width: Int, height: Int): Boolean =
        photo.isPanorama || (photo.source == KartaViewProvider.NAME && kotlin.math.abs(width - 2 * height) <= height / 50)

    /** Signed angle from [from] to [to], -180 to 180 degrees. */
    fun signedAngle(from: Double, to: Double): Double = ((to - from) % 360.0 + 540.0) % 360.0 - 180.0

    /**
     * The window of a panorama [imageW] × [imageH] that looks towards [viewHeadingDeg], for a view
     * with the aspect ratio [viewAspect] (width / height). One strip, or two when the window wraps
     * around the image's left and right edges.
     */
    fun forPanorama(
        imageW: Int,
        imageH: Int,
        viewHeadingDeg: Double,
        imageAzimuthDeg: Double,
        fovDeg: Double,
        viewAspect: Double,
        horizonShift: Double = 0.03,
    ): List<Strip> {
        val cropW = (imageW * fovDeg / 360.0).roundToInt().coerceIn(1, imageW)
        val cropH = (cropW / viewAspect).roundToInt().coerceIn(1, imageH)
        // Slightly below the horizon: the road matters more than the sky.
        val centreY = imageH * (0.5 + horizonShift)
        val top = (centreY - cropH / 2.0).roundToInt().coerceIn(0, imageH - cropH)
        val centreX = imageW * (0.5 + signedAngle(imageAzimuthDeg, viewHeadingDeg) / 360.0)
        var left = (centreX - cropW / 2.0).roundToInt() % imageW
        if (left < 0) left += imageW
        return if (left + cropW <= imageW) {
            listOf(Strip(left, top, cropW, cropH, 1.0))
        } else {
            val first = imageW - left
            listOf(
                Strip(left, top, first, cropH, first.toDouble() / cropW),
                Strip(0, top, cropW - first, cropH, (cropW - first).toDouble() / cropW),
            )
        }
    }

    /** The centre part of a flat photo that fills a view with the aspect ratio [viewAspect]. */
    fun forFlat(imageW: Int, imageH: Int, viewAspect: Double): Strip {
        val imageAspect = imageW.toDouble() / imageH
        return if (imageAspect > viewAspect) {
            val w = max(1, min(imageW, (imageH * viewAspect).roundToInt()))
            Strip((imageW - w) / 2, 0, w, imageH, 1.0)
        } else {
            val h = max(1, min(imageH, (imageW / viewAspect).roundToInt()))
            Strip(0, (imageH - h) / 2, imageW, h, 1.0)
        }
    }
}
