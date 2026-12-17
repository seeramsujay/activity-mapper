package org.opensource.turnback.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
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
        changes.update { it + 1 }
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

    suspend fun lastRecordedPosition(): Pair<Double, Double>? = io { db.lastRecordedPosition() }

    suspend fun createSession(activity: ActivityType, targetDurationSeconds: Int, safetyBufferPct: Double): Long = io {
        db.insertSession(activity, targetDurationSeconds, safetyBufferPct, System.currentTimeMillis())
    }.also { notifyChanged() }

    suspend fun delete(id: Long) {
        io { db.deleteSession(id) }
        notifyChanged()
    }

    /** Saves the selected range as a new session. Returns its id. */
    suspend fun saveCrop(source: Session, startIndex: Int, endIndex: Int): Long = io {
        val points = db.getPoints(source.id)
        val cropped = TrackEditor.crop(points, startIndex, endIndex)
        db.insertCompletedSession(source, cropped, source.targetDurationSeconds, croppedActiveMs(source, points.size, cropped))
    }.also { notifyChanged() }

    /** Merges two sessions chronologically into a new one. Returns its id. */
    suspend fun saveMerge(first: Session, second: Session): Long = io {
        val a = db.getPoints(first.id)
        val b = db.getPoints(second.id)
        val active = (first.activeElapsedMs ?: Geo.activeDurationMs(a)) + (second.activeElapsedMs ?: Geo.activeDurationMs(b))
        db.insertCompletedSession(first, TrackEditor.merge(a, b), first.targetDurationSeconds + second.targetDurationSeconds, active)
    }.also { notifyChanged() }

    /** Splits into [parts] equal-distance sessions. Returns the new ids. */
    suspend fun saveDistanceSplit(source: Session, parts: Int): List<Long> = io {
        val split = TrackEditor.splitByDistance(db.getPoints(source.id), parts)
        // All parts or none: a failure part-way must not leave a partial split behind.
        db.inTransaction {
            split.map { part ->
                val active = Geo.activeDurationMs(part)
                db.insertCompletedSession(source, part, (active / 1000).toInt(), active)
            }
        }
    }.also { notifyChanged() }

    /** Splits into [chunkMinutes]-minute sessions. Returns the new ids. */
    suspend fun saveTimeSplit(source: Session, chunkMinutes: Int): List<Long> = io {
        val split = TrackEditor.splitByTime(db.getPoints(source.id), chunkMinutes * 60_000L)
        db.inTransaction {
            split.map { part -> db.insertCompletedSession(source, part, chunkMinutes * 60, Geo.activeDurationMs(part)) }
        }
    }.also { notifyChanged() }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}

/**
 * Active time of a crop of [source] (which has [totalPoints] points): an unchanged range keeps the
 * recorded active time; otherwise the selection is measured. The editor shows the same number.
 */
fun croppedActiveMs(source: Session, totalPoints: Int, cropped: List<TrackPoint>): Long =
    if (cropped.size == totalPoints) source.activeElapsedMs ?: Geo.activeDurationMs(cropped) else Geo.activeDurationMs(cropped)
