// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import org.openscenicride.app.imagery.PanoramaCrop
import org.openscenicride.app.imagery.StreetImage
import java.io.ByteArrayOutputStream

/**
 * Small offline copies of street photos: only the part a ride shows. A 360° panorama keeps a
 * [FOV_DEG]-wide window towards the direction of travel (626 × 417 px from Panoramax's 2048 px
 * `sd` size, about 50 kB as JPEG); a flat photo is kept whole, at most [MAX_FLAT_WIDTH] wide.
 * The ride view then draws them like flat photos (and zooms in on them as usual).
 */
object OfflinePhotos {
    const val FOV_DEG = 110.0
    private const val ASPECT = 1.5
    private const val MAX_FLAT_WIDTH = 1280
    private const val JPEG_QUALITY = 82

    /** Typical size of one kept photo, for estimates before saving. */
    const val TYPICAL_BYTES = 55_000L

    fun decode(bytes: ByteArray): Bitmap? =
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })

    /** JPEG bytes of the view of [photo] (decoded as [bitmap]) towards [headingDeg]. */
    fun forwardView(bitmap: Bitmap, photo: StreetImage, headingDeg: Double): ByteArray {
        val view: Bitmap = when {
            PanoramaCrop.isPanorama(photo, bitmap.width, bitmap.height) -> {
                val strips = PanoramaCrop.forPanorama(
                    bitmap.width, bitmap.height, headingDeg, photo.azimuthDeg ?: headingDeg, FOV_DEG, ASPECT,
                )
                val w = strips.sumOf { it.srcWidth }
                val h = strips.first().srcHeight
                Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565).also { out ->
                    val canvas = Canvas(out)
                    var x = 0
                    for (s in strips) {
                        canvas.drawBitmap(
                            bitmap,
                            Rect(s.srcLeft, s.srcTop, s.srcLeft + s.srcWidth, s.srcTop + s.srcHeight),
                            Rect(x, 0, x + s.srcWidth, h),
                            null,
                        )
                        x += s.srcWidth
                    }
                }
            }
            bitmap.width > MAX_FLAT_WIDTH ->
                Bitmap.createScaledBitmap(bitmap, MAX_FLAT_WIDTH, (bitmap.height.toLong() * MAX_FLAT_WIDTH / bitmap.width).toInt(), true)
            else -> bitmap
        }
        val out = ByteArrayOutputStream()
        view.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        if (view !== bitmap) view.recycle()
        return out.toByteArray()
    }
}
