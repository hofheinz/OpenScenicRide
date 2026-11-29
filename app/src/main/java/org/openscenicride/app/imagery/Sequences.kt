// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import org.openscenicride.app.route.Route
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.math.ceil
import kotlin.math.cos

/**
 * Photo sequences: the photos of one drive, ride or walk, taken one after another. Riding along
 * a sequence means photos all the way, from one camera, in one light: the "photo-first" way to
 * get a route, for places where planned routes find too few photos.
 */
object Sequences {

    private const val M_PER_DEG = 111_195.0

    /** Gaps longer than this split a sequence (tunnel, camera paused, GPS jump). */
    const val MAX_GAP_M = 300.0

    /**
     * For estimates from a sparse sample: consecutive sampled photos are often hundreds of metres
     * apart along the road, so gaps up to this still count (as straight lines, a lower bound).
     */
    const val SAMPLE_MAX_GAP_M = 2000.0

    data class Summary(
        val id: String,
        /** Photos of this sequence seen while searching the area (a sample, not all of them). */
        val photosSeen: Int,
        /** Length of the stretch seen, following the photos in order; a lower bound. */
        val lengthSeenM: Double,
        /**
         * Estimated length of the sequence near the place: the sampled photos in order, joined
         * by straight lines across gaps up to [SAMPLE_MAX_GAP_M]. Still on the low side.
         */
        val estimatedLengthM: Double,
        val panoramaShare: Double,
        val firstDate: String?,
        val host: String?,
        val startLat: Double,
        val startLon: Double,
        /** Distance from the searched place to the nearest photo of the sequence. */
        val distanceFromCentreM: Double,
        /** Typical speed while the photos were taken (median between sampled photos); null if unknown. */
        val typicalSpeedKmh: Double? = null,
        /** Hours between the first and the last sampled photo; null if the photos have no times. */
        val timeSpanHours: Double? = null,
        /** The photo service it comes from (Panoramax, KartaView). */
        val source: String = PanoramaxProvider.NAME,
        /** Where its sampled photos lie. */
        val extent: GeoBox? = null,
    ) {
        val travel: Travel get() = Travel.of(typicalSpeedKmh)

        /**
         * Photos taken on different days are not one ride but a collection: mapping apps such as
         * MapComplete file all of a user's point photos into one long-running "sequence".
         */
        val scattered: Boolean get() = (timeSpanHours ?: 0.0) > MAX_RIDE_SPAN_HOURS
    }

    /** A ride is photographed in one go; a "sequence" spanning longer is a photo collection. */
    const val MAX_RIDE_SPAN_HOURS = 24.0

    /** Below this, the stretch near the place is no ride (scattered photos, a parking lot …). */
    const val MIN_RIDE_M = 300.0

    /**
     * How a sequence was captured, judged by speed: a hint at the kind of road. Motorway drives
     * are fast; walks and bike rides keep to small roads and paths.
     */
    enum class Travel(val label: String) {
        FOOT("on foot"),
        BIKE("by bike"),
        ROAD("by car"),
        FAST_ROAD("fast road"),
        UNKNOWN("speed unknown");

        companion object {
            const val FOOT_MAX_KMH = 8.0
            const val BIKE_MAX_KMH = 30.0
            const val ROAD_MAX_KMH = 85.0

            fun of(kmh: Double?): Travel = when {
                kmh == null -> UNKNOWN
                kmh < FOOT_MAX_KMH -> FOOT
                kmh < BIKE_MAX_KMH -> BIKE
                kmh < ROAD_MAX_KMH -> ROAD
                else -> FAST_ROAD
            }
        }
    }

    /** The road-type filters offered in the search. */
    enum class RoadFilter(val label: String) {
        ALL("All"),
        NO_FAST_ROADS("No fast roads"),
        BIKE_AND_FOOT("Bike & foot");

        fun accepts(travel: Travel): Boolean = when (this) {
            ALL -> true
            NO_FAST_ROADS -> travel != Travel.FAST_ROAD
            BIKE_AND_FOOT -> travel == Travel.FOOT || travel == Travel.BIKE
        }
    }

