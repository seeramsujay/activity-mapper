package org.opensource.turnback

import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.data.SessionStatus
import org.opensource.turnback.tracking.TrackingConfig
import org.opensource.turnback.tracking.TrackingService

/**
 * The tracking service started while location permission is missing (revoked between the
 * controller's check and the start, or before a sticky restart) must stop cleanly. Android
 * crashes the app if a service started with startForegroundService() stops without having
 * called startForeground(), so the service has to go foreground with a type that needs no
 * location permission first.
 *
 * Revoking a permission kills the app process, which is also the test process, so this test
 * can't revoke it itself. It runs only when the permission is already absent, and is skipped
 * otherwise:
 *
 *   adb shell pm revoke com.sujayseeram.turnback.debug android.permission.ACCESS_FINE_LOCATION
 *   adb shell pm revoke com.sujayseeram.turnback.debug android.permission.ACCESS_COARSE_LOCATION
 *   adb shell am instrument -w -e class org.opensource.turnback.NoLocationPermissionTest \
 *       com.sujayseeram.turnback.debug.test/androidx.test.runner.AndroidJUnitRunner
 *
 * A crash shows up as "Process crashed" in the instrumentation output instead of a pass.
 */
@RunWith(AndroidJUnit4::class)
class NoLocationPermissionTest {
    private val app: TurnBackApp = ApplicationProvider.getApplicationContext()
    private val db get() = app.database
    private var sessionId = -1L
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        assumeTrue(
            "Location permission is granted; revoke it with adb to run this test (see the class doc).",
            ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED,
        )
        assertNull("The app has an open session; finish it before running this test.", db.getOpenSession())
        // A foreground service may only be started from the foreground.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        Thread.sleep(500) // the activity's own restore() is a no-op without an open session
    }

    @After fun tearDown() {
        if (sessionId >= 0) db.deleteSession(sessionId)
        scenario?.close()
    }

    @Test fun serviceStartedWithoutLocationPermissionStopsWithoutCrashing() {
        sessionId = db.insertSession(ActivityType.RUN, 0, 8.0, System.currentTimeMillis())
        ContextCompat.startForegroundService(app, TrackingService.startIntent(app, sessionId, 0, TrackingConfig()))

        // Past Android's deadline for calling startForeground() (5-10 s depending on version):
        // a missed or rejected call crashes this process before the wait ends.
        Thread.sleep(12_000)

        assertFalse("the service must not record without location permission", TrackingService.isRunning)
        assertEquals("the session is left for restore() to pause", SessionStatus.ACTIVE, db.getSession(sessionId)!!.status)
        assertEquals(0, db.getPoints(sessionId).size)
    }
}
