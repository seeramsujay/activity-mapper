package org.opensource.turnback

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.core.content.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.data.SessionStatus
import org.opensource.turnback.data.TrackPoint
import org.opensource.turnback.domain.Geo
import org.opensource.turnback.tracking.LiveTracking
import org.opensource.turnback.tracking.TrackingConfig
import org.opensource.turnback.tracking.TrackingService

/**
 * Start / pause / resume / finish / restore through the real [org.opensource.turnback.tracking.SessionController]
 * and [TrackingService], with the activity in front (a location foreground service may only be
 * started from the foreground). No GPS fixes are needed: these tests are about the clock and the
 * stored state. Uses the app's own database; every session a test creates is deleted afterwards.
 */
@RunWith(AndroidJUnit4::class)
class SessionLifecycleTest {
    @get:Rule val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        *buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray(),
    )

    private val app: TurnBackApp = ApplicationProvider.getApplicationContext()
    private val db get() = app.database
    private val controller get() = app.controller
    private val created = mutableListOf<Long>()
    private lateinit var scenario: ActivityScenario<MainActivity>

    /** Same file and keys as TrackingService's persisted segment (private there). */
    private val servicePrefs get() = app.getSharedPreferences("tracking_service_state", Context.MODE_PRIVATE)

    @Before fun setUp() {
        // Never touch a recording the test didn't create: refuse to run instead of closing it.
        val open = db.getOpenSession()
        assertNull(
            "The app has an open session (#${open?.id}, ${open?.status}). Finish it in the app, then rerun; these tests won't close it.",
            open,
        )
        assertFalse("A recording is running; stop it before running these tests.", TrackingService.isRunning)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        Thread.sleep(500) // let the activity's own restore() (a no-op now) finish
    }

    @After fun tearDown() {
        // Clean up only what this test created.
        runBlocking { if (LiveTracking.state.value.sessionId in created) controller.finish() }
        waitUntil("service stopped") { !TrackingService.isRunning }
        if (servicePrefs.getLong("session_id", -1) in created) servicePrefs.edit(commit = true) { clear() }
        created.forEach { db.deleteSession(it) }
        if (::scenario.isInitialized) scenario.close()
    }

    private fun waitUntil(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for: $what" }
            Thread.sleep(50)
        }
    }

    private fun start(target: Int = 0): Long {
        val id = runBlocking { controller.start(ActivityType.RUN, target, 8.0) }
        assertNotNull("precise location is granted, so start must create a session", id)
        created += id!!
        waitUntil("service running") { TrackingService.isRunning }
        return id
    }

    @Test fun pauseResumeFinishCountOnlyRecordingTime() {
        val id = start()
        assertEquals(SessionStatus.ACTIVE, db.getSession(id)!!.status)
        Thread.sleep(2_000)

        runBlocking { controller.pause() }
        val paused = db.getSession(id)!!
        assertEquals(SessionStatus.PAUSED, paused.status)
        assertNull(paused.endTime)
        assertTrue("saved ${paused.activeElapsedMs}", paused.activeElapsedMs!! in 1_900L..3_000L)
        waitUntil("service stopped") { !TrackingService.isRunning }
        LiveTracking.state.value.let {
            assertFalse(it.isRecording)
            assertEquals("HUD says Paused, not the last GPS state", "Paused", it.gpsStatus)
            assertEquals(it.elapsedMs(), it.elapsedMs(System.currentTimeMillis() + 60_000)) // clock stopped
        }

        Thread.sleep(2_000) // a break: must not count
        assertTrue(runBlocking { controller.resume() })
        assertEquals(SessionStatus.ACTIVE, db.getSession(id)!!.status)
        waitUntil("service running") { TrackingService.isRunning }
        Thread.sleep(1_000)

        assertEquals(id, runBlocking { controller.finish() })
        val done = db.getSession(id)!!
        assertEquals(SessionStatus.COMPLETED, done.status)
        assertNotNull(done.endTime)
        assertTrue("active ${done.activeElapsedMs} excludes the 2 s break", done.activeElapsedMs!! in 2_900L..4_500L)
        assertNull(LiveTracking.state.value.sessionId)
        assertNull(db.getOpenSession())
    }

    @Test fun activeTimeIsSavedWhileRecording() {
        val id = start()
        // Saved every other 3 s tick (~6 s); after 7.5 s at least one save has landed.
        Thread.sleep(7_500)
        val s = db.getSession(id)!!
        assertEquals(SessionStatus.ACTIVE, s.status)
        assertTrue("saved ${s.activeElapsedMs}", (s.activeElapsedMs ?: 0) >= 5_000)
    }

    @Test fun restartResumesFromSavedActiveTimeNotTheWallClock() {
        // A session the service was recording when the process died an hour ago.
        val now = System.currentTimeMillis()
        val id = db.insertSession(ActivityType.RUN, 0, 8.0, now - 2 * 3_600_000L).also { created += it }
        db.saveActiveElapsed(id, 60_000)
        servicePrefs.edit(commit = true) {
            putLong("session_id", id)
            putLong("elapsed_base_ms", 10_000)
            putLong("segment_start_wall_ms", now - 3_600_000L)
            putString("config", TrackingConfig().encode())
        }
        assertTrue(TrackingService.hasPersistedState(app, id))

        runBlocking { controller.restore() }
        waitUntil("service restored") { TrackingService.isRunning && LiveTracking.state.value.sessionId == id }
        val elapsed = LiveTracking.state.value.elapsedMs()
        assertTrue("elapsed $elapsed should continue from 60 s, not include the dead hour", elapsed in 60_000L..65_000L)
        assertTrue(LiveTracking.state.value.isRecording)
    }

    @Test fun restartWithoutPersistedSegmentStartsFromTheDatabaseTotal() {
        val id = db.insertSession(ActivityType.RUN, 0, 8.0, System.currentTimeMillis() - 600_000).also { created += it }
        db.saveActiveElapsed(id, 30_000)
        runBlocking { controller.restore() }
        waitUntil("service started") { TrackingService.isRunning && LiveTracking.state.value.sessionId == id }
        assertTrue(LiveTracking.state.value.elapsedMs() in 30_000L..35_000L)
    }

    @Test fun restoringAPausedSessionLoadsTheHudWithoutRecording() {
        val track = (0..9).map { TrackPoint(1_000_000L + it * 1000L, 10.0 + it * 0.0001, 20.0, 0.0, 5.0, 3.0) }
        val id = db.insertSession(ActivityType.HIKE, 3600, 8.0, track.first().timestamp).also { created += it }
        track.forEach { db.insertPoint(id, it) }
        db.saveActiveElapsed(id, 42_000)
        db.updateStatus(id, SessionStatus.PAUSED)
        db.claimTurnBack(id, track[5].timestamp)

        runBlocking { controller.restore() }
        val live = LiveTracking.state.value
        assertEquals(id, live.sessionId)
        assertFalse(live.isRecording)
        assertEquals("Paused", live.gpsStatus)
        assertEquals(42_000L, live.elapsedMs())
        assertEquals(ActivityType.HIKE, live.activity)
        assertEquals(Geo.trackDistanceMeters(track), live.distanceMeters, 1e-6)
        assertEquals(10, live.track.size)
        assertEquals(5, live.turnIndex)
        Thread.sleep(500)
        assertFalse("a paused session must not start the service", TrackingService.isRunning)
    }

    @Test fun turnBackAlarmIsClaimedOnceAcrossPauseAndResume() {
        // 3 s target -> outbound limit 1 s, so the first 3 s tick fires the alarm.
        val id = start(target = 3)
        // The service stores the claim first, then publishes it: wait for both.
        waitUntil("alarm fired", timeoutMs = 8_000) {
            db.getSession(id)!!.turnBackTriggeredAt != null && LiveTracking.state.value.turnBackAlerted
        }
        val firedAt = db.getSession(id)!!.turnBackTriggeredAt

        runBlocking { controller.pause() }
        waitUntil("service stopped") { !TrackingService.isRunning }
        assertTrue(runBlocking { controller.resume() })
        waitUntil("service running") { TrackingService.isRunning }
        assertTrue("restarted service knows the alarm already fired", LiveTracking.state.value.turnBackAlerted)
        Thread.sleep(4_000) // at least one more tick
        assertEquals(firedAt, db.getSession(id)!!.turnBackTriggeredAt)
    }
}
