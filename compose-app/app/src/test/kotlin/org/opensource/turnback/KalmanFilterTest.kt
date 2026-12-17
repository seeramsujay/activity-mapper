package org.opensource.turnback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opensource.turnback.domain.Geo
import org.opensource.turnback.tracking.KalmanFilter
import kotlin.math.abs

class KalmanFilterTest {
    @Test fun `crossing the antimeridian stays near it`() {
        val filter = KalmanFilter()
        filter.filter(0.0, 179.99999, 5.0, 0, 1.0)
        val (_, lng) = filter.filter(0.0, -179.99999, 5.0, 1000, 1.0)
        // Within a few metres of the dateline, on either side; never tens of degrees away.
        assertTrue("lng=$lng", abs(Geo.deltaLng(180.0, lng)) < 0.001)
        assertTrue(lng >= -180.0 && lng < 180.0)
    }

    @Test fun `deltaLng takes the short way`() {
        assertEquals(0.02, Geo.deltaLng(179.99, -179.99), 1e-9)
        assertEquals(-0.02, Geo.deltaLng(-179.99, 179.99), 1e-9)
        assertEquals(10.0, Geo.deltaLng(5.0, 15.0), 1e-9)
    }
}
