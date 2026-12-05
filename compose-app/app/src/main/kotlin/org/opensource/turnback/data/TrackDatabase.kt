package org.opensource.turnback.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction

/**
 * The app's single SQLite database. Same `sessions` / `points` schema as the Flutter app plus
 * `points.segment` (version 2), so a later import of an old `turnback.db` is a straight copy
 * (old points land in segment 0).
 *
 * One process, one helper instance (see [TurnBackApp]): the UI and the tracking service share
 * it, so there is no second writer to coordinate with. [name] is only overridden by tests.
 */
class TrackDatabase(context: Context, name: String = NAME) : SQLiteOpenHelper(context, name, null, VERSION) {

    companion object {
        const val NAME = "turnback.db"
        const val VERSION = 2

        private const val POINT_COLUMNS = "timestamp, lat, lng, altitude, accuracy, speed, segment"
    }

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                activity_type TEXT NOT NULL,
                target_duration INTEGER NOT NULL,
                safety_buffer REAL NOT NULL,
                start_time INTEGER NOT NULL,
                end_time INTEGER,
                turn_back_triggered_at INTEGER,
                status TEXT NOT NULL,
                active_elapsed_ms INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE points (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                timestamp INTEGER NOT NULL,
                lat REAL NOT NULL,
                lng REAL NOT NULL,
                altitude REAL NOT NULL,
                accuracy REAL NOT NULL,
                speed REAL NOT NULL,
                segment INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY (session_id) REFERENCES sessions (id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_points_session_time ON points(session_id, timestamp)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // Recording segments (pauses and merged recordings no longer count as distance).
            db.execSQL("ALTER TABLE points ADD COLUMN segment INTEGER NOT NULL DEFAULT 0")
        }
    }

    // ---------------------------------------------------------------------------------------
    // Sessions
    // ---------------------------------------------------------------------------------------

    fun insertSession(
        activity: ActivityType,
        targetDurationSeconds: Int,
        safetyBufferPct: Double,
        startTime: Long,
        endTime: Long? = null,
        status: SessionStatus = SessionStatus.ACTIVE,
        activeElapsedMs: Long? = null,
        db: SQLiteDatabase = writableDatabase,
    ): Long {
        val values = ContentValues().apply {
            put("activity_type", activity.id)
            put("target_duration", targetDurationSeconds)
            put("safety_buffer", safetyBufferPct)
            put("start_time", startTime)
            put("end_time", endTime)
            put("status", status.dbValue)
            put("active_elapsed_ms", activeElapsedMs)
        }
        return db.insertOrThrow("sessions", null, values)
    }

    fun getSession(id: Long): Session? =
        readableDatabase.rawQuery("SELECT * FROM sessions WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) c.toSession() else null
        }

    /** Newest first. */
    fun getSessions(): List<Session> =
        readableDatabase.rawQuery("SELECT * FROM sessions ORDER BY start_time DESC", null).use { c ->
            buildList { while (c.moveToNext()) add(c.toSession()) }
        }

    /** The session currently recording or paused, if any. */
    fun getOpenSession(): Session? =
        readableDatabase.rawQuery(
            "SELECT * FROM sessions WHERE status IN ('active', 'paused') ORDER BY start_time DESC LIMIT 1",
            null,
        ).use { c -> if (c.moveToFirst()) c.toSession() else null }

    fun updateStatus(id: Long, status: SessionStatus, endTime: Long? = null) {
        val values = ContentValues().apply {
            put("status", status.dbValue)
            if (status == SessionStatus.COMPLETED) put("end_time", endTime ?: System.currentTimeMillis())
            if (status == SessionStatus.ACTIVE) putNull("end_time")
        }
        writableDatabase.update("sessions", values, "id = ?", arrayOf(id.toString()))
    }

    fun updateTarget(id: Long, targetDurationSeconds: Int) {
        val values = ContentValues().apply { put("target_duration", targetDurationSeconds) }
        writableDatabase.update("sessions", values, "id = ?", arrayOf(id.toString()))
    }

    fun saveActiveElapsed(id: Long, elapsedMs: Long) {
        val values = ContentValues().apply { put("active_elapsed_ms", elapsedMs) }
        writableDatabase.update("sessions", values, "id = ?", arrayOf(id.toString()))
    }

    /**
     * Atomically claims the turn-back alarm. Returns true only for the call that set the flag,
     * so the alarm sounds exactly once per countdown.
     */
    fun claimTurnBack(id: Long, timestamp: Long): Boolean {
        val values = ContentValues().apply { put("turn_back_triggered_at", timestamp) }
        return writableDatabase.update(
            "sessions",
            values,
            "id = ? AND turn_back_triggered_at IS NULL",
            arrayOf(id.toString()),
        ) > 0
    }

