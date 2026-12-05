package org.opensource.turnback.tracking

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.data.TrackPoint

/** Snapshot of the session being recorded (or paused), shared by the service and the HUD. */
data class LiveState(
    val sessionId: Long? = null,
    val isRecording: Boolean = false,
    val activity: ActivityType = ActivityType.RUN,
    val targetDurationSeconds: Int = 0,
    val safetyBufferPct: Double = 8.0,
    /** Active time accumulated before the current recording segment. */
    val elapsedBaseMs: Long = 0,
    /** Wall-clock start of the current segment; null while paused. */
    val segmentStartWallMs: Long? = null,
    /** Moving distance, same rule as every rebuilt total (see Geo.trackDistanceMeters). */
    val distanceMeters: Double = 0.0,
    /** Every stored point of the session (lat, lng), for the map trail and return path. */
    val track: List<Pair<Double, Double>> = emptyList(),
    val lastPoint: TrackPoint? = null,
    /** Index into [track] of the turnaround point, once the alarm has fired. */
    val turnIndex: Int? = null,
    val gpsStatus: String = "",
) {
    val turnBackAlerted: Boolean get() = turnIndex != null

    /** Active workout time (pauses excluded) at [nowWallMs]. */
    fun elapsedMs(nowWallMs: Long = System.currentTimeMillis()): Long {
        val start = segmentStartWallMs ?: return elapsedBaseMs
        return elapsedBaseMs + (nowWallMs - start).coerceAtLeast(0)
    }
}

/** Process-wide holder of [LiveState]. Written by [TrackingService] and [SessionController]. */
object LiveTracking {
    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state.asStateFlow()

    internal fun set(value: LiveState) {
        _state.value = value
    }

    internal fun update(transform: (LiveState) -> LiveState) {
        _state.update(transform)
    }

    internal fun clear() {
        _state.value = LiveState()
    }
}
