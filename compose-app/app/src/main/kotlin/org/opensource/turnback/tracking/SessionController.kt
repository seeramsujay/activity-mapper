package org.opensource.turnback.tracking

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.data.SessionRepository
import org.opensource.turnback.data.SessionStatus
import org.opensource.turnback.data.TrackDatabase
import org.opensource.turnback.domain.Geo
import org.opensource.turnback.settings.SettingsRepository

/**
 * The only place that changes a session's lifecycle: start, pause, resume, finish, and
 * restoring an open session after the app or phone restarts. All of them run under one lock,
 * so a restore can never overwrite a resume (or the other way round).
 *
 * Timing model: elapsed = active workout time. Pausing stops the service (no points while on a
 * break) and persists the elapsed time; resuming restarts the service with it as the base.
 * Time the process is dead during an *active* session is not counted: a restart resumes from
 * the last saved total (see [TrackingService]).
 */
class SessionController(
    private val context: Context,
    private val db: TrackDatabase,
    private val repository: SessionRepository,
    private val settings: SettingsRepository,
) {
    private val lock = Mutex()

    /**
     * Runs one lifecycle step under [lock] to completion. The HUD calls these from a scope that is
     * cancelled when it leaves; cancelling half-way could mark a session paused or completed in
     * the database while its service keeps recording, so the step itself ignores cancellation.
     */
    private suspend fun <T> transition(block: suspend () -> T): T = lock.withLock { withContext(NonCancellable) { block() } }

    /** Recording needs precise location: approximate fixes (km-scale) fail the accuracy gate. */
    fun hasPreciseLocation(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * Creates a session and starts recording. Returns the session id, or null when precise
     * location is not granted (nothing is created then).
     */
    suspend fun start(activity: ActivityType, targetDurationSeconds: Int, safetyBufferPct: Double): Long? = transition {
        if (!hasPreciseLocation()) return@transition null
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
        id
    }

    suspend fun pause() = transition {
        val state = LiveTracking.state.value
        val id = state.sessionId ?: return@transition
        if (!state.isRecording) return@transition
        val elapsed = state.elapsedMs()
        // Status first, so a service still starting sees the session is no longer active.
        withContext(Dispatchers.IO) {
            db.saveActiveElapsed(id, elapsed)
            db.updateStatus(id, SessionStatus.PAUSED)
        }
        context.stopService(Intent(context, TrackingService::class.java))
        LiveTracking.update { it.copy(isRecording = false, segmentStartWallMs = null, elapsedBaseMs = elapsed, gpsStatus = "Paused") }
        repository.notifyChanged()
    }

    /** Resumes recording. Returns false when precise location is no longer granted. */
    suspend fun resume(): Boolean = transition {
        val state = LiveTracking.state.value
        val id = state.sessionId ?: return@transition false
        if (state.isRecording) return@transition true
        if (!hasPreciseLocation()) return@transition false
        val session = repository.session(id) ?: return@transition false
        withContext(Dispatchers.IO) { db.updateStatus(id, SessionStatus.ACTIVE) }
        val base = session.activeElapsedMs ?: 0
        LiveTracking.update { it.copy(isRecording = true, elapsedBaseMs = base, segmentStartWallMs = System.currentTimeMillis(), gpsStatus = "Starting GPS") }
        startService(id, base)
        repository.notifyChanged()
        true
    }

    /** Stops recording and marks the session completed. Returns its id. */
    suspend fun finish(): Long? = transition {
        val state = LiveTracking.state.value
        val id = state.sessionId ?: return@transition null
        val elapsed = state.elapsedMs()
        withContext(Dispatchers.IO) {
            db.saveActiveElapsed(id, elapsed)
            db.updateStatus(id, SessionStatus.COMPLETED)
        }
        context.stopService(Intent(context, TrackingService::class.java))
        LiveTracking.clear()
        repository.notifyChanged()
        id
    }

    /**
     * Called at app start. An `active` session whose service is gone (app killed, phone
     * rebooted) resumes recording; a `paused` one is loaded into [LiveTracking] for the HUD.
     * An active session that can no longer record (location revoked) is paused instead.
     */
    suspend fun restore() = transition {
        // Already recording: a sticky restart, or a start/resume whose service hasn't come up yet.
        if (TrackingService.isRunning || LiveTracking.state.value.isRecording) return@transition
        val open = withContext(Dispatchers.IO) { db.getOpenSession() } ?: return@transition
        if (open.status == SessionStatus.ACTIVE && hasPreciseLocation()) {
            if (TrackingService.hasPersistedState(context, open.id)) {
                // Same path as Android's sticky restart: continue the persisted segment.
                ContextCompat.startForegroundService(context, TrackingService.restoreIntent(context))
            } else {
                startService(open.id, open.activeElapsedMs ?: 0)
            }
            return@transition
        }
        if (open.status == SessionStatus.ACTIVE) {
            withContext(Dispatchers.IO) { db.updateStatus(open.id, SessionStatus.PAUSED) }
            repository.notifyChanged()
        }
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

    private suspend fun startService(sessionId: Long, elapsedBaseMs: Long) {
        val config = TrackingConfig.from(settings.current())
        ContextCompat.startForegroundService(context, TrackingService.startIntent(context, sessionId, elapsedBaseMs, config))
    }
}
