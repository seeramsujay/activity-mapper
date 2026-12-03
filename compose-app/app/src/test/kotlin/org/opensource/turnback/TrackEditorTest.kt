package org.opensource.turnback

import org.junit.Assert.assertEquals
import org.junit.Test
import org.opensource.turnback.data.TrackPoint
import org.opensource.turnback.domain.Geo
import org.opensource.turnback.domain.TrackEditor

class TrackEditorTest {
    // 61 points, 1 per second, ~11.1 m apart along a meridian.
    private val track = (0..60).map { TrackPoint(it * 1000L, 10.0 + it * 0.0001, 20.0, 0.0, 5.0, 3.0) }

    @Test fun `crop keeps an inclusive range and clamps indices`() {
        assertEquals(11, TrackEditor.crop(track, 10, 20).size)
        assertEquals(track, TrackEditor.crop(track, -5, 999))
    }

    @Test fun `merge orders points by time`() {
        val a = track.filterIndexed { i, _ -> i % 2 == 0 }
        val b = track.filterIndexed { i, _ -> i % 2 == 1 }
        assertEquals(track, TrackEditor.merge(b, a))
    }

    @Test fun `distance split gives equal-length parts that share boundaries`() {
        val parts = TrackEditor.splitByDistance(track, 3)
        assertEquals(3, parts.size)
        val lengths = parts.map { Geo.trackDistanceMeters(it) }
        lengths.forEach { assertEquals(Geo.trackDistanceMeters(track) / 3, it, 12.0) }
        assertEquals(Geo.trackDistanceMeters(track), lengths.sum(), 1e-6)
        assertEquals(parts[0].last(), parts[1].first())
    }

    @Test fun `time split groups by window from the first point`() {
        val parts = TrackEditor.splitByTime(track, 20_000)
        assertEquals(listOf(20, 20, 20, 1), parts.map { it.size })
    }
}
