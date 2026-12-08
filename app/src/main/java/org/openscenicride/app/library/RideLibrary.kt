// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.library

import org.openscenicride.app.imagery.PhotoCoverage
import org.openscenicride.app.imagery.StreetImage
import org.openscenicride.app.ride.Run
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
        /** Photos kept on the phone for riding without a connection (see [saveOfflinePhoto]). */
        val offlineCount: Int = 0,
        val offlineBytes: Long = 0,
        /** Finished rides of this route (all worlds), and the best moving time on Earth. */
        val runCount: Int = 0,
        val bestSeconds: Double? = null,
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

    /** Where the terrain of a ride in the library is kept (so its landscape works offline), or null. */
    fun terrainFile(id: String): File? = File(root, id).takeIf { contains(id) }?.let { File(it, "terrain.bin") }

    /** Where the OpenStreetMap features of a ride's landscape are kept (forests, roads, buildings…), or null. */
    fun mapFile(id: String): File? = File(root, id).takeIf { contains(id) }?.let { File(it, "map.bin") }

    // --------------------------------------------------------------------------------- runs
    //
    // Finished rides of a route, for personal bests and ghosts: `<id>/runs/<start time>.json`.
    // The most recent [MAX_RUNS] are kept, and always the best of each world.

    fun saveRun(id: String, run: Run) {
        val dir = File(File(root, id), RUNS_DIR)
        if (!File(root, id).isDirectory) return
        dir.mkdirs()
        File(dir, "${run.startedAt}.json").writeText(Run.toJson(run))
        val all = runs(id)
        val keep = (all.sortedByDescending { it.startedAt }.take(MAX_RUNS) +
            all.filter { it.finished }.groupBy { it.world }.values.mapNotNull { r -> r.minByOrNull { it.movingSeconds } })
            .map { it.startedAt }.toSet()
        dir.listFiles()?.forEach { f -> if (f.nameWithoutExtension.toLongOrNull() !in keep) f.delete() }
    }

    fun runs(id: String): List<Run> =
        File(File(root, id), RUNS_DIR).listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { runCatching { Run.fromJson(it.readText()) }.getOrNull() }

    /** The fastest finished run in [world], the ghost to race. */
    fun bestRun(id: String, world: String): Run? =
        runs(id).filter { it.finished && it.world == world }.minByOrNull { it.movingSeconds }

    // ----------------------------------------------------------------------- offline photos
    //
    // For riding a favourite without a connection, the forward view of each photo along it is
    // kept as a small JPEG in `<id>/offline/<photo id>.jpg`; `<id>/offline.json` lists them with
    // the direction each was cut for. Written after all files, so a half-finished save shows as
    // none.

    fun saveOfflinePhoto(id: String, photoId: String, jpeg: ByteArray) {
        val dir = File(File(root, id), OFFLINE_DIR).apply { mkdirs() }
        File(dir, safeName(photoId) + ".jpg").writeBytes(jpeg)
    }

    /** Records which offline photos are complete, with the direction (degrees) each faces. */
    fun saveOfflineIndex(id: String, headings: Map<String, Double>) {
        val dir = File(root, id)
        if (!dir.isDirectory) return
        val tmp = File(dir, "$OFFLINE_INDEX.tmp")
        tmp.writeText(Json.write(mapOf("version" to 1, "photos" to headings)))
        tmp.renameTo(File(dir, OFFLINE_INDEX))
    }

    /**
     * The ride's photos as kept offline: only those with a stored forward view, each pointing to
     * its file and marked as a flat photo facing the stored direction. Null when there are none.
     */
    fun offlinePhotos(id: String, photos: List<StreetImage>): List<StreetImage>? {
        val headings = offlineIndex(id) ?: return null
        val dir = File(File(root, id), OFFLINE_DIR)
        val out = photos.mapNotNull { p ->
            val heading = headings[p.id] ?: return@mapNotNull null
            val file = File(dir, safeName(p.id) + ".jpg").takeIf { it.isFile } ?: return@mapNotNull null
            val url = file.toURI().toString()
            p.copy(sdUrl = url, thumbUrl = url, hdUrl = null, isPanorama = false, azimuthDeg = heading)
        }
        return out.takeIf { it.isNotEmpty() }
    }

    fun deleteOffline(id: String) {
        val dir = File(root, id)
        File(dir, OFFLINE_INDEX).delete()
        File(dir, OFFLINE_DIR).deleteRecursively()
    }

    private fun offlineIndex(id: String): Map<String, Double>? {
        val file = File(File(root, id), OFFLINE_INDEX).takeIf { it.isFile } ?: return null
        @Suppress("UNCHECKED_CAST")
        val m = runCatching { Json.parse(file.readText()) as? Map<String, Any?> }.getOrNull() ?: return null
        @Suppress("UNCHECKED_CAST")
        val photos = m["photos"] as? Map<String, Any?> ?: return null
        return photos.mapNotNull { (k, v) -> (v as? Number)?.toDouble()?.let { k to it } }.toMap()
    }

    private fun safeName(photoId: String) = photoId.replace(Regex("[^A-Za-z0-9._-]"), "_")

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
        val offlineDir = File(dir, OFFLINE_DIR)
        return Entry(
            id = dir.name,
            details = details,
            createdAt = m.num("createdAt")?.toLong() ?: 0L,
            lastUsedAt = m.num("lastUsedAt")?.toLong() ?: 0L,
            favorite = m["favorite"] == true,
            photoCount = m.num("photoCount")?.toInt() ?: 0,
            sizeBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() },
            offlineCount = offlineIndex(dir.name)?.size ?: 0,
            runCount = runs(dir.name).count { it.finished },
            bestSeconds = bestRun(dir.name, "EARTH")?.movingSeconds,
            offlineBytes = if (offlineDir.isDirectory) offlineDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0,
        )
    }

    companion object {
        const val DEFAULT_MAX_HISTORY = 30
        const val SOURCE_FILE = "file"
        const val SOURCE_PANORAMAX = "panoramax"
        const val SOURCE_KARTAVIEW = "kartaview"
        const val SOURCE_CLIMB = "climb"
        const val SOURCE_PLANNED = "planned"
        private const val ROUTE_FILE = "route.gpx"
        private const val PHOTOS_FILE = "photos.json"
        private const val INFO_FILE = "ride.json"
        private const val OFFLINE_DIR = "offline"
        private const val RUNS_DIR = "runs"
        private const val MAX_RUNS = 20
        private const val OFFLINE_INDEX = "offline.json"

        /** Identifies a GPX file by checksum and size; the same as the route key used elsewhere. */
        fun keyOf(bytes: ByteArray): String = CRC32().apply { update(bytes) }.value.toString(16) + "-" + bytes.size
    }
}
