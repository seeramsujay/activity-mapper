package org.opensource.turnback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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

    @Test fun `merge orders points by time whichever comes first`() {
        val a = track.take(30)
        val b = track.drop(30)
        val merged = TrackEditor.merge(b, a) // later recording first
        assertEquals(track.map { it.timestamp }, merged.map { it.timestamp })
        // The second argument's points are renumbered into their own segment.
        assertEquals(setOf(0, 1), merged.map { it.segment }.toSet())
        assertEquals(a.map { it.timestamp }, merged.filter { it.segment == 1 }.map { it.timestamp })
        // Each source keeps its own distance and active time; only the join between them is dropped.
        assertEquals(Geo.trackDistanceMeters(a) + Geo.trackDistanceMeters(b), Geo.trackDistanceMeters(merged), 1e-6)
        assertEquals(Geo.activeDurationMs(a) + Geo.activeDurationMs(b), Geo.activeDurationMs(merged))
    }

    @Test fun `overlapping recordings are refused instead of interleaved`() {
        // Interleaving these would alternate segments on every step: zero distance, zero time.
        val evens = track.filterIndexed { i, _ -> i % 2 == 0 }
        val odds = track.filterIndexed { i, _ -> i % 2 == 1 }
        assertTrue(TrackEditor.overlap(evens, odds))
        assertThrows(IllegalArgumentException::class.java) { TrackEditor.merge(evens, odds) }
        // A recording and a crop of it overlap too.
        assertThrows(IllegalArgumentException::class.java) { TrackEditor.merge(track, TrackEditor.crop(track, 10, 20)) }
        // Touching end to start is fine.
        assertFalse(TrackEditor.overlap(track.take(31), track.drop(30)))
        assertFalse(TrackEditor.overlap(track, emptyList()))
    }

    @Test fun `distance split gives equal-length parts that share boundaries`() {
        val parts = TrackEditor.splitByDistance(track, 3)
        assertEquals(3, parts.size)
        val lengths = parts.map { Geo.trackDistanceMeters(it) }
        lengths.forEach { assertEquals(Geo.trackDistanceMeters(track) / 3, it, 12.0) }
        assertEquals(Geo.trackDistanceMeters(track), lengths.sum(), 1e-6)
        assertEquals(parts[0].last(), parts[1].first())
    }

    @Test fun `time split shares boundary points and preserves distance`() {
        val parts = TrackEditor.splitByTime(track, 20_000)
        // Windows 0-19, 20-39, 40-59 plus the next window's first point; the lone point 60
        // already ends the third part, so it is not a part of its own.
        assertEquals(listOf(21, 21, 21), parts.map { it.size })
        assertEquals(parts[0].last(), parts[1].first())
        assertEquals(Geo.trackDistanceMeters(track), parts.sumOf { Geo.trackDistanceMeters(it) }, 1e-6)
    }

    @Test fun `merged distance is the sum of the sources, never the gap between them`() {
        val first = track.take(20)
        // A second recording 5 km north, starting while moving.
        val second = track.drop(40).map { it.copy(lat = it.lat + 0.045) }
        val merged = TrackEditor.merge(first, second)
        assertEquals(Geo.trackDistanceMeters(first) + Geo.trackDistanceMeters(second), Geo.trackDistanceMeters(merged), 1e-6)
        assertEquals(Geo.activeDurationMs(first) + Geo.activeDurationMs(second), Geo.activeDurationMs(merged))
    }

    @Test fun `active duration skips pauses between segments`() {
        val before = track.take(11) // 10 s
        val after = track.drop(50).map { it.copy(segment = 1) } // 10 s, after a 39 s pause
        assertEquals(20_000L, Geo.activeDurationMs(before + after))
    }
}
