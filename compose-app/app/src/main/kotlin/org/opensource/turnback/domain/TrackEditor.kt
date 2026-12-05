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

    /** True if the two tracks' time spans overlap (touching end to start is not an overlap). */
    fun overlap(a: List<TrackPoint>, b: List<TrackPoint>): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        return a.first().timestamp < b.last().timestamp && b.first().timestamp < a.last().timestamp
    }

    /**
     * Chronological merge of two tracks (stable for equal timestamps). The second track's
     * segments are renumbered after the first's, so the step between the two recordings never
     * counts as distance or active time. Tracks that overlap in time are refused (see [overlap]).
     */
    fun merge(first: List<TrackPoint>, second: List<TrackPoint>): List<TrackPoint> {
        // Interleaved recordings have no single route: every step would cross between them.
        require(!overlap(first, second)) { "These activities overlap in time, so they can't be merged into one track." }
        val offset = (first.maxOfOrNull { it.segment } ?: -1) + 1 - (second.minOfOrNull { it.segment } ?: 0)
        return (first + second.map { it.copy(segment = it.segment + offset) }).sortedBy { it.timestamp }
    }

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

    /**
     * Splits a track into consecutive windows of [chunkMs] measured from the first point.
     * Like [splitByDistance], consecutive parts share their boundary point, so the step between
     * windows is kept; a lone final point already ending the previous part is not its own part.
     */
    fun splitByTime(points: List<TrackPoint>, chunkMs: Long): List<List<TrackPoint>> {
        require(chunkMs > 0) { "chunkMs must be positive" }
        if (points.size < 2) return if (points.isEmpty()) emptyList() else listOf(points)
        val origin = points.first().timestamp
        val windowStarts = points.indices.filter { i ->
            i == 0 || (points[i].timestamp - origin) / chunkMs != (points[i - 1].timestamp - origin) / chunkMs
        }
        val parts = windowStarts.mapIndexed { k, start ->
            val nextStart = windowStarts.getOrNull(k + 1)
            // Include the next window's first point so the connecting step stays in this part.
            points.subList(start, if (nextStart == null) points.size else nextStart + 1).toList()
        }
        return parts.filter { it.size >= 2 }
    }
}