    /** A square of [radiusM] around a place, cut into cells of about [cellM], for sampling searches. */
    fun discoveryBoxes(lat: Double, lon: Double, radiusM: Double = 6000.0, cellM: Double = 1500.0): List<GeoBox> {
        val n = ceil(2 * radiusM / cellM).toInt().coerceAtLeast(1)
        val dLat = 2 * radiusM / M_PER_DEG / n
        val dLon = 2 * radiusM / (M_PER_DEG * cos(Math.toRadians(lat))) / n
        val south0 = lat - radiusM / M_PER_DEG
        val west0 = lon - radiusM / (M_PER_DEG * cos(Math.toRadians(lat)))
        return (0 until n).flatMap { row ->
            (0 until n).map { col ->
                GeoBox(west0 + col * dLon, south0 + row * dLat, west0 + (col + 1) * dLon, south0 + (row + 1) * dLat)
            }
        }
    }

    /** Groups photos by sequence and summarises each; longest first. */
    fun summarise(
        images: Collection<StreetImage>,
        centreLat: Double,
        centreLon: Double,
        /** Gaps up to this count in the estimate; should grow with the sampling cells. */
        sampleMaxGapM: Double = SAMPLE_MAX_GAP_M,
    ): List<Summary> =
        images.distinctBy { it.id }
            .filter { it.sequenceId != null }
            .groupBy { it.sequenceId!! }
            .map { (id, photos) ->
                val ordered = order(photos)
                val dates = photos.mapNotNull { it.capturedAt?.take(10) }.sorted()
                Summary(
                    id = id,
                    photosSeen = photos.size,
                    lengthSeenM = pathLength(ordered),
                    estimatedLengthM = pathLength(ordered, sampleMaxGapM),
                    panoramaShare = photos.count { it.isPanorama }.toDouble() / photos.size,
                    firstDate = dates.firstOrNull(),
                    host = photos.firstNotNullOfOrNull { it.host },
                    startLat = ordered.first().lat,
                    startLon = ordered.first().lon,
                    distanceFromCentreM = photos.minOf { distanceM(centreLat, centreLon, it.lat, it.lon) },
                    typicalSpeedKmh = typicalSpeedKmh(ordered),
                    timeSpanHours = timeSpanHours(photos),
                    source = photos.first().source,
                    extent = GeoBox(photos.minOf { it.lon }, photos.minOf { it.lat }, photos.maxOf { it.lon }, photos.maxOf { it.lat }),
                )
            }
            .sortedByDescending { it.estimatedLengthM }

    /**
     * Puts photos in the order they were taken: by rank in the sequence when the service gives
     * it, otherwise by capture time, with photos of the same second chained by nearest distance.
     */
    fun order(photos: List<StreetImage>): List<StreetImage> {
        if (photos.size < 2) return photos
        if (photos.all { it.rank != null }) return photos.sortedBy { it.rank }
        val time = photos.associate { it.id to (epochMillis(it.capturedAt) ?: Long.MAX_VALUE) }
        val byTime = photos.sortedWith(compareBy<StreetImage> { time[it.id] }.thenBy { it.id })
        val out = ArrayList<StreetImage>(byTime.size)
        var i = 0
        while (i < byTime.size) {
            val t = time[byTime[i].id]
            var j = i
            while (j < byTime.size && time[byTime[j].id] == t) j++
            val group = byTime.subList(i, j).toMutableList()
            while (group.isNotEmpty()) {
                val last = out.lastOrNull()
                val next = if (last == null) {
                    group.first()
                } else {
                    group.minBy { distanceM(last.lat, last.lon, it.lat, it.lon) }
                }
                out.add(next)
                group.remove(next)
            }
            i = j
        }
        return out
    }

