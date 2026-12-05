package org.opensource.turnback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opensource.turnback.data.TrackPoint
import org.opensource.turnback.domain.Elevation
import org.opensource.turnback.domain.Geo

class GeoTest {
    private fun pt(lat: Double, lng: Double, speed: Double = 3.0, t: Long = 0, alt: Double = 0.0) = TrackPoint(t, lat, lng, alt, 5.0, speed)

    @Test fun `0_001 degree of latitude is about 111 m`() {
        assertEquals(111.2, Geo.distanceMeters(10.0, 20.0, 10.001, 20.0), 0.2)
    }

    @Test fun `drift rule ignores resting speed and sub-half-metre steps`() {
        assertTrue(Geo.countsTowardDistance(3.0, 10.0))
        assertFalse(Geo.countsTowardDistance(0.2, 10.0))
        assertFalse(Geo.countsTowardDistance(3.0, 0.4))
    }

    @Test fun `track distance skips jitter while standing still`() {
        val points = listOf(pt(10.0, 20.0), pt(10.001, 20.0), pt(10.0011, 20.0, speed = 0.05), pt(10.001, 20.0, speed = 0.05))
        assertEquals(111.2, Geo.trackDistanceMeters(points), 0.3)
    }

    @Test fun `cumulative distance ends at the track distance`() {
        val points = (0..10).map { pt(10.0 + it * 0.001, 20.0) }
        assertEquals(Geo.trackDistanceMeters(points), Geo.cumulativeDistanceMeters(points).last(), 1e-9)
    }

    @Test fun `elevation gain ignores noise below the threshold`() {
        val elevation = Geo.elevationGainLoss(listOf(100.0, 101.0, 99.5, 100.5, 110.0, 120.0, 115.0))
        assertEquals(20.0, elevation.gain, 1e-9)
        assertEquals(5.0, elevation.loss, 1e-9)
    }

    @Test fun `track elevation never counts the jump between recording segments`() {
        // Two flat recordings at 100 m and 500 m, merged: no climb at all.
        val flat = listOf(pt(0.0, 0.0, alt = 100.0), pt(0.0, 0.001, alt = 100.0)) +
            listOf(pt(0.0, 0.002, alt = 500.0), pt(0.0, 0.003, alt = 500.0)).map { it.copy(segment = 1) }
        assertEquals(Elevation(0.0, 0.0), Geo.trackElevation(flat))
        // Climbs inside each segment still count: +20 in the first, -10 in the second.
        val hilly = listOf(100.0, 110.0, 120.0).map { pt(0.0, 0.0, alt = it) } +
            listOf(500.0, 495.0, 490.0).map { pt(0.0, 0.0, alt = it).copy(segment = 1) }
        assertEquals(Elevation(20.0, 10.0), Geo.trackElevation(hilly))
        assertEquals(Elevation(0.0, 0.0), Geo.trackElevation(emptyList()))
    }
}
