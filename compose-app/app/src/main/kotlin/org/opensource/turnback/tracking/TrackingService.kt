package org.opensource.turnback.tracking

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.location.LocationCompat
import androidx.core.location.altitude.AltitudeConverterCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import org.opensource.turnback.MainActivity
import org.opensource.turnback.TurnBackApp
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.data.SessionStatus
import org.opensource.turnback.data.TrackDatabase
import org.opensource.turnback.data.TrackPoint
import org.opensource.turnback.domain.Geo
import org.opensource.turnback.domain.TurnBackMath
import java.util.Locale

/**
 * Foreground service that records GPS fixes for one session.
 *
 * - Location foreground service + partial wake lock; keeps logging with the screen off.
 * - Accuracy gate, stop detection (slow polling while resting), Kalman smoothing, sea-level
 *   altitude (AndroidX geoid model), minimum-distance filter - all from [TrackingConfig].
 * - Every start opens a new recording segment; distance is measured between stored points of
 *   the same segment, exactly as [Geo.trackDistanceMeters] rebuilds it from the database.
 * - Fires the turn-back alarm from a timer tick too, so it sounds without fresh GPS fixes.
 * - Restart rule: time the process was dead is not active time. The total is saved every ~6 s
 *   and on stop; both Android's sticky restart and [SessionController.restore] resume from that
 *   saved total with a fresh segment clock (and a new recording segment), so they agree on
 *   elapsed time and a restart loses at most a few seconds.
 *
 * Start/stop it through [SessionController], never directly.
 */
class TrackingService : Service() {

    companion object {
        private const val ACTION_START = "org.opensource.turnback.action.START"
        private const val ACTION_RESTORE = "org.opensource.turnback.action.RESTORE"
        private const val EXTRA_SESSION_ID = "session_id"
        private const val EXTRA_ELAPSED_BASE_MS = "elapsed_base_ms"
        private const val EXTRA_CONFIG = "config"
        private const val TAG = "TrackingService"
        private const val NOTIFICATION_ID = 486
        private const val PREFS = "tracking_service_state"

        private const val TICK_MS = 3000L
        // A restart resumes from this saved total, so keep it fresh: one single-row UPDATE per ~6 s.
        private const val SAVE_ELAPSED_EVERY_TICKS = 2
        private const val STATIONARY_FIXES = 5
        private const val STATIONARY_INTERVAL_MS = 10_000L
        // Upper bound for letting an in-flight fix finish on stop (altitude lookup + one insert).
        private const val FIX_DRAIN_TIMEOUT_MS = 2_000L

        fun startIntent(context: Context, sessionId: Long, elapsedBaseMs: Long, config: TrackingConfig): Intent =
            Intent(context, TrackingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SESSION_ID, sessionId)
                putExtra(EXTRA_ELAPSED_BASE_MS, elapsedBaseMs)
                putExtra(EXTRA_CONFIG, config.encode())
            }

        /** Resumes the persisted segment of [sessionId] (same as a sticky restart). */
        fun restoreIntent(context: Context): Intent = Intent(context, TrackingService::class.java).apply { action = ACTION_RESTORE }

        /** True if a persisted, not-yet-stopped segment exists for [sessionId]. */
        fun hasPersistedState(context: Context, sessionId: Long): Boolean =
            context.getSharedPreferences(PREFS, MODE_PRIVATE).getLong("session_id", -1) == sessionId

