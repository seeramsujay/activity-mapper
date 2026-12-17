package org.opensource.turnback

import org.junit.Assert.assertEquals
import org.junit.Test
import org.opensource.turnback.ui.Format

class FormatTest {
    @Test fun `distance in km and miles`() {
        assertEquals("1.23 km", Format.distance(1234.0, imperial = false))
        assertEquals("1.00 mi", Format.distance(1609.344, imperial = true))
        assertEquals("0.00 km", Format.distance(0.0, imperial = false))
    }

    @Test fun `duration switches to hours at one hour and never goes negative`() {
        assertEquals("00:00", Format.duration(0))
        assertEquals("00:59", Format.duration(59_999))
        assertEquals("59:59", Format.duration(3_599_999))
        assertEquals("1:00:00", Format.duration(3_600_000))
        assertEquals("10:05:07", Format.duration((10 * 3600 + 5 * 60 + 7) * 1000L))
        assertEquals("00:00", Format.duration(-5_000))
    }

    @Test fun `pace per km and mile`() {
        assertEquals("5:00 /km", Format.pace(1000.0, 300_000, imperial = false))
        assertEquals("8:02 /mi", Format.pace(1609.344, 482_000, imperial = true))
    }

    @Test fun `pace is blank when not moving, without time, or absurdly slow`() {
        assertEquals("--:--", Format.pace(9.9, 60_000, imperial = false))
        assertEquals("--:--", Format.pace(1000.0, 0, imperial = false))
        assertEquals("--:--", Format.pace(1000.0, 100L * 60_000, imperial = false)) // 100 min/km
        assertEquals("99:00 /km", Format.pace(1000.0, 99L * 60_000, imperial = false))
    }

    @Test fun `speed and elevation units`() {
        assertEquals("36.0 km/h", Format.speed(10.0, imperial = false))
        assertEquals("22.4 mph", Format.speed(10.0, imperial = true))
        assertEquals("100 m", Format.elevation(100.0, imperial = false))
        assertEquals("328 ft", Format.elevation(100.0, imperial = true))
    }
}
