// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

/**
 * Photos for the ride view: a frame every [SPACING_M] along the route, each naming the photo to
 * show there and the direction of travel (see [Sequences.framesAlongRoute]).
 */
class RideFrames(val routeKey: String, val photos: List<StreetImage>, val frames: List<Sequences.Frame>) {

    private val indexById: Map<String, Int> by lazy { photos.withIndex().associate { (i, p) -> p.id to i } }

    fun indexOf(photo: StreetImage): Int = indexById[photo.id] ?: -1

    /**
     * The frame to show at [distanceM], or null where the route has no photo nearby (the ride
     * view then shows the map).
     */
    fun at(distanceM: Double): Sequences.Frame? {
        if (frames.isEmpty()) return null
        if (frames[0].distanceM > distanceM + SPACING_M / 2) return null
        var lo = 0
        var hi = frames.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (frames[mid].distanceM <= distanceM + SPACING_M / 2) lo = mid else hi = mid - 1
        }
        val f = frames[lo]
        return if (distanceM - f.distanceM > GAP_M) null else f
    }

    /**
     * How far the rider has come along the stretch where [photoIndex] is the photo to show
     * (0 at its first frame, 1 where the next photo takes over), for the forward zoom. 1 for a
     * photo already passed, 0 for one not reached yet.
     */
    fun stretchFraction(photoIndex: Int, distanceM: Double): Float {
        if (frames.isEmpty()) return 1f
        var lo = 0
        var hi = frames.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (frames[mid].distanceM <= distanceM) lo = mid else hi = mid - 1
        }
        // This photo's run of frames, looking a few frames back and ahead of the position.
        val k = (maxOf(0, lo - NEARBY_FRAMES)..minOf(frames.size - 1, lo + NEARBY_FRAMES))
            .minByOrNull { if (frames[it].photoIndex == photoIndex) kotlin.math.abs(it - lo) else Int.MAX_VALUE }
            ?.takeIf { frames[it].photoIndex == photoIndex }
            ?: return if (frames[lo].distanceM > distanceM) 0f else 1f
        var start = k
        while (start > 0 && frames[start - 1].photoIndex == photoIndex) start--
        var end = k
        while (end < frames.size - 1 && frames[end + 1].photoIndex == photoIndex) end++
        val from = frames[start].distanceM
        val to = frames[end].distanceM + SPACING_M
        return ((distanceM - from) / (to - from)).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val SPACING_M = 10.0
        /** Further than this past the last photo frame, the ride view shows the map instead. */
        const val GAP_M = 25.0
        private const val NEARBY_FRAMES = 6
    }
}
