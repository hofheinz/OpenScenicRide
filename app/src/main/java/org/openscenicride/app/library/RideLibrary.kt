// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.library

import org.openscenicride.app.imagery.PhotoCoverage
import org.openscenicride.app.imagery.StreetImage
import org.openscenicride.app.util.Json
import org.openscenicride.app.util.num
import org.openscenicride.app.util.str
import java.io.File
import java.util.zip.CRC32

/**
 * Rides kept on the phone: every route opened or built goes into the history automatically;
 * the rider can mark favourites. One folder per ride under [root]:
 * `route.gpx`, `photos.json` (the photo list, as cached for coverage), `ride.json` (details).
 * A ride needs some kilobytes to a few megabytes (the photo list), not the photos themselves.
 *
 * History is pruned automatically to the [maxHistory] most recently used rides that are not
 * favourites; favourites are only ever removed by hand. Not thread-safe: call from one thread
 * (the app uses the IO dispatcher, one operation at a time).
 */
class RideLibrary(private val root: File, private val maxHistory: Int = DEFAULT_MAX_HISTORY) {

    /** How the ride came about, and what is worth showing in a list. */
    data class Details(
        val name: String,
        val source: String,
        val lengthM: Double,
        val ascentM: Double,
        val sequenceId: String? = null,
        val place: String? = null,
        val capturedOn: String? = null,
        val travel: String? = null,
        val typicalSpeedKmh: Double? = null,
        val panoramaShare: Double? = null,
    )

    data class Entry(
        val id: String,
        val details: Details,
        val createdAt: Long,
        val lastUsedAt: Long,
        val favorite: Boolean,
        val photoCount: Int,
        val sizeBytes: Long,
    )

    /** All rides, most recently used first. */
    fun list(): List<Entry> =
        (root.listFiles() ?: emptyArray())
            .filter { it.isDirectory }
            .mapNotNull { read(it) }
            .sortedByDescending { it.lastUsedAt }

    /** Adds the ride (or, if the same GPX is already there, refreshes it) and prunes the history. */
    fun record(gpx: ByteArray, photos: List<StreetImage>?, details: Details, now: Long): Entry {
        val id = keyOf(gpx)
        val dir = File(root, id).apply { mkdirs() }
        val old = read(dir)
        File(dir, ROUTE_FILE).writeBytes(gpx)
        if (photos != null) File(dir, PHOTOS_FILE).writeText(PhotoCoverage.toJson(id, photos))
        val photoCount = photos?.size ?: old?.photoCount ?: 0
        writeInfo(dir, details, createdAt = old?.createdAt ?: now, lastUsedAt = now, favorite = old?.favorite ?: false, photoCount)
        prune()
        return read(dir) ?: error("The ride could not be saved")
    }

    fun touch(id: String, now: Long) = update(id) { it.copy(lastUsedAt = now) }

    fun setFavorite(id: String, favorite: Boolean) = update(id) { it.copy(favorite = favorite) }

    fun delete(id: String) {
        File(root, id).takeIf { it.isDirectory && it.parentFile == root }?.deleteRecursively()
    }

    /** Removes every ride that is not a favourite. */
    fun clearHistory() {
        list().filter { !it.favorite }.forEach { delete(it.id) }
    }

    fun gpx(id: String): ByteArray? = File(File(root, id), ROUTE_FILE).takeIf { it.isFile }?.readBytes()

    fun photos(id: String): List<StreetImage>? =
        File(File(root, id), PHOTOS_FILE).takeIf { it.isFile }?.let { PhotoCoverage.fromJson(it.readText(), id) }

    /** Stores the photo list found later for a ride (for example by the coverage check). */
    fun savePhotos(id: String, photos: List<StreetImage>) {
        val dir = File(root, id)
        if (!dir.isDirectory) return
        File(dir, PHOTOS_FILE).writeText(PhotoCoverage.toJson(id, photos))
        update(id) { it.copy(photoCount = photos.size) }
    }

    fun contains(id: String): Boolean = File(File(root, id), INFO_FILE).isFile

    private fun prune() {
        list().filter { !it.favorite }.drop(maxHistory).forEach { delete(it.id) }
    }

    private fun update(id: String, change: (Entry) -> Entry) {
        val dir = File(root, id)
        val old = read(dir) ?: return
        val new = change(old)
        writeInfo(dir, new.details, new.createdAt, new.lastUsedAt, new.favorite, new.photoCount)
    }

    private fun writeInfo(dir: File, d: Details, createdAt: Long, lastUsedAt: Long, favorite: Boolean, photoCount: Int) {
        val info = mapOf(
            "version" to 1,
            "name" to d.name, "source" to d.source, "lengthM" to d.lengthM, "ascentM" to d.ascentM,
            "sequenceId" to d.sequenceId, "place" to d.place, "capturedOn" to d.capturedOn,
            "travel" to d.travel, "typicalSpeedKmh" to d.typicalSpeedKmh, "panoramaShare" to d.panoramaShare,
            "createdAt" to createdAt, "lastUsedAt" to lastUsedAt, "favorite" to favorite, "photoCount" to photoCount,
        )
        // Write to a temporary file first, so a crash never leaves half a file behind.
        val tmp = File(dir, "$INFO_FILE.tmp")
        tmp.writeText(Json.write(info))
        tmp.renameTo(File(dir, INFO_FILE))
    }

    private fun read(dir: File): Entry? {
        val file = File(dir, INFO_FILE)
        if (!file.isFile || !File(dir, ROUTE_FILE).isFile) return null
        @Suppress("UNCHECKED_CAST")
        val m = runCatching { Json.parse(file.readText()) as? Map<String, Any?> }.getOrNull() ?: return null
        val details = Details(
            name = m.str("name") ?: "Ride",
            source = m.str("source") ?: "file",
            lengthM = m.num("lengthM") ?: 0.0,
            ascentM = m.num("ascentM") ?: 0.0,
            sequenceId = m.str("sequenceId"),
            place = m.str("place"),
            capturedOn = m.str("capturedOn"),
            travel = m.str("travel"),
            typicalSpeedKmh = m.num("typicalSpeedKmh"),
            panoramaShare = m.num("panoramaShare"),
        )
        return Entry(
            id = dir.name,
            details = details,
            createdAt = m.num("createdAt")?.toLong() ?: 0L,
            lastUsedAt = m.num("lastUsedAt")?.toLong() ?: 0L,
            favorite = m["favorite"] == true,
            photoCount = m.num("photoCount")?.toInt() ?: 0,
            sizeBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() },
        )
    }

    companion object {
        const val DEFAULT_MAX_HISTORY = 30
        const val SOURCE_FILE = "file"
        const val SOURCE_PANORAMAX = "panoramax"
        private const val ROUTE_FILE = "route.gpx"
        private const val PHOTOS_FILE = "photos.json"
        private const val INFO_FILE = "ride.json"

        /** Identifies a GPX file by checksum and size; the same as the route key used elsewhere. */
        fun keyOf(bytes: ByteArray): String = CRC32().apply { update(bytes) }.value.toString(16) + "-" + bytes.size
    }
}
