package org.opensource.turnback.domain

import kotlin.math.sqrt

/**
 * Distance still to cover on the return leg of an out-and-back route.
 *
 * Built from the outbound track (start up to the turnaround point). The current position is
 * projected onto the nearest outbound segment; the remaining distance is the outbound length
 * from the start to that projection plus the sideways gap. It reaches zero at the start line.
 */
class ReturnPath private constructor(
    private val lats: DoubleArray,
    private val lngs: DoubleArray,
    private val cumulativeMeters: DoubleArray,
) {
    /** Outbound length in metres from the start to the turnaround. */
    val outboundMeters: Double get() = if (cumulativeMeters.isEmpty()) 0.0 else cumulativeMeters.last()

    fun remainingMeters(lat: Double, lng: Double): Double {
        if (lats.isEmpty()) return 0.0
        if (lats.size == 1) return Geo.distanceMeters(lat, lng, lats[0], lngs[0])

        var bestGap = Double.MAX_VALUE
        var bestAlong = 0.0
        for (i in 1 until lats.size) {
            val proj = LocalProjection(lats[i - 1])
            val (bx, by) = proj.toMeters(lats[i - 1], lngs[i - 1], lats[i], lngs[i])
            val (px, py) = proj.toMeters(lats[i - 1], lngs[i - 1], lat, lng)
            val lenSq = bx * bx + by * by
            val t = if (lenSq == 0.0) 0.0 else ((px * bx + py * by) / lenSq).coerceIn(0.0, 1.0)
            val dx = px - t * bx
            val dy = py - t * by
            val gap = sqrt(dx * dx + dy * dy)
            if (gap < bestGap) {
                bestGap = gap
                bestAlong = cumulativeMeters[i - 1] + t * (cumulativeMeters[i] - cumulativeMeters[i - 1])
            }
        }
        return bestAlong + bestGap
    }

    companion object {
        /** Uses `track[0..turnIndex]` (lat/lng pairs) as the outbound leg. */
        fun fromTrack(track: List<Pair<Double, Double>>, turnIndex: Int): ReturnPath {
            if (track.isEmpty()) return ReturnPath(DoubleArray(0), DoubleArray(0), DoubleArray(0))
            val end = turnIndex.coerceIn(0, track.size - 1)
            val outbound = track.subList(0, end + 1)
            val lats = DoubleArray(outbound.size) { outbound[it].first }
            val lngs = DoubleArray(outbound.size) { outbound[it].second }
            val cumulative = DoubleArray(outbound.size)
            for (i in 1 until outbound.size) {
                cumulative[i] = cumulative[i - 1] + Geo.distanceMeters(lats[i - 1], lngs[i - 1], lats[i], lngs[i])
            }
            return ReturnPath(lats, lngs, cumulative)
        }
    }
}