    /** The longest stretch of ordered photos without a gap over [MAX_GAP_M]. */
    fun longestRun(ordered: List<StreetImage>): List<StreetImage> {
        if (ordered.isEmpty()) return emptyList()
        var bestStart = 0
        var bestEnd = 1
        var bestLength = -1.0
        var start = 0
        var length = 0.0
        for (k in 1..ordered.size) {
            val gap = if (k < ordered.size) distanceM(ordered[k - 1].lat, ordered[k - 1].lon, ordered[k].lat, ordered[k].lon) else Double.MAX_VALUE
            if (gap > MAX_GAP_M) {
                if (length > bestLength) {
                    bestLength = length
                    bestStart = start
                    bestEnd = k
                }
                start = k
                length = 0.0
            } else {
                length += gap
            }
        }
        return ordered.subList(bestStart, bestEnd)
    }

    /**
     * The path to ride along ordered photos: the longest stretch without a gap over [MAX_GAP_M],
     * thinned to points at least [spacingM] apart (GPS jitter between close photos is dropped).
     */
    fun ridePath(ordered: List<StreetImage>, spacingM: Double = 15.0): List<Pair<Double, Double>> {
        val run = longestRun(ordered)
        if (run.isEmpty()) return emptyList()
        val path = ArrayList<Pair<Double, Double>>()
        for (p in run) {
            val last = path.lastOrNull()
            if (last == null || distanceM(last.first, last.second, p.lat, p.lon) >= spacingM) path.add(p.lat to p.lon)
        }
        val end = run.last()
        val last = path.last()
        if (distanceM(last.first, last.second, end.lat, end.lon) > 1.0) path.add(end.lat to end.lon)
        return path
    }

    /** One step of a slideshow along a run of photos. */
    data class Frame(val photoIndex: Int, val distanceM: Double, val headingDeg: Double)

    /**
     * Slideshow frames along [run]: a photo every [spacingM] metres or so, each with the direction
     * of travel there (measured over [headingBaseM] ahead, so GPS jitter does not swing it).
     */
    fun frames(run: List<StreetImage>, spacingM: Double = 25.0, headingBaseM: Double = 20.0): List<Frame> {
        if (run.isEmpty()) return emptyList()
        val cumulative = DoubleArray(run.size)
        for (k in 1 until run.size) cumulative[k] = cumulative[k - 1] + distanceM(run[k - 1].lat, run[k - 1].lon, run[k].lat, run[k].lon)
        val frames = ArrayList<Frame>()
        var nextAt = 0.0
        for (k in run.indices) {
            if (cumulative[k] + 1e-9 < nextAt && k != run.lastIndex) continue
            // Look ahead for the heading; near the end, look back instead.
            var j = k
            while (j < run.lastIndex && cumulative[j] - cumulative[k] < headingBaseM) j++
            val heading = if (j > k) {
                Route.bearing(run[k].lat, run[k].lon, run[j].lat, run[j].lon)
            } else {
                var b = k
                while (b > 0 && cumulative[k] - cumulative[b] < headingBaseM) b--
                if (b < k) Route.bearing(run[b].lat, run[b].lon, run[k].lat, run[k].lon) else run[k].azimuthDeg ?: 0.0
            }
            if (frames.isEmpty() || cumulative[k] - frames.last().distanceM >= spacingM * 0.5) {
                frames.add(Frame(k, cumulative[k], heading))
            }
            nextAt = cumulative[k] + spacingM
        }
        return frames
    }

    /**
     * Median speed while the photos were taken. Measured over stretches of at least 50 m or
     * 60 s (photos a few metres apart are too close for GPS and one-second timestamps), as
     * straight-line distance over time, keeping stretches of 1 s to 15 min and up to 3 km.
     * Null when fewer than 3 stretches qualify (for example when photos have no capture times).
     */
    fun typicalSpeedKmh(ordered: List<StreetImage>): Double? {
        val speeds = ArrayList<Double>()
        var anchor: Pair<StreetImage, Long>? = null
        for (p in ordered) {
            val t = epochMillis(p.capturedAt) ?: continue
            val a = anchor
            if (a == null) {
                anchor = p to t
                continue
            }
            val dt = (t - a.second) / 1000.0
            val d = distanceM(a.first.lat, a.first.lon, p.lat, p.lon)
            if (d >= 50.0 || dt >= 60.0) {
                if (dt in 1.0..900.0 && d <= 3000.0) speeds.add(d / dt * 3.6)
                anchor = p to t
            }
        }
        if (speeds.size < 3) return null
        speeds.sort()
        return speeds[speeds.size / 2]
    }