        @Volatile
        var isRunning = false
            private set
    }

    private lateinit var db: TrackDatabase
    private lateinit var fused: FusedLocationProviderClient
    private val mainHandler = Handler(Looper.getMainLooper())
    // Fixes are processed off the main thread: altitude conversion and database writes block.
    private val fixThread = HandlerThread("TurnBack-GPS").apply { start() }
    private val fixHandler = Handler(fixThread.looper)
    private val kalman = KalmanFilter()
    private var wakeLock: PowerManager.WakeLock? = null
    private var callback: LocationCallback? = null

    @Volatile private var sessionId = -1L
    @Volatile private var activity = ActivityType.RUN
    @Volatile private var targetSeconds = 0
    @Volatile private var bufferPct = TurnBackMath.DEFAULT_BUFFER_PCT
    @Volatile private var config = TrackingConfig()
    @Volatile private var elapsedBaseMs = 0L
    @Volatile private var segmentStartWallMs = 0L
    @Volatile private var segment = 0

    // Fix-thread state
    private var lastFix: Location? = null
    private var lastStored: TrackPoint? = null
    private var lastAltitude = 0.0
    private var restingFixes = 0
    private var stationaryMode = false
    private var ticksSinceSave = 0

    private val tick = object : Runnable {
        override fun run() {
            if (!isRunning) return
            checkTurnBack()
            updateNotification()
            if (++ticksSinceSave >= SAVE_ELAPSED_EVERY_TICKS) {
                ticksSinceSave = 0
                db.saveActiveElapsed(sessionId, activeElapsedMs())
            }
            mainHandler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        db = (application as TurnBackApp).database
        fused = LocationServices.getFusedLocationProviderClient(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService() obliges a startForeground() call before any stopSelf(),
        // or the app crashes. Go foreground first; validate afterwards.
        if (!startInForeground()) {
            clearState()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val restored = if (intent?.action == ACTION_START) {
            sessionId = intent.getLongExtra(EXTRA_SESSION_ID, -1)
            elapsedBaseMs = intent.getLongExtra(EXTRA_ELAPSED_BASE_MS, 0).coerceAtLeast(0)
            config = TrackingConfig.decode(intent.getStringExtra(EXTRA_CONFIG))
            segmentStartWallMs = System.currentTimeMillis()
            true
        } else {
            // ACTION_RESTORE or a START_STICKY restart after the process was killed.
            restoreState()
        }

        val session = if (restored && sessionId >= 0) db.getSession(sessionId) else null
        if (session == null || session.status != SessionStatus.ACTIVE) {
            clearState()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        activity = session.activityType
        targetSeconds = session.targetDurationSeconds
        bufferPct = session.safetyBufferPct
        segment = db.maxSegment(sessionId) + 1
        persistState()
        acquireWakeLock()

        // Rebuild live state from the database, so a restart or reopened HUD shows the whole track.
        val points = db.getPoints(sessionId)
        fixHandler.post {
            // New segment: the first fix after a (re)start adds no distance from the old point.
            lastStored = null
            lastAltitude = points.lastOrNull()?.altitude ?: 0.0
            lastFix = null
            restingFixes = 0
            stationaryMode = false
            kalman.reset()
        }
        val turnIndex = session.turnBackTriggeredAt?.let { at -> points.indexOfLast { it.timestamp <= at }.coerceAtLeast(0) }
        LiveTracking.set(
            LiveState(
                sessionId = sessionId,
                isRecording = true,
                activity = activity,
                targetDurationSeconds = targetSeconds,
                safetyBufferPct = bufferPct,
                elapsedBaseMs = elapsedBaseMs,
                segmentStartWallMs = segmentStartWallMs,
                distanceMeters = Geo.trackDistanceMeters(points),
                track = points.map { it.lat to it.lng },
                lastPoint = points.lastOrNull(),
                turnIndex = turnIndex,
                gpsStatus = "Waiting for GPS",
            ),
        )

        requestUpdates(config.intervalMs)
        isRunning = true
        mainHandler.removeCallbacks(tick)
        mainHandler.postDelayed(tick, TICK_MS)
        return START_STICKY
    }

    override fun onDestroy() {
        val wasRunning = isRunning
        isRunning = false // queued fixes now return at once
        mainHandler.removeCallbacks(tick)
        callback?.let { fused.removeLocationUpdates(it) }
        // quitSafely() does not wait for a fix already being processed. Let it finish (bounded),
        // so no point is stored after the stop and the elapsed time below is final.
        fixThread.quitSafely()
        runCatching { fixThread.join(FIX_DRAIN_TIMEOUT_MS) }
        if (wasRunning && sessionId >= 0) runCatching { db.saveActiveElapsed(sessionId, activeElapsedMs()) }
        wakeLock?.takeIf { it.isHeld }?.release()
        // Explicit stop (pause/finish): don't resurrect this session on a restart.
        clearState()
        if (wasRunning) {
            val elapsed = activeElapsedMs()
            LiveTracking.update { if (it.sessionId == sessionId) it.copy(isRecording = false, segmentStartWallMs = null, elapsedBaseMs = elapsed, gpsStatus = "Paused") else it }
        }
        super.onDestroy()
    }

    fun activeElapsedMs(): Long =
        elapsedBaseMs + if (segmentStartWallMs == 0L) 0 else (System.currentTimeMillis() - segmentStartWallMs).coerceAtLeast(0)

    // -----------------------------------------------------------------------------------------
    // Location
    // -----------------------------------------------------------------------------------------

    @SuppressLint("MissingPermission") // checked in startInForeground()
    private fun requestUpdates(intervalMs: Long) {
        callback?.let { fused.removeLocationUpdates(it) }
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
            .setMinUpdateIntervalMillis(minOf(intervalMs, 1000L))
            .setMinUpdateDistanceMeters(0f)
            .build()
        val cb = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.locations.forEach(::onFix)
            }
        }
        callback = cb
        fused.requestLocationUpdates(request, cb, fixThread.looper)
    }

    /** Runs on the fix thread. */
    private fun onFix(location: Location) {
        if (!isRunning) return
        if (location.hasAccuracy() && location.accuracy > config.maxAccuracyMeters) return

        val prev = lastFix
        val speed = when {
            location.hasSpeed() -> location.speed.toDouble()
            prev != null && location.time > prev.time -> location.distanceTo(prev) / ((location.time - prev.time) / 1000.0)
            else -> 0.0
        }
        lastFix = location

        // Stop detection: poll slowly while resting, return to full rate on the first moving fix.
        restingFixes = if (speed < Geo.RESTING_SPEED_MPS) restingFixes + 1 else 0
        if (!stationaryMode && restingFixes >= STATIONARY_FIXES) {
            stationaryMode = true
            requestUpdates(STATIONARY_INTERVAL_MS)
        } else if (stationaryMode && restingFixes == 0) {
            stationaryMode = false
            requestUpdates(config.intervalMs)
        }

        val (lat, lng) = kalman.filter(location.latitude, location.longitude, location.accuracy.toDouble(), location.time, speed)
        val point = TrackPoint(location.time, lat, lng, seaLevelAltitude(location), location.accuracy.toDouble(), speed, segment)

        val previous = lastStored
        if (previous != null && config.minDistanceMeters > 0 &&
            Geo.distanceMeters(previous.lat, previous.lng, lat, lng) < config.minDistanceMeters
        ) {
            checkTurnBack()
            return
        }

        db.insertPoint(sessionId, point)
        lastStored = point
        val added = previous?.let { Geo.stepMeters(it, point) } ?: 0.0
        // finish() may already have cleared or replaced the live state: never touch another session's.
        LiveTracking.update {
            if (it.sessionId != sessionId) return@update it
            it.copy(
                distanceMeters = it.distanceMeters + added,
                track = it.track + (lat to lng),
                lastPoint = point,
                gpsStatus = if (stationaryMode) "GPS power save (stopped)" else "GPS active",
            )
        }
        checkTurnBack()
    }

    /**
     * Mean-sea-level altitude. Uses the platform value when present, else the AndroidX geoid
     * model (offline, all API levels). Falls back to the previous value when a fix has no altitude.
     */
    private fun seaLevelAltitude(location: Location): Double {
        if (!location.hasAltitude()) return lastAltitude
        if (!LocationCompat.hasMslAltitude(location)) {
            runCatching { AltitudeConverterCompat.addMslAltitudeToLocation(this, location) }
        }
        val altitude = if (LocationCompat.hasMslAltitude(location)) LocationCompat.getMslAltitudeMeters(location) else location.altitude
        lastAltitude = altitude
        return altitude
    }

    // -----------------------------------------------------------------------------------------
    // Turn-back alarm
    // -----------------------------------------------------------------------------------------

    /** Called from both the tick (main thread) and fixes (fix thread). */
    @Synchronized
    private fun checkTurnBack() {
        val live = LiveTracking.state.value
        if (live.sessionId != sessionId || live.turnBackAlerted) return
        if (!TurnBackMath.isTurnBackDue(activeElapsedMs(), targetSeconds, bufferPct, activity)) return
        // The flag is per session in the database: a restarted service never alarms twice.
        val claimed = runCatching { db.claimTurnBack(sessionId, System.currentTimeMillis()) }.getOrElse { return }
        LiveTracking.update { if (it.sessionId != sessionId) it else it.copy(turnIndex = (it.track.size - 1).coerceAtLeast(0)) }
        if (claimed) {
            TurnBackAlert.fire(this, activity, config.audioAlarms, config.hapticAlarms, config.autoPauseMusic)
        }
        updateNotification()
    }

    // -----------------------------------------------------------------------------------------
    // Foreground notification, wake lock, persisted state
    // -----------------------------------------------------------------------------------------

    /**
     * Goes foreground as a location service. Returns false when recording isn't possible: location
     * permission missing (revoked after SessionController checked it, or before a sticky restart)
     * or the location type refused. Even then the service goes foreground, because
     * startForegroundService() obliges a startForeground() call before stopping or Android crashes
     * the app. It uses the short-service type for that, which needs no location permission;
     * Android 14+ refuses a foreground service with no type.
     */
    private fun startInForeground(): Boolean {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        // ServiceCompat passes the location type on API 29+ and omits it on older versions.
        if (granted) {
            val asLocation = runCatching {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            }
            if (asLocation.isSuccess) return true
            Log.w(TAG, "Location foreground service refused", asLocation.exceptionOrNull())
        }
        val fallbackType = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0
        runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fallbackType) }
            .onSuccess { Log.i(TAG, "Can't record (location permission granted: $granted); stopping as a short foreground service") }
            .onFailure { Log.e(TAG, "Could not go foreground before stopping", it) }
        return false
    }

    private fun buildNotification(): Notification {
        val state = LiveTracking.state.value
        val distance = String.format(Locale.US, "%.2f km", state.distanceMeters / 1000.0)
        val elapsed = formatElapsed(activeElapsedMs() / 1000)
        val title = if (state.turnBackAlerted) "TURN BACK · $distance · $elapsed" else "TurnBack · $distance · $elapsed"
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, TurnBackApp.TRACKING_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(if (state.turnBackAlerted) "Return leg · ${state.gpsStatus}" else state.gpsStatus)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }

    private fun updateNotification() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        ) {
            getSystemService(android.app.NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TurnBack::Tracking")
                .apply { setReferenceCounted(false) }
        }
        wakeLock?.takeIf { !it.isHeld }?.acquire(10 * 60 * 60 * 1000L) // 10 h safety cut-off
    }

    private fun persistState() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit {
            putLong("session_id", sessionId)
            putLong("elapsed_base_ms", elapsedBaseMs)
            putLong("segment_start_wall_ms", segmentStartWallMs)
            putString("config", config.encode())
        }
    }

    private fun restoreState(): Boolean {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        sessionId = prefs.getLong("session_id", -1)
        if (sessionId < 0) return false
        // The process may have been dead for a while: that time is not active time. Resume from
        // the last persisted active total (saved every ~6 s and on stop) with a fresh segment
        // clock, the same way a restart already begins a new recording segment.
        val saved = db.getSession(sessionId)?.activeElapsedMs ?: 0L
        elapsedBaseMs = maxOf(saved, prefs.getLong("elapsed_base_ms", 0))
        segmentStartWallMs = System.currentTimeMillis()
        config = TrackingConfig.decode(prefs.getString("config", null))
        return true
    }

    private fun clearState() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit { clear() }
    }

    private fun formatElapsed(totalSeconds: Long): String {
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
    }
}
