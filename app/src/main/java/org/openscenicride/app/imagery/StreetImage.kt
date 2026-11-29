// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

/** One street-level photo, whatever service it comes from. */
data class StreetImage(
    val id: String,
    val lat: Double,
    val lon: Double,
    /** Direction the camera looked, degrees clockwise from north; null when unknown. */
    val azimuthDeg: Double?,
    /** 360° panorama: can be turned to face any direction. */
    val isPanorama: Boolean,
    /** Capture time as ISO 8601 text, as the service gave it. */
    val capturedAt: String?,
    /** The sequence (drive or walk) the photo belongs to. */
    val sequenceId: String?,
    val thumbUrl: String?,
    val sdUrl: String?,
    val hdUrl: String?,
    val license: String?,
    val producer: String?,
    /** The server that hosts the photo (Panoramax is federated). */
    val host: String?,
    /** Name of the provider that found it, for attribution. */
    val source: String,
    /** Position within its sequence, when the service says. */
    val rank: Int? = null,
)

/** A box in WGS 84 degrees. */
data class GeoBox(val west: Double, val south: Double, val east: Double, val north: Double)

/**
 * A source of street-level photos. Kept small so more sources (Mapillary, a local folder, …)
 * can be added later without touching the rest of the app.
 */
/**
 * Addresses to try for a photo, best first: the normal size; for KartaView, whose storage
 * fails for parts of its collection, also the website's redirect and the large thumbnail;
 * then the thumbnail.
 */
fun StreetImage.photoUrls(): List<String> = buildList {
    sdUrl?.let { add(it) }
    if (source == KartaViewProvider.NAME) sdUrl?.let { addAll(KartaViewProvider.alternatives(it)) }
    thumbUrl?.let { add(it) }
}.distinct()

interface ImageryProvider {
    val name: String

    /** Photos inside [box], at most [limit]. Blocking network call: run it off the main thread. */
    fun search(box: GeoBox, limit: Int): List<StreetImage>

    /** The photos of one sequence (ids as this provider gives them), only inside [box] when given. */
    fun sequence(sequenceId: String, limit: Int, box: GeoBox? = null): List<StreetImage>
}
