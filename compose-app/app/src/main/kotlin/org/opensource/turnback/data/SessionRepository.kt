package org.opensource.turnback.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.opensource.turnback.domain.Geo
import org.opensource.turnback.domain.TrackEditor

/**
 * Coroutine-friendly access to [TrackDatabase] for the UI.
 *
 * Screens observe [sessions]; every write bumps [changes], so lists refresh after a recording
 * finishes or an edit creates new sessions. The tracking service writes points directly through
 * the database and calls [notifyChanged] when a session's state changes.
 */
class SessionRepository(private val db: TrackDatabase) {

    private val changes = MutableStateFlow(0L)

    fun notifyChanged() {
        changes.value = changes.value + 1
    }

    /** Completed and open sessions with their moving distance, newest first. */
    val sessions: Flow<List<SessionSummary>> = changes
        .map {
            db.getSessions().map { s ->
                val points = db.getPoints(s.id)
                SessionSummary(s, Geo.trackDistanceMeters(points), points.size)
            }
        }
        .flowOn(Dispatchers.IO)

    /** The recording or paused session, re-read after every change. */
    val openSession: Flow<Session?> = changes.map { db.getOpenSession() }.flowOn(Dispatchers.IO)

    suspend fun session(id: Long): Session? = io { db.getSession(id) }

    suspend fun points(id: Long): List<TrackPoint> = io { db.getPoints(id) }

    suspend fun createSession(activity: ActivityType, targetDurationSeconds: Int, safetyBufferPct: Double): Long = io {
        db.insertSession(activity, targetDurationSeconds, safetyBufferPct, System.currentTimeMillis())
    }.also { notifyChanged() }

    suspend fun delete(id: Long) {
        io { db.deleteSession(id) }
        notifyChanged()
    }

    /** Saves the selected range as a new session. Returns its id. */
    suspend fun saveCrop(source: Session, startIndex: Int, endIndex: Int): Long = io {
        val cropped = TrackEditor.crop(db.getPoints(source.id), startIndex, endIndex)
        db.insertCompletedSession(source, cropped, source.targetDurationSeconds)
    }.also { notifyChanged() }

    /** Merges two sessions chronologically into a new one. Returns its id. */
    suspend fun saveMerge(first: Session, second: Session): Long = io {
        val merged = TrackEditor.merge(db.getPoints(first.id), db.getPoints(second.id))
        db.insertCompletedSession(first, merged, first.targetDurationSeconds + second.targetDurationSeconds)
    }.also { notifyChanged() }

    /** Splits into [parts] equal-distance sessions. Returns the new ids. */
    suspend fun saveDistanceSplit(source: Session, parts: Int): List<Long> = io {
        TrackEditor.splitByDistance(db.getPoints(source.id), parts).map { segment ->
            db.insertCompletedSession(source, segment, durationSeconds(segment))
        }
    }.also { notifyChanged() }

    /** Splits into [chunkMinutes]-minute sessions. Returns the new ids. */
    suspend fun saveTimeSplit(source: Session, chunkMinutes: Int): List<Long> = io {
        TrackEditor.splitByTime(db.getPoints(source.id), chunkMinutes * 60_000L).map { segment ->
            db.insertCompletedSession(source, segment, chunkMinutes * 60)
        }
    }.also { notifyChanged() }

    private fun durationSeconds(points: List<TrackPoint>): Int =
        if (points.size < 2) 0 else ((points.last().timestamp - points.first().timestamp) / 1000).toInt()

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}