    /** Hours between the earliest and the latest capture time; null without usable times. */
    fun timeSpanHours(photos: List<StreetImage>): Double? {
        val times = photos.mapNotNull { epochMillis(it.capturedAt) }
        if (times.size < 2) return null
        return (times.max() - times.min()) / 3_600_000.0
    }

    /**
     * Photo frames along a route: every [spacingM] metres, the nearest photo within
     * [PhotoCoverage.MATCH_RADIUS_M], preferring one that looks the way the route goes, with the
     * route's direction there (measured over ±15 m, so GPS jitter does not swing the view).
     * Stretches without photos get no frames. With [skipRepeats], a photo nearest at several
     * points in a row gets one frame (slideshows); without, every point gets one (the ride view,
     * which needs to know where the photos end).
     */
    fun framesAlongRoute(
        route: Route,
        photos: List<StreetImage>,
        spacingM: Double = 30.0,
        skipRepeats: Boolean = true,
    ): List<Frame> {
        if (photos.isEmpty()) return emptyList()
        // Grid of ~20 m cells, so each point only looks at photos in its neighbourhood.
        val midLat = route.at(route.lengthM / 2).lat
        val cellLat = PhotoCoverage.MATCH_RADIUS_M / M_PER_DEG
        val cellLon = PhotoCoverage.MATCH_RADIUS_M / (M_PER_DEG * cos(Math.toRadians(midLat)))
        fun key(ix: Long, iy: Long) = (ix shl 32) xor (iy and 0xffffffffL)
        val grid = HashMap<Long, MutableList<Int>>()
        photos.forEachIndexed { i, img ->
            grid.getOrPut(key(kotlin.math.floor(img.lon / cellLon).toLong(), kotlin.math.floor(img.lat / cellLat).toLong())) { ArrayList() }.add(i)
        }
        val frames = ArrayList<Frame>()
        var d = 0.0
        while (d <= route.lengthM) {
            val p = route.at(d)
            val behind = route.at(d - HEADING_BASE_M)
            val ahead = route.at(d + HEADING_BASE_M)
            val heading = Route.bearing(behind.lat, behind.lon, ahead.lat, ahead.lon)
            val ix = kotlin.math.floor(p.lon / cellLon).toLong()
            val iy = kotlin.math.floor(p.lat / cellLat).toLong()
            var best = -1
            var bestScore = Double.MAX_VALUE
            for (dx in -1L..1L) {
                for (dy in -1L..1L) {
                    for (i in grid[key(ix + dx, iy + dy)] ?: continue) {
                        val img = photos[i]
                        val dist = distanceM(p.lat, p.lon, img.lat, img.lon)
                        if (dist > PhotoCoverage.MATCH_RADIUS_M) continue
                        // Photos looking the wrong way count as if they were 30 m further away.
                        val score = dist + if (PhotoCoverage.facesForward(img, heading)) 0.0 else 30.0
                        if (score < bestScore) {
                            bestScore = score
                            best = i
                        }
                    }
                }
            }
            if (best >= 0 && !(skipRepeats && frames.lastOrNull()?.photoIndex == best)) frames.add(Frame(best, d, heading))
            d += spacingM
        }
        return frames
    }

    private const val HEADING_BASE_M = 15.0

    /** Length along ordered photos, not counting gaps over [maxGapM]. */
    fun pathLength(ordered: List<StreetImage>, maxGapM: Double = MAX_GAP_M): Double {
        var total = 0.0
        for (k in 1 until ordered.size) {
            val d = distanceM(ordered[k - 1].lat, ordered[k - 1].lon, ordered[k].lat, ordered[k].lon)
            if (d <= maxGapM) total += d
        }
        return total
    }

    private fun epochMillis(iso: String?): Long? {
        if (iso == null) return null
        return runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }

    private fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        Route.distance(lat1, lon1, lat2, lon2)
}
