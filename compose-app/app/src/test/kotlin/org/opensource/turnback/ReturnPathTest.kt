package org.opensource.turnback

import org.junit.Assert.assertEquals
import org.junit.Test
import org.opensource.turnback.domain.ReturnPath

class ReturnPathTest {
    private val outbound = (0..10).map { (10.0 + it * 0.001) to 20.0 }

    @Test fun `remaining equals the outbound length at the turnaround`() {
        val path = ReturnPath.fromTrack(outbound, 10)
        assertEquals(1112.0, path.outboundMeters, 2.0)
        assertEquals(1112.0, path.remainingMeters(10.010, 20.0), 2.0)
    }

    @Test fun `remaining shrinks to zero at the start`() {
        val path = ReturnPath.fromTrack(outbound, 10)
        assertEquals(556.0, path.remainingMeters(10.005, 20.0), 2.0)
        assertEquals(0.0, path.remainingMeters(10.0, 20.0), 0.1)
    }

    @Test fun `positions between sparse points use the segment`() {
        val path = ReturnPath.fromTrack(listOf(10.0 to 20.0, 10.01 to 20.0), 1)
        assertEquals(667.0, path.remainingMeters(10.006, 20.0), 3.0)
    }

    @Test fun `off-track position adds the sideways gap`() {
        val path = ReturnPath.fromTrack(listOf(10.0 to 20.0, 10.01 to 20.0), 1)
        // 556 m along + ~110 m east
        assertEquals(666.0, path.remainingMeters(10.005, 20.001), 4.0)
    }

    @Test fun `points after the turnaround are not outbound`() {
        val track = outbound + (1..5).map { (10.009 - it * 0.001) to 20.0 }
        assertEquals(1112.0, ReturnPath.fromTrack(track, 10).outboundMeters, 2.0)
    }

    @Test fun `the antimeridian is a short step, not a world away`() {
        val path = ReturnPath.fromTrack(listOf(0.0 to 179.995, 0.0 to -179.995), 1)
        assertEquals(1113.0, path.outboundMeters, 2.0)
        // 180 and -180 are the same place: same remaining distance either way.
        assertEquals(path.remainingMeters(0.0, 180.0), path.remainingMeters(0.0, -180.0), 0.5)
        assertEquals(556.0, path.remainingMeters(0.0, 180.0), 2.0)
    }

    @Test fun `empty track is zero`() {
        assertEquals(0.0, ReturnPath.fromTrack(emptyList(), 0).remainingMeters(1.0, 1.0), 0.0)
    }
}