    fun clearTurnBack(id: Long) {
        val values = ContentValues().apply { putNull("turn_back_triggered_at") }
        writableDatabase.update("sessions", values, "id = ?", arrayOf(id.toString()))
    }

    fun deleteSession(id: Long) {
        // Points go with it through ON DELETE CASCADE.
        writableDatabase.delete("sessions", "id = ?", arrayOf(id.toString()))
    }

    // ---------------------------------------------------------------------------------------
    // Points
    // ---------------------------------------------------------------------------------------

    fun insertPoint(sessionId: Long, p: TrackPoint, db: SQLiteDatabase = writableDatabase) {
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("timestamp", p.timestamp)
            put("lat", p.lat)
            put("lng", p.lng)
            put("altitude", p.altitude)
            put("accuracy", p.accuracy)
            put("speed", p.speed)
            put("segment", p.segment)
        }
        db.insertOrThrow("points", null, values)
    }

    /** Highest segment number recorded for a session, or -1 if it has no points. */
    fun maxSegment(sessionId: Long): Int =
        readableDatabase.rawQuery("SELECT MAX(segment) FROM points WHERE session_id = ?", arrayOf(sessionId.toString())).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else -1
        }

    /** (lat, lng) of the most recently recorded point of any session, or null if none. */
    fun lastRecordedPosition(): Pair<Double, Double>? =
        readableDatabase.rawQuery("SELECT lat, lng FROM points ORDER BY timestamp DESC LIMIT 1", null).use { c ->
            if (c.moveToFirst()) c.getDouble(0) to c.getDouble(1) else null
        }

    private fun Cursor.toPoint() =
        TrackPoint(getLong(0), getDouble(1), getDouble(2), getDouble(3), getDouble(4), getDouble(5), getInt(6))

    fun getPoints(sessionId: Long): List<TrackPoint> =
        readableDatabase.rawQuery(
            "SELECT $POINT_COLUMNS FROM points WHERE session_id = ? ORDER BY timestamp ASC",
            arrayOf(sessionId.toString()),
        ).use { c -> buildList { while (c.moveToNext()) add(c.toPoint()) } }

    fun getLastPoint(sessionId: Long): TrackPoint? =
        readableDatabase.rawQuery(
            "SELECT $POINT_COLUMNS FROM points WHERE session_id = ? ORDER BY timestamp DESC LIMIT 1",
            arrayOf(sessionId.toString()),
        ).use { c -> if (c.moveToFirst()) c.toPoint() else null }

    /**
     * Writes a new completed session and its points in one transaction (crop, merge, split).
     * [activeElapsedMs] is the edited track's active time (pauses excluded), not its time span.
     */
    /** Runs [block] in one transaction: nested inserts commit together or not at all. */
    fun <T> inTransaction(block: () -> T): T = writableDatabase.transaction { block() }

    fun insertCompletedSession(template: Session, points: List<TrackPoint>, targetDurationSeconds: Int, activeElapsedMs: Long): Long {
        return writableDatabase.transaction {
            val start = points.firstOrNull()?.timestamp ?: template.startTime
            val end = points.lastOrNull()?.timestamp ?: (template.endTime ?: template.startTime)
            val id = insertSession(
                activity = template.activityType,
                targetDurationSeconds = targetDurationSeconds,
                safetyBufferPct = template.safetyBufferPct,
                startTime = start,
                endTime = end,
                status = SessionStatus.COMPLETED,
                activeElapsedMs = activeElapsedMs,
                db = this,
            )
            points.forEach { insertPoint(id, it, this) }
            id
        }
    }

    private fun Cursor.toSession(): Session {
        fun longOrNull(col: String): Long? = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getLong(it) }
        return Session(
            id = getLong(getColumnIndexOrThrow("id")),
            activityType = ActivityType.fromId(getString(getColumnIndexOrThrow("activity_type"))),
            targetDurationSeconds = getInt(getColumnIndexOrThrow("target_duration")),
            safetyBufferPct = getDouble(getColumnIndexOrThrow("safety_buffer")),
            startTime = getLong(getColumnIndexOrThrow("start_time")),
            endTime = longOrNull("end_time"),
            turnBackTriggeredAt = longOrNull("turn_back_triggered_at"),
            status = SessionStatus.fromDb(getString(getColumnIndexOrThrow("status"))),
            activeElapsedMs = longOrNull("active_elapsed_ms"),
        )
    }
}
