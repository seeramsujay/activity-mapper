package org.opensource.turnback.tracking

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.data.SessionRepository
import org.opensource.turnback.data.SessionStatus
import org.opensource.turnback.data.TrackDatabase
import org.opensource.turnback.domain.Geo
import org.opensource.turnback.settings.SettingsRepository

/**
 * The only place that changes a session's lifecycle: start, pause, resume, finish, and
 * restoring an open session after the app or phone restarts.
 *
 * Timing model: elapsed = active workout time. Pausing stops the service (no points while on a
 * break) and persists the elapsed time; resuming restarts the service with it as the base.
 */
class SessionController(
    private val context: Context,
    private val db: TrackDatabase,
    private val repository: SessionRepository,
    private val settings: SettingsRepository,
) {

    /** Creates a session and starts recording. Returns the session id. */
    suspend fun start(activity: ActivityType, targetDurationSeconds: Int, safetyBufferPct: Double): Long {
        val id = repository.createSession(activity, targetDurationSeconds, safetyBufferPct)
        // Publish the new session right away; the service fills in fixes once it is running.
        LiveTracking.set(
            LiveState(
                sessionId = id,
                isRecording = true,
                activity = activity,
                targetDurationSeconds = targetDurationSeconds,
                safetyBufferPct = safetyBufferPct,
                segmentStartWallMs = System.currentTimeMillis(),
                gpsStatus = "Starting GPS",
            ),
        )
        startService(id, elapsedBaseMs = 0)
        return id
    }

    suspend fun pause() {
        val state = LiveTracking.state.value
        val id = state.sessionId ?: return
        val elapsed = state.elapsedMs()
        context.stopService(Intent(context, TrackingService::class.java))
        withContext(Dispatchers.IO) {
            db.saveActiveElapsed(id, elapsed)
            db.updateStatus(id, SessionStatus.PAUSED)
        }
        LiveTracking.update { it.copy(isRecording = false, segmentStartWallMs = null, elapsedBaseMs = elapsed) }
        repository.notifyChanged()
    }

    suspend fun resume() {
        val id = LiveTracking.state.value.sessionId ?: return
        val session = repository.session(id) ?: return
        withContext(Dispatchers.IO) { db.updateStatus(id, SessionStatus.ACTIVE) }
        val base = session.activeElapsedMs ?: 0
        LiveTracking.update { it.copy(isRecording = true, elapsedBaseMs = base, segmentStartWallMs = System.currentTimeMillis(), gpsStatus = "Starting GPS") }
        startService(id, base)
        repository.notifyChanged()
    }

    /** Stops recording and marks the session completed. Returns its id. */
    suspend fun finish(): Long? {
        val state = LiveTracking.state.value
        val id = state.sessionId ?: return null
        val elapsed = state.elapsedMs()
        context.stopService(Intent(context, TrackingService::class.java))
        withContext(Dispatchers.IO) {
            db.saveActiveElapsed(id, elapsed)
            db.updateStatus(id, SessionStatus.COMPLETED)
        }
        LiveTracking.clear()
        repository.notifyChanged()
        return id
    }

    /**
     * Called at app start. An `active` session whose service is gone (app killed, phone
     * rebooted) is resumed; a `paused` one is loaded into [LiveTracking] for the HUD.
     */
    suspend fun restore() {
        val open = withContext(Dispatchers.IO) { db.getOpenSession() } ?: return
        if (TrackingService.isRunning) return
        when (open.status) {
            SessionStatus.ACTIVE -> startService(open.id, open.activeElapsedMs ?: 0)
            SessionStatus.PAUSED -> {
                val points = withContext(Dispatchers.IO) { db.getPoints(open.id) }
                LiveTracking.set(
                    LiveState(
                        sessionId = open.id,
                        isRecording = false,
                        activity = open.activityType,
                        targetDurationSeconds = open.targetDurationSeconds,
                        safetyBufferPct = open.safetyBufferPct,
                        elapsedBaseMs = open.activeElapsedMs ?: 0,
                        distanceMeters = Geo.trackDistanceMeters(points),
                        track = points.map { it.lat to it.lng },
                        lastPoint = points.lastOrNull(),
                        turnIndex = open.turnBackTriggeredAt?.let { at -> points.indexOfLast { it.timestamp <= at }.coerceAtLeast(0) },
                        gpsStatus = "Paused",
                    ),
                )
            }
            SessionStatus.COMPLETED -> Unit
        }
    }

    private suspend fun startService(sessionId: Long, elapsedBaseMs: Long) {
        val config = TrackingConfig.from(settings.current())
        ContextCompat.startForegroundService(context, TrackingService.startIntent(context, sessionId, elapsedBaseMs, config))
    }
}
