package org.opensource.turnback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.domain.TurnBackMath

class TurnBackMathTest {
    @Test fun `defaults turn back at 44_6 percent of a 90 minute run`() {
        // 5400 / (1 + 1.08 * 1.15) = 2409 s = 40 min 9 s (README)
        assertEquals(2409, TurnBackMath.outboundLimitSeconds(5400, 8.0, ActivityType.RUN))
    }

    @Test fun `motor vehicles have no fatigue asymmetry`() {
        // 3600 / (1 + 1.0 * 1.0) = 1800 s with a zero buffer
        assertEquals(1800, TurnBackMath.outboundLimitSeconds(3600, 0.0, ActivityType.DRIVE))
    }

    @Test fun `free run never turns back`() {
        assertEquals(0, TurnBackMath.outboundLimitSeconds(0, 8.0, ActivityType.FREE_RUN))
        assertFalse(TurnBackMath.isTurnBackDue(10_000_000, 0, 8.0, ActivityType.FREE_RUN))
    }

    @Test fun `due exactly at the limit`() {
        assertFalse(TurnBackMath.isTurnBackDue(2_408_999, 5400, 8.0, ActivityType.RUN))
        assertTrue(TurnBackMath.isTurnBackDue(2_409_000, 5400, 8.0, ActivityType.RUN))
    }
}
