package org.opensource.turnback.data

/** Lifecycle state of a recorded session, stored as text in `sessions.status`. */
enum class SessionStatus(val dbValue: String) {
    ACTIVE("active"),
    PAUSED("paused"),
    COMPLETED("completed");

    companion object {
        fun fromDb(value: String?): SessionStatus = entries.firstOrNull { it.dbValue == value } ?: COMPLETED
    }
}

/** Activity profiles offered on the setup screen. */
enum class ActivityType(val id: String, val label: String, val isMotorVehicle: Boolean, val isWalking: Boolean) {
    RUN("run", "Run", isMotorVehicle = false, isWalking = false),
    RIDE("ride", "Ride", isMotorVehicle = false, isWalking = false),
    WALK("walk", "Walk", isMotorVehicle = false, isWalking = true),
    HIKE("hike", "Hike", isMotorVehicle = false, isWalking = true),
    DRIVE("drive", "Drive", isMotorVehicle = true, isWalking = false),
    FREE_RUN("freerun", "Free run", isMotorVehicle = false, isWalking = false);

    /** Cycling pauses music before the alarm so it is heard over headphones. */
    val isCycling: Boolean get() = this == RIDE

    companion object {
        fun fromId(id: String?): ActivityType = entries.firstOrNull { it.id == id?.lowercase() } ?: RUN
    }
}

/** One row of the `sessions` table. */
data class Session(
    val id: Long,
    val activityType: ActivityType,
    /** Target out-and-back duration in seconds; 0 for a free run. */
    val targetDurationSeconds: Int,
    /** Safety margin in percent (0..20). */
    val safetyBufferPct: Double,
    val startTime: Long,
    val endTime: Long?,
    val turnBackTriggeredAt: Long?,
    val status: SessionStatus,
    /** Active workout time (excluding pauses), persisted by the tracking service. */
    val activeElapsedMs: Long?,
)

/**
 * One stored GPS fix (Kalman-filtered coordinates, mean-sea-level altitude).
 *
 * [segment] numbers each continuous recording stretch: every start or resume begins a new one,
 * and merged sessions keep their sources' segments apart. Distance is never counted across a
 * segment boundary, so a pause or the gap between two merged recordings adds nothing.
 */
data class TrackPoint(
    val timestamp: Long,
    val lat: Double,
    val lng: Double,
    val altitude: Double,
    val accuracy: Double,
    val speed: Double,
    val segment: Int = 0,
)

/** Session row plus derived totals, as listed on the history screen. */
data class SessionSummary(
    val session: Session,
    val distanceMeters: Double,
    val pointCount: Int,
) {
    /** Recorded duration: persisted active time, else first-to-last point span. */
    val durationMs: Long
        get() = session.activeElapsedMs ?: ((session.endTime ?: session.startTime) - session.startTime).coerceAtLeast(0)
}
