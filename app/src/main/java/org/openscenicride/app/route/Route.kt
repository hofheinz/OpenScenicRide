// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.route

import java.io.ByteArrayInputStream
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A route to ride: the path itself, plus an elevation profile resampled every [STEP_M] metres
 * and smoothed, so that GPS noise and elevation-model spikes do not jerk the resistance around.
 * Everything is looked up by distance from the start, which is what the virtual ride produces.
 */
class Route private constructor(
    val name: String,
    private val lats: DoubleArray,
    private val lons: DoubleArray,
    /** Distance from the start to each point, in metres. */
    private val cumulative: DoubleArray,
    /** False when the file had no elevation at all; the route is then treated as flat. */
    val hasElevation: Boolean,
    /** Smoothed elevation every [STEP_M] metres from the start; the last sample is at the end. */
    private val elevations: DoubleArray,
    /** Grade in percent at the same samples. */
    private val grades: DoubleArray,
) {
    val lengthM: Double get() = cumulative.last()
    val pointCount: Int get() = lats.size
    val totalAscentM: Double
    val minElevationM: Double
    val maxElevationM: Double

    init {
        var ascent = 0.0
        for (i in 1 until elevations.size) ascent += max(0.0, elevations[i] - elevations[i - 1])
        totalAscentM = ascent
        minElevationM = elevations.min()
        maxElevationM = elevations.max()
    }

    data class Position(
        val distanceM: Double,
        val lat: Double,
        val lon: Double,
        val elevationM: Double,
        val gradePercent: Double,
        /** Direction of travel, degrees clockwise from north. */
        val headingDeg: Double,
    )

    /** Where the rider is after [distanceM] metres (clamped to the route). */
    fun at(distanceM: Double): Position {
        val d = distanceM.coerceIn(0.0, lengthM)
        val i = segmentIndex(d)
        val segment = cumulative[i + 1] - cumulative[i]
        val t = if (segment > 0) (d - cumulative[i]) / segment else 0.0
        return Position(
            distanceM = d,
            lat = lats[i] + (lats[i + 1] - lats[i]) * t,
            lon = lons[i] + (lons[i + 1] - lons[i]) * t,
            elevationM = sampleAt(elevations, d),
            gradePercent = sampleAt(grades, d),
            headingDeg = bearing(lats[i], lons[i], lats[i + 1], lons[i + 1]),
        )
    }

    /** The elevation profile as [count] evenly spaced values from start to end, for drawing. */
    fun profile(count: Int): DoubleArray {
        val n = count.coerceIn(2, elevations.size.coerceAtLeast(2))
        return DoubleArray(n) { sampleAt(elevations, lengthM * it / (n - 1)) }
    }

    /**
     * The part of the route from [fromM] to [toM] as GPX-ready points: the exact start and end
     * (interpolated), every original point in between, each with the route's (smoothed)
     * elevation. Used to ride only a section of a route.
     */
    fun slice(fromM: Double, toM: Double): List<GeoPoint> {
        val a = fromM.coerceIn(0.0, lengthM)
        val b = toM.coerceIn(a, lengthM)
        val out = ArrayList<GeoPoint>()
        fun add(d: Double) {
            val p = at(d)
            out.add(GeoPoint(p.lat, p.lon, if (hasElevation) p.elevationM else null))
        }
        add(a)
        for (i in cumulative.indices) {
            if (cumulative[i] > a + 0.5 && cumulative[i] < b - 0.5) add(cumulative[i])
        }
        add(b)
        return out
    }

    /** The route as [count] evenly spaced points (lat, lon), for drawing on a map. */
    fun pathPoints(count: Int = 400): List<Pair<Double, Double>> {
        val n = count.coerceAtLeast(2)
        return List(n) { i -> at(lengthM * i / (n - 1)).let { it.lat to it.lon } }
    }

    /** Largest i with cumulative[i] <= d, kept below the last index so i + 1 exists. */
    private fun segmentIndex(d: Double): Int {
        var lo = 0
        var hi = cumulative.size - 2
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (cumulative[mid] <= d) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun sampleAt(values: DoubleArray, d: Double): Double {
        val f = (d / STEP_M).coerceIn(0.0, (values.size - 1).toDouble())
        val i = floor(f).toInt().coerceAtMost(values.size - 2).coerceAtLeast(0)
        if (values.size == 1) return values[0]
        // The last sample sits at the route's end, which is usually closer than STEP_M.
        val span = min(STEP_M, lengthM - i * STEP_M).takeIf { it > 0 } ?: STEP_M
        val t = ((d - i * STEP_M) / span).coerceIn(0.0, 1.0)
        return values[i] + (values[i + 1] - values[i]) * t
    }

    companion object {
        const val STEP_M = 10.0
        /** Two passes of a ±30 m moving average: a triangular smoothing kernel of ±60 m. */
        private const val SMOOTH_HALF_WINDOW_M = 30.0
        /** Grade is measured across ±20 m of the smoothed profile. */
        private const val GRADE_HALF_SPAN_M = 20.0
        const val MAX_GRADE_PERCENT = 25.0
        private const val MIN_POINT_SPACING_M = 0.5
        const val MIN_LENGTH_M = 100.0
        private const val EARTH_RADIUS_M = 6_371_008.8

        fun fromGpx(bytes: ByteArray, fallbackName: String): Route {
            val parsed = Gpx.parse(ByteArrayInputStream(bytes))
            return fromPoints(parsed.name ?: fallbackName, parsed.points)
        }

        fun fromPoints(name: String, points: List<GeoPoint>): Route {
            // Drop repeated points (paused GPS recordings are full of them).
            val kept = ArrayList<GeoPoint>(points.size)
            for (p in points) {
                val last = kept.lastOrNull()
                if (last == null || distance(last.lat, last.lon, p.lat, p.lon) >= MIN_POINT_SPACING_M) kept.add(p)
            }
            if (kept.size < 2) throw GpxException("The route has fewer than two distinct points")

            val n = kept.size
            val lats = DoubleArray(n) { kept[it].lat }
            val lons = DoubleArray(n) { kept[it].lon }
            val cumulative = DoubleArray(n)
            for (i in 1 until n) cumulative[i] = cumulative[i - 1] + distance(lats[i - 1], lons[i - 1], lats[i], lons[i])
            val length = cumulative.last()
            if (length < MIN_LENGTH_M) {
                throw GpxException("The route is only ${length.toInt()} m long; it needs at least ${MIN_LENGTH_M.toInt()} m")
            }

            val hasElevation = kept.any { it.ele != null }
            val raw = if (hasElevation) fillMissingElevation(kept, cumulative) else DoubleArray(n)

            // Resample every STEP_M metres; the last sample is the end of the route.
            val samples = ceil(length / STEP_M).toInt() + 1
            val sampled = DoubleArray(samples)
            var seg = 0
            for (s in 0 until samples) {
                val d = min(s * STEP_M, length)
                while (seg < n - 2 && cumulative[seg + 1] < d) seg++
                val span = cumulative[seg + 1] - cumulative[seg]
                val t = if (span > 0) ((d - cumulative[seg]) / span).coerceIn(0.0, 1.0) else 0.0
                sampled[s] = raw[seg] + (raw[seg + 1] - raw[seg]) * t
            }

            val halfWindow = (SMOOTH_HALF_WINDOW_M / STEP_M).toInt()
            val smooth = movingAverage(movingAverage(sampled, halfWindow), halfWindow)

            val k = (GRADE_HALF_SPAN_M / STEP_M).toInt().coerceAtLeast(1)
            val grades = DoubleArray(samples) { i ->
                // Near either end, shift the span inwards rather than shortening it, so the
                // first and last metres are not noisier than the rest.
                val a = (i - k).coerceAtMost(samples - 1 - 2 * k).coerceAtLeast(0)
                val b = (i + k).coerceAtLeast(2 * k).coerceAtMost(samples - 1)
                val run = min(b * STEP_M, length) - min(a * STEP_M, length)
                if (run <= 0) 0.0 else ((smooth[b] - smooth[a]) / run * 100.0).coerceIn(-MAX_GRADE_PERCENT, MAX_GRADE_PERCENT)
            }
            return Route(name, lats, lons, cumulative, hasElevation, smooth, grades)
        }

        /** Points without elevation get it by linear interpolation along the route. */
        private fun fillMissingElevation(points: List<GeoPoint>, cumulative: DoubleArray): DoubleArray {
            val n = points.size
            val nextKnown = IntArray(n)
            var next = -1
            for (i in n - 1 downTo 0) {
                if (points[i].ele != null) next = i
                nextKnown[i] = next
            }
            val out = DoubleArray(n)
            var before = -1
            for (i in 0 until n) {
                val e = points[i].ele
                if (e != null) {
                    out[i] = e
                    before = i
                    continue
                }
                val after = nextKnown[i]
                out[i] = when {
                    before < 0 -> points[after].ele!!
                    after < 0 -> out[before]
                    else -> {
                        val span = cumulative[after] - cumulative[before]
                        val t = if (span > 0) (cumulative[i] - cumulative[before]) / span else 0.0
                        out[before] + (points[after].ele!! - out[before]) * t
                    }
                }
            }
            return out
        }

        private fun movingAverage(values: DoubleArray, half: Int): DoubleArray {
            if (half <= 0 || values.size < 3) return values.copyOf()
            val prefix = DoubleArray(values.size + 1)
            for (i in values.indices) prefix[i + 1] = prefix[i] + values[i]
            return DoubleArray(values.size) { i ->
                val a = (i - half).coerceAtLeast(0)
                val b = (i + half).coerceAtMost(values.size - 1)
                (prefix[b + 1] - prefix[a]) / (b - a + 1)
            }
        }

        /** Great-circle distance in metres (haversine). */
        fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dp = p2 - p1
            val dl = Math.toRadians(lon2 - lon1)
            val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
            return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
        }

        /** Initial bearing from point 1 to point 2, degrees clockwise from north (0 to 360). */
        fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dl = Math.toRadians(lon2 - lon1)
            val y = sin(dl) * cos(p2)
            val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
            return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        }
    }
}
