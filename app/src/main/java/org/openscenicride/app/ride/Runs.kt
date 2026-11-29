// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ride

import org.openscenicride.app.util.Json

/**
 * One ride of a route from its start: the route distance reached after each [SAMPLE_S] seconds
 * of moving time (stops do not count). A finished run is a personal-best candidate and can come
 * back as the ghost to race.
 */
data class Run(
    val startedAt: Long,
    val movingSeconds: Double,
    /** Route distance (m) at 0, SAMPLE_S, 2·SAMPLE_S … seconds of moving time. */
    val distances: List<Double>,
    val finished: Boolean,
    val world: String,
    val routeLengthM: Double,
) {
    /** Where this run was after [timeS] seconds of moving time. */
    fun distanceAt(timeS: Double): Double {
        if (distances.isEmpty()) return 0.0
        val x = (timeS / SAMPLE_S).coerceAtLeast(0.0)
        val i = x.toInt()
        if (i >= distances.size - 1) return distances.last()
        val f = x - i
        return distances[i] + (distances[i + 1] - distances[i]) * f
    }

    /** Moving time (s) at which this run first reached [distanceM]; null if it never did. */
    fun timeAt(distanceM: Double): Double? {
        if (distances.isEmpty() || distances.last() < distanceM) return null
        var lo = 0
        var hi = distances.size - 1
        while (lo < hi) { // first index with distance >= distanceM
            val mid = (lo + hi) / 2
            if (distances[mid] >= distanceM) hi = mid else lo = mid + 1
        }
        if (lo == 0) return 0.0
        val d0 = distances[lo - 1]
        val d1 = distances[lo]
        val f = if (d1 > d0) (distanceM - d0) / (d1 - d0) else 1.0
        return (lo - 1 + f) * SAMPLE_S
    }

    companion object {
        const val SAMPLE_S = 2.0

        fun toJson(run: Run): String = Json.write(
            mapOf(
                "version" to 1,
                "startedAt" to run.startedAt,
                "movingSeconds" to run.movingSeconds,
                "finished" to run.finished,
                "world" to run.world,
                "routeLengthM" to run.routeLengthM,
                "sampleSeconds" to SAMPLE_S,
                "distances" to run.distances.map { Math.round(it * 10) / 10.0 },
            ),
        )

        fun fromJson(text: String): Run? {
            @Suppress("UNCHECKED_CAST")
            val m = runCatching { Json.parse(text) as? Map<String, Any?> }.getOrNull() ?: return null
            if ((m["sampleSeconds"] as? Number)?.toDouble() != SAMPLE_S) return null
            return Run(
                startedAt = (m["startedAt"] as? Number)?.toLong() ?: return null,
                movingSeconds = (m["movingSeconds"] as? Number)?.toDouble() ?: return null,
                distances = (m["distances"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() } ?: return null,
                finished = m["finished"] as? Boolean ?: false,
                world = m["world"] as? String ?: "EARTH",
                routeLengthM = (m["routeLengthM"] as? Number)?.toDouble() ?: 0.0,
            )
        }

        /** "42:13" or "1:02:05". */
        fun clock(seconds: Double): String {
            val s = Math.round(seconds).coerceAtLeast(0)
            return if (s >= 3600) String.format("%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
            else String.format("%d:%02d", s / 60, s % 60)
        }

        /** "+0:12" (behind) or "−0:12" (ahead). */
        fun gap(seconds: Double): String = (if (seconds < 0) "−" else "+") + clock(kotlin.math.abs(seconds))
    }
}

/**
 * Records a run while the route is ridden from its start. Moving time only counts while the
 * virtual rider moves; jumping to another spot makes the run unofficial (no best, no ghost).
 */
class RunRecorder(private val routeLengthM: Double, private val world: String, private val startedAt: Long) {
    var movingSeconds = 0.0
        private set
    private val distances = arrayListOf(0.0)
    private var lastDistance = 0.0
    var valid = true
        private set

    fun update(distanceM: Double, dtS: Double, moving: Boolean) {
        lastDistance = distanceM
        if (!moving) return
        movingSeconds += dtS
        while (distances.size * Run.SAMPLE_S <= movingSeconds) distances.add(distanceM)
    }

    fun invalidate() {
        valid = false
    }

    fun finish(): Run {
        if (distances.last() < lastDistance) distances.add(lastDistance)
        return Run(startedAt, movingSeconds, distances.toList(), lastDistance >= routeLengthM - 0.5, world, routeLengthM)
    }
}
