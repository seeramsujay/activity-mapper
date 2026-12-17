package org.opensource.turnback

import org.junit.Assert.assertEquals
import org.junit.Test
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.data.Session
import org.opensource.turnback.data.SessionStatus
import org.opensource.turnback.data.SessionSummary
import org.opensource.turnback.data.TrackPoint
import org.opensource.turnback.data.croppedActiveMs
import org.opensource.turnback.tracking.LiveState
import org.opensource.turnback.tracking.TrackingConfig

/** Active-time bookkeeping: the numbers the HUD, editor, history list and a restart agree on. */
class SessionTimingTest {
    private fun session(activeMs: Long?, start: Long = 1_000, end: Long? = 61_000) = Session(
        id = 1, activityType = ActivityType.RUN, targetDurationSeconds = 600, safetyBufferPct = 8.0,
        startTime = start, endTime = end, turnBackTriggeredAt = null, status = SessionStatus.COMPLETED,
        activeElapsedMs = activeMs,
    )

    // 11 points, 1 s apart, in two segments with a 30 s pause between them.
    private val points = (0..10).map { i ->
        val seg = if (i <= 5) 0 else 1
        val t = i * 1000L + if (seg == 1) 30_000 else 0
        TrackPoint(t, 10.0 + i * 0.0001, 20.0, 0.0, 5.0, 3.0, seg)
    }

    @Test fun `live elapsed is the base while paused and grows while recording`() {
        val paused = LiveState(elapsedBaseMs = 42_000, segmentStartWallMs = null)
        assertEquals(42_000, paused.elapsedMs(nowWallMs = 999_999))
        val recording = LiveState(elapsedBaseMs = 42_000, segmentStartWallMs = 100_000)
        assertEquals(47_000, recording.elapsedMs(nowWallMs = 105_000))
    }

    @Test fun `live elapsed never runs backwards if the wall clock jumps back`() {
        val recording = LiveState(elapsedBaseMs = 42_000, segmentStartWallMs = 100_000)
        assertEquals(42_000, recording.elapsedMs(nowWallMs = 90_000))
    }

    @Test fun `an untouched crop keeps the recorded active time`() {
        assertEquals(123_456, croppedActiveMs(session(123_456), points.size, points))
    }

    @Test fun `a real crop measures the selection, excluding pauses`() {
        // Points 3..8 span segment 0 (3->5: 2 s) and segment 1 (6->8: 2 s); the pause is skipped.
        assertEquals(4_000, croppedActiveMs(session(123_456), points.size, points.subList(3, 9)))
    }

    @Test fun `a full crop of an old session without saved time measures it`() {
        assertEquals(9_000, croppedActiveMs(session(null), points.size, points))
    }

    @Test fun `history duration prefers saved active time over the wall-clock span`() {
        assertEquals(30_000, SessionSummary(session(30_000), 0.0, 0).durationMs)
        assertEquals(60_000, SessionSummary(session(null), 0.0, 0).durationMs)
        assertEquals(0, SessionSummary(session(null, start = 5_000, end = null), 0.0, 0).durationMs)
    }

    @Test fun `unknown database values fall back safely`() {
        assertEquals(ActivityType.HIKE, ActivityType.fromId("HIKE"))
        assertEquals(ActivityType.RUN, ActivityType.fromId("skydive"))
        assertEquals(ActivityType.RUN, ActivityType.fromId(null))
        assertEquals(SessionStatus.PAUSED, SessionStatus.fromDb("paused"))
        assertEquals(SessionStatus.COMPLETED, SessionStatus.fromDb("weird"))
    }

    @Test fun `tracking config survives a sticky restart and tolerates garbage`() {
        val config = TrackingConfig(intervalMs = 2000, maxAccuracyMeters = 25.0, minDistanceMeters = 3.0, audioAlarms = false)
        assertEquals(config, TrackingConfig.decode(config.encode()))
        assertEquals(TrackingConfig(), TrackingConfig.decode(null))
        assertEquals(TrackingConfig(), TrackingConfig.decode("{not json"))
        // A config saved by a newer build with extra fields still loads.
        assertEquals(TrackingConfig(intervalMs = 5000), TrackingConfig.decode("""{"intervalMs":5000,"future":1}"""))
    }
}
