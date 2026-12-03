package org.opensource.turnback.domain

import org.opensource.turnback.data.TrackPoint

/**
 * Post-run track edits. Each operation returns new point lists; the repository saves every
 * result as a new completed session, so the original recording is never modified.
 */
object TrackEditor {

    /** Points from [startIndex] to [endIndex] inclusive (indices clamped to the track). */
    fun crop(points: List<TrackPoint>, startIndex: Int, endIndex: Int): List<TrackPoint> {
        if (points.isEmpty()) return emptyList()
        val from = startIndex.coerceIn(0, points.lastIndex)
        val to = endIndex.coerceIn(from, points.lastIndex)
        return points.subList(from, to + 1).toList()
    }

    /** Chronological merge of two tracks (stable for equal timestamps). */
    fun merge(first: List<TrackPoint>, second: List<TrackPoint>): List<TrackPoint> =
        (first + second).sortedBy { it.timestamp }

    /**
     * Splits a track into [parts] segments of equal moving distance. Consecutive segments share
     * their boundary point so no distance is lost between them. Returns fewer segments when the
     * track is too short to split that many ways.
     */
    fun splitByDistance(points: List<TrackPoint>, parts: Int): List<List<TrackPoint>> {
        require(parts >= 1) { "parts must be at least 1" }
        if (points.size < 2 || parts == 1) return listOf(points)
        val cumulative = Geo.cumulativeDistanceMeters(points)
        val total = cumulative.last()
        if (total <= 0.0) return listOf(points)

        val segments = mutableListOf<List<TrackPoint>>()
        var start = 0
        for (k in 1 until parts) {
            val target = total * k / parts
            var end = start + 1
            while (end < points.lastIndex && cumulative[end] < target) end++
            if (end >= points.lastIndex) break
            segments += points.subList(start, end + 1).toList()
            start = end
        }
        segments += points.subList(start, points.size).toList()
        return segments.filter { it.size >= 2 }
    }

    /** Splits a track into consecutive windows of [chunkMs] measured from the first point. */
    fun splitByTime(points: List<TrackPoint>, chunkMs: Long): List<List<TrackPoint>> {
        require(chunkMs > 0) { "chunkMs must be positive" }
        if (points.isEmpty()) return emptyList()
        val origin = points.first().timestamp
        return points
            .groupBy { (it.timestamp - origin) / chunkMs }
            .toSortedMap()
            .values
            .filter { it.isNotEmpty() }
    }
}
