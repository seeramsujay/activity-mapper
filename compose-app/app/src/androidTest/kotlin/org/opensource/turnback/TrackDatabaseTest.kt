package org.opensource.turnback

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.data.SessionRepository
import org.opensource.turnback.data.SessionStatus
import org.opensource.turnback.data.TrackDatabase
import org.opensource.turnback.data.TrackPoint
import org.opensource.turnback.domain.Geo

/** Real SQLite on the device, in a throwaway file (never the app's turnback.db). */
@RunWith(AndroidJUnit4::class)
class TrackDatabaseTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "test-tracks.db"
    private lateinit var db: TrackDatabase
    private lateinit var repo: SessionRepository

    // 61 points, 1 s apart, moving ~11 m per step; segment 1 starts after a 60 s pause at i = 31.
    private val track = (0..60).map { i ->
        val seg = if (i <= 30) 0 else 1
        TrackPoint(1_000_000L + i * 1000L + if (seg == 1) 60_000 else 0, 10.0 + i * 0.0001, 20.0, 100.0 + i, 5.0, 3.0, seg)
    }

    @Before fun open() {
        context.deleteDatabase(name)
        db = TrackDatabase(context, name)
        repo = SessionRepository(db)
    }

    @After fun close() {
        db.close()
        context.deleteDatabase(name)
    }

    private fun recorded(activeMs: Long? = 50_000, points: List<TrackPoint> = track): Long {
        val id = db.insertSession(ActivityType.RUN, 3600, 8.0, points.first().timestamp)
        points.forEach { db.insertPoint(id, it) }
        if (activeMs != null) db.saveActiveElapsed(id, activeMs)
        db.updateStatus(id, SessionStatus.COMPLETED, points.last().timestamp)
        return id
    }

    // --- Sessions ---------------------------------------------------------------------------

    @Test fun sessionRoundTripsWithNullableColumns() {
        val id = db.insertSession(ActivityType.HIKE, 5400, 12.5, 1234L)
        val s = db.getSession(id)!!
        assertEquals(ActivityType.HIKE, s.activityType)
        assertEquals(5400, s.targetDurationSeconds)
        assertEquals(12.5, s.safetyBufferPct, 0.0)
        assertEquals(SessionStatus.ACTIVE, s.status)
        assertNull(s.endTime)
        assertNull(s.turnBackTriggeredAt)
        assertNull(s.activeElapsedMs)
    }

    @Test fun completingSetsEndTimeAndResumingClearsIt() {
        val id = db.insertSession(ActivityType.RUN, 0, 8.0, 1000L)
        db.updateStatus(id, SessionStatus.COMPLETED, 9000L)
        assertEquals(9000L, db.getSession(id)!!.endTime)
        db.updateStatus(id, SessionStatus.ACTIVE)
        assertNull(db.getSession(id)!!.endTime)
        db.updateStatus(id, SessionStatus.PAUSED)
        assertNull(db.getSession(id)!!.endTime)
    }

    @Test fun openSessionIsTheNewestActiveOrPausedOne() {
        assertNull(db.getOpenSession())
        val done = db.insertSession(ActivityType.RUN, 0, 8.0, 3000L).also { db.updateStatus(it, SessionStatus.COMPLETED) }
        val paused = db.insertSession(ActivityType.RUN, 0, 8.0, 2000L).also { db.updateStatus(it, SessionStatus.PAUSED) }
        assertEquals(paused, db.getOpenSession()!!.id)
        val active = db.insertSession(ActivityType.RUN, 0, 8.0, 2500L)
        assertEquals(active, db.getOpenSession()!!.id)
        assertEquals(listOf(done, active, paused), db.getSessions().map { it.id }) // newest first
    }

    @Test fun turnBackIsClaimedExactlyOnceUntilCleared() {
        val id = db.insertSession(ActivityType.RUN, 3600, 8.0, 0L)
        assertTrue(db.claimTurnBack(id, 111L))
        assertFalse(db.claimTurnBack(id, 222L))
        assertEquals(111L, db.getSession(id)!!.turnBackTriggeredAt)
        db.clearTurnBack(id)
        assertTrue(db.claimTurnBack(id, 333L))
    }

    @Test fun deletingASessionDeletesItsPoints() {
        val keep = recorded()
        val gone = recorded()
        db.deleteSession(gone)
        assertNull(db.getSession(gone))
        assertTrue(db.getPoints(gone).isEmpty())
        assertEquals(track.size, db.getPoints(keep).size)
        val orphans = db.readableDatabase.rawQuery("SELECT COUNT(*) FROM points WHERE session_id = ?", arrayOf(gone.toString()))
            .use { it.moveToFirst(); it.getInt(0) }
        assertEquals(0, orphans)
    }

    // --- Points -----------------------------------------------------------------------------

    @Test fun pointsComeBackInTimeOrderWithSegments() {
        val id = db.insertSession(ActivityType.RUN, 0, 8.0, 0L)
        track.shuffled().forEach { db.insertPoint(id, it) }
        assertEquals(track, db.getPoints(id))
        assertEquals(track.last(), db.getLastPoint(id))
    }

    @Test fun maxSegmentIsMinusOneWithoutPoints() {
        val id = db.insertSession(ActivityType.RUN, 0, 8.0, 0L)
        assertEquals(-1, db.maxSegment(id))
        track.forEach { db.insertPoint(id, it) }
        assertEquals(1, db.maxSegment(id))
    }

    @Test fun lastRecordedPositionIsTheNewestPointOfAnySession() {
        assertNull(db.lastRecordedPosition())
        recorded()
        val later = recorded(points = track.map { it.copy(timestamp = it.timestamp + 10_000_000, lat = -33.9, lng = 151.2) })
        assertNotNull(db.getSession(later))
        assertEquals(-33.9 to 151.2, db.lastRecordedPosition())
    }

    // --- Transactions and schema ------------------------------------------------------------

    @Test fun aFailureInsideATransactionLeavesNoSessionsBehind() {
        val source = db.getSession(recorded())!!
        val before = db.getSessions().size
        try {
            db.inTransaction {
                db.insertCompletedSession(source, track.take(10), 60, 9_000)
                db.insertCompletedSession(source, track.drop(10), 60, 9_000)
                error("disk full")
            }
            fail("expected the transaction to throw")
        } catch (_: IllegalStateException) {
        }
        assertEquals(before, db.getSessions().size)
        val points = db.readableDatabase.rawQuery("SELECT COUNT(*) FROM points", null).use { it.moveToFirst(); it.getInt(0) }
        assertEquals(track.size, points)
    }

    @Test fun upgradingFromVersion1PutsOldPointsInSegment0() {
        val legacy = "test-legacy-v1.db"
        context.deleteDatabase(legacy)
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(legacy), null).use { old ->
            old.execSQL(
                "CREATE TABLE sessions (id INTEGER PRIMARY KEY AUTOINCREMENT, activity_type TEXT NOT NULL, target_duration INTEGER NOT NULL, " +
                    "safety_buffer REAL NOT NULL, start_time INTEGER NOT NULL, end_time INTEGER, turn_back_triggered_at INTEGER, " +
                    "status TEXT NOT NULL, active_elapsed_ms INTEGER)",
            )
            old.execSQL(
                "CREATE TABLE points (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id INTEGER NOT NULL, timestamp INTEGER NOT NULL, " +
                    "lat REAL NOT NULL, lng REAL NOT NULL, altitude REAL NOT NULL, accuracy REAL NOT NULL, speed REAL NOT NULL, " +
                    "FOREIGN KEY (session_id) REFERENCES sessions (id) ON DELETE CASCADE)",
            )
            old.execSQL("INSERT INTO sessions VALUES (1, 'walk', 1800, 8.0, 1000, 5000, NULL, 'completed', 4000)")
            old.execSQL("INSERT INTO points (session_id, timestamp, lat, lng, altitude, accuracy, speed) VALUES (1, 1000, 1.0, 2.0, 3.0, 4.0, 1.5)")
            old.execSQL("INSERT INTO points (session_id, timestamp, lat, lng, altitude, accuracy, speed) VALUES (1, 5000, 1.001, 2.0, 3.0, 4.0, 1.5)")
            old.version = 1
        }
        val upgraded = TrackDatabase(context, legacy)
        try {
            val s = upgraded.getSession(1)!!
            assertEquals(ActivityType.WALK, s.activityType)
            assertEquals(4000L, s.activeElapsedMs)
            assertEquals(listOf(0, 0), upgraded.getPoints(1).map { it.segment })
            assertEquals(0, upgraded.maxSegment(1))
        } finally {
            upgraded.close()
            context.deleteDatabase(legacy)
        }
    }

    // --- Repository edits (crop, merge, split) ----------------------------------------------

    @Test fun cropOfTheWholeTrackKeepsRecordedActiveTime() = runBlocking {
        val source = db.getSession(recorded(activeMs = 77_000))!!
        val id = repo.saveCrop(source, 0, track.lastIndex)
        assertEquals(77_000L, db.getSession(id)!!.activeElapsedMs)
    }

    @Test fun partialCropMeasuresItsOwnActiveTimeAndLeavesTheSourceAlone() = runBlocking {
        val sourceId = recorded(activeMs = 77_000)
        val source = db.getSession(sourceId)!!
        val id = repo.saveCrop(source, 25, 35) // crosses the pause between segment 0 and 1
        val crop = db.getSession(id)!!
        assertEquals(SessionStatus.COMPLETED, crop.status)
        assertEquals(9_000L, crop.activeElapsedMs) // 25->30 and 31->35, the 60 s pause excluded
        assertEquals(track[25].timestamp, crop.startTime)
        assertEquals(track[35].timestamp, crop.endTime)
        assertEquals(11, db.getPoints(id).size)
        assertEquals(track, db.getPoints(sourceId))
        assertEquals(77_000L, db.getSession(sourceId)!!.activeElapsedMs)
    }

    @Test fun mergeAddsActiveTimesAndTargets() = runBlocking {
        val a = db.getSession(recorded(activeMs = 30_000, points = track.take(31)))!!
        val b = db.getSession(recorded(activeMs = 20_000, points = track.drop(31)))!!
        val merged = db.getSession(repo.saveMerge(a, b))!!
        assertEquals(50_000L, merged.activeElapsedMs)
        assertEquals(7200, merged.targetDurationSeconds)
        assertEquals(track.size, db.getPoints(merged.id).size)
    }

    @Test fun distanceSplitSavesEveryPartWithItsOwnActiveTime() = runBlocking {
        val source = db.getSession(recorded())!!
        val before = db.getSessions().size
        val ids = repo.saveDistanceSplit(source, 3)
        assertEquals(3, ids.size)
        assertEquals(before + 3, db.getSessions().size)
        val parts = ids.map { db.getPoints(it) }
        ids.zip(parts).forEach { (id, pts) ->
            val s = db.getSession(id)!!
            assertEquals(Geo.activeDurationMs(pts), s.activeElapsedMs)
            assertEquals((s.activeElapsedMs!! / 1000).toInt(), s.targetDurationSeconds)
        }
        assertEquals(Geo.trackDistanceMeters(track), parts.sumOf { Geo.trackDistanceMeters(it) }, 1e-6)
    }

    @Test fun timeSplitUsesTheChunkAsTarget() = runBlocking {
        val source = db.getSession(recorded())!!
        val ids = repo.saveTimeSplit(source, 1)
        assertTrue(ids.size >= 2)
        ids.forEach { assertEquals(60, db.getSession(it)!!.targetDurationSeconds) }
    }

    @Test fun sessionListRefreshesAfterEveryWrite() = runBlocking {
        assertEquals(0, repo.sessions.first().size)
        val id = repo.createSession(ActivityType.RIDE, 0, 8.0)
        val listed = repo.sessions.first()
        assertEquals(listOf(id), listed.map { it.session.id })
        assertEquals(id, repo.openSession.first()!!.id)
        repo.delete(id)
        assertEquals(0, repo.sessions.first().size)
    }
}
