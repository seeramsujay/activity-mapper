package org.opensource.tracker

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import java.io.File

class MainActivity : FlutterActivity() {

    private val CONTROL_CHANNEL = "org.opensource.tracker/control"
    private val TELEMETRY_CHANNEL = "org.opensource.tracker/telemetry"
    private val PERMISSION_REQUEST_CODE = 1001
    private val BACKGROUND_PERMISSION_REQUEST_CODE = 1002
    private val PREFS_NAME = "turnback_permissions"
    private val PREF_BACKGROUND_ASKED = "background_location_asked"

    private var eventSink: EventChannel.EventSink? = null
    private var pendingStartTrackingCall: (() -> Unit)? = null
    private var pendingResult: MethodChannel.Result? = null

    private fun hasLocationPermissions(): Boolean {
        val fineLocation = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarseLocation = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fineLocation || coarseLocation
    }

    private fun requestRequiredPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!notifGranted) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        ActivityCompat.requestPermissions(this, permissions.toTypedArray(), PERMISSION_REQUEST_CODE)
    }

    /**
     * Asks once for "Allow all the time" location (Android 10+). Tracking itself only needs
     * while-in-use access because the foreground service starts while the app is visible, but
     * a START_STICKY restart after the OS kills the process starts from the background, which
     * Android 14 only allows with background location. Android 11+ requires this to be a
     * separate request after the foreground grant; it is asked once so later workouts start
     * without an extra prompt.
     */
    private fun maybeRequestBackgroundLocation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(PREF_BACKGROUND_ASKED, false)) return
        prefs.edit().putBoolean(PREF_BACKGROUND_ASKED, true).apply()
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
            BACKGROUND_PERMISSION_REQUEST_CODE
        )
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            val locationGranted = hasLocationPermissions()
            if (locationGranted) {
                maybeRequestBackgroundLocation()
                if (pendingStartTrackingCall != null) {
                    pendingStartTrackingCall?.invoke()
                } else {
                    pendingResult?.success(true)
                }
            } else {
                pendingResult?.error("PERMISSION_DENIED", "Location permissions are required for GPS tracking", null)
            }
            pendingStartTrackingCall = null
            pendingResult = null
        }
    }

    private fun dispatchMediaKey(keyCode: Int): Boolean {
        val audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return false
        val downEvent = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
        val upEvent = KeyEvent(KeyEvent.ACTION_UP, keyCode)
        audioManager.dispatchMediaKeyEvent(downEvent)
        audioManager.dispatchMediaKeyEvent(upEvent)
        return true
    }

    private fun setAdaptiveRefreshRate(targetFps: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes.preferredRefreshRate = targetFps
            window.attributes = window.attributes
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            }
            val modes = display?.supportedModes
            if (modes != null) {
                val matchedMode = modes.minByOrNull { kotlin.math.abs(it.refreshRate - targetFps) }
                if (matchedMode != null) {
                    val params = window.attributes
                    params.preferredDisplayModeId = matchedMode.modeId
                    window.attributes = params
                }
            }
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        // MethodChannel: Start/Stop Tracking, Media Control, Sharing, and Hardware Power Management
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CONTROL_CHANNEL).setMethodCallHandler { call, result ->
            when (call.method) {
                "checkPermissions" -> {
                    result.success(hasLocationPermissions())
                }
                "requestPermissions" -> {
                    if (hasLocationPermissions()) {
                        result.success(true)
                    } else {
                        pendingResult?.success(false)
                        pendingResult = result
                        requestRequiredPermissions()
                    }
                }
                "startTracking" -> {
                    val sessionId = call.argument<Int>("sessionId") ?: -1
                    val activityType = call.argument<String>("activityType") ?: "run"
                    val targetDurationSeconds = call.argument<Int>("targetDurationSeconds") ?: 0
                    val safetyBufferPct = call.argument<Double>("safetyBufferPct") ?: 8.0
                    val gpsIntervalMs = call.argument<Int>("gpsIntervalMs") ?: 1000
                    val googleMapsMode = call.argument<Boolean>("googleMapsMode") ?: false
                    val elapsedBaseSeconds = (call.argument<Number>("elapsedBaseSeconds") ?: 0).toLong()
                    val maxAccuracyM = (call.argument<Number>("maxAccuracyM") ?: 50.0).toFloat()
                    val minDistanceM = (call.argument<Number>("minDistanceM") ?: 0.0).toFloat()
                    val audioAlarms = call.argument<Boolean>("audioAlarms") ?: true
                    val hapticAlarms = call.argument<Boolean>("hapticAlarms") ?: true
                    val autoPauseMusic = call.argument<Boolean>("autoPauseMusic") ?: true

                    val startAction = {
                        val serviceIntent = Intent(this, GpsLoggingService::class.java).apply {
                            putExtra("sessionId", sessionId)
                            putExtra("activityType", activityType)
                            putExtra("targetDurationSeconds", targetDurationSeconds)
                            putExtra("safetyBufferPct", safetyBufferPct)
                            putExtra("gpsIntervalMs", gpsIntervalMs)
                            putExtra("googleMapsMode", googleMapsMode)
                            putExtra(GpsLoggingService.EXTRA_ELAPSED_BASE_MS, elapsedBaseSeconds * 1000L)
                            putExtra("maxAccuracyM", maxAccuracyM)
                            putExtra("minDistanceM", minDistanceM)
                            putExtra("audioAlarms", audioAlarms)
                            putExtra("hapticAlarms", hapticAlarms)
                            putExtra("autoPauseMusic", autoPauseMusic)
                        }

                        try {
                            ContextCompat.startForegroundService(this, serviceIntent)
                            result.success(true)
                        } catch (e: Exception) {
                            result.error("SERVICE_START_FAILED", e.message, null)
                        }
                    }

                    if (hasLocationPermissions()) {
                        startAction()
                        // Installs that granted foreground location before this request existed
                        // never reach onRequestPermissionsResult; ask them here (once). Tracking
                        // has already started and does not depend on the answer.
                        maybeRequestBackgroundLocation()
                    } else {
                        pendingStartTrackingCall = startAction
                        pendingResult = result
                        requestRequiredPermissions()
                    }
                }
                "getTrackingState" -> {
                    val service = GpsLoggingService.current
                    if (service != null && GpsLoggingService.isRunning) {
                        result.success(mapOf(
                            "isRunning" to true,
                            "sessionId" to service.sessionId,
                            "elapsedMs" to service.activeElapsedMs(),
                            "turnBackAlerted" to service.turnBackAlerted
                        ))
                    } else {
                        result.success(mapOf("isRunning" to false))
                    }
                }
                "stopTracking" -> {
                    val serviceIntent = Intent(this, GpsLoggingService::class.java)
                    val stopped = stopService(serviceIntent)
                    result.success(stopped)
                }
                "setGoogleMapsMode" -> {
                    val enabled = call.argument<Boolean>("enabled") ?: false
                    val serviceIntent = Intent(this, GpsLoggingService::class.java).apply {
                        action = GpsLoggingService.ACTION_SET_GOOGLE_MAPS_MODE
                        putExtra("googleMapsMode", enabled)
                    }
                    try {
                        startService(serviceIntent)
                        result.success(true)
                    } catch (e: Exception) {
                        result.success(false)
                    }
                }
                "sendMediaAction" -> {
                    val action = call.argument<String>("action") ?: ""
                    val success = when (action) {
                        "play_pause", "toggle" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                        "play" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                        "pause" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
                        "next" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                        "previous" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                        "volume_up" -> {
                            val audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager
                            audioManager?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                            true
                        }
                        "volume_down" -> {
                            val audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager
                            audioManager?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                            true
                        }
                        else -> false
                    }
                    result.success(success)
                }
                "triggerTurnBackAlert" -> {
                    val activityType = call.argument<String>("activityType") ?: "run"
                    TurnBackAlert.fire(
                        this,
                        activityType,
                        audioEnabled = call.argument<Boolean>("audioAlarms") ?: true,
                        hapticsEnabled = call.argument<Boolean>("hapticAlarms") ?: true,
                        autoPauseMusic = call.argument<Boolean>("autoPauseMusic") ?: true
                    )
                    result.success(true)
                }
                "launchMusicApp" -> {
                    val requestedPkg = call.argument<String>("packageName") ?: "in.krosbits.musicolet"
                    var launchIntent = packageManager.getLaunchIntentForPackage(requestedPkg)
                    
                    if (launchIntent == null) {
                        // Fallback 1: Intent for Music category app
                        launchIntent = Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_APP_MUSIC)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                    }

                    if (launchIntent.resolveActivity(packageManager) != null) {
                        startActivity(launchIntent)
                        result.success(true)
                    } else {
                        // Fallback 2: MediaStore music player action
                        try {
                            val mediaIntent = Intent(android.provider.MediaStore.INTENT_ACTION_MUSIC_PLAYER).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            if (mediaIntent.resolveActivity(packageManager) != null) {
                                startActivity(mediaIntent)
                                result.success(true)
                            } else {
                                result.success(false)
                            }
                        } catch (e: Exception) {
                            result.success(false)
                        }
                    }
                }
                "setPowerSaveDisplay" -> {
                    val enable = call.argument<Boolean>("enable") ?: false
                    val targetFps = if (enable) 30f else 0f
                    try {
                        setAdaptiveRefreshRate(targetFps)
                        result.success(true)
                    } catch (e: Exception) {
                        result.success(false)
                    }
                }
                "shareFile" -> {
                    val filePath = call.argument<String>("filePath")
                    val title = call.argument<String>("title") ?: "Share Activity File"
                    if (filePath == null) {
                        result.error("INVALID_PATH", "File path is required", null)
                        return@setMethodCallHandler
                    }
                    val file = File(filePath)
                    if (!file.exists()) {
                        result.error("FILE_NOT_FOUND", "File does not exist: $filePath", null)
                        return@setMethodCallHandler
                    }

                    try {
                        val uri = FileProvider.getUriForFile(
                            this,
                            "${applicationContext.packageName}.fileprovider",
                            file
                        )
                        val mimeType = when {
                            filePath.endsWith(".gpx", ignoreCase = true) -> "application/gpx+xml"
                            filePath.endsWith(".kml", ignoreCase = true) -> "application/vnd.google-earth.kml+xml"
                            filePath.endsWith(".geojson", ignoreCase = true) -> "application/geo+json"
                            filePath.endsWith(".csv", ignoreCase = true) -> "text/csv"
                            filePath.endsWith(".zip", ignoreCase = true) -> "application/zip"
                            else -> "application/octet-stream"
                        }
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = mimeType
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, title)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        val chooser = Intent.createChooser(shareIntent, title).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(chooser)
                        result.success(true)
                    } catch (e: Exception) {
                        result.error("SHARE_FAILED", e.message, null)
                    }
                }
                "saveFileToDownloads" -> {
                    val filePath = call.argument<String>("filePath")
                    if (filePath == null) {
                        result.error("INVALID_PATH", "File path is required", null)
                        return@setMethodCallHandler
                    }
                    val srcFile = File(filePath)
                    if (!srcFile.exists()) {
                        result.error("FILE_NOT_FOUND", "File does not exist: $filePath", null)
                        return@setMethodCallHandler
                    }

                    try {
                        val fileName = srcFile.name
                        val mimeType = when {
                            fileName.endsWith(".gpx", ignoreCase = true) -> "application/gpx+xml"
                            fileName.endsWith(".kml", ignoreCase = true) -> "application/vnd.google-earth.kml+xml"
                            fileName.endsWith(".geojson", ignoreCase = true) -> "application/geo+json"
                            fileName.endsWith(".csv", ignoreCase = true) -> "text/csv"
                            fileName.endsWith(".zip", ignoreCase = true) -> "application/zip"
                            else -> "application/octet-stream"
                        }

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            val contentValues = ContentValues().apply {
                                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/TurnBack")
                            }
                            val resolver = contentResolver
                            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                            if (uri != null) {
                                resolver.openOutputStream(uri)?.use { out ->
                                    srcFile.inputStream().use { input ->
                                        input.copyTo(out)
                                    }
                                }
                                result.success(uri.toString())
                            } else {
                                result.error("INSERT_FAILED", "Failed to create download entry in MediaStore", null)
                            }
                        } else {
                            @Suppress("DEPRECATION")
                            val destDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TurnBack")
                            if (!destDir.exists()) destDir.mkdirs()
                            val destFile = File(destDir, fileName)
                            srcFile.copyTo(destFile, overwrite = true)
                            result.success(destFile.absolutePath)
                        }
                    } catch (e: Exception) {
                        result.error("SAVE_FAILED", e.message, null)
                    }
                }
                "openUrl" -> {
                    val url = call.argument<String>("url")
                    // Only web links: this channel must not become a generic intent launcher.
                    if (url == null || !url.startsWith("https://")) {
                        result.success(false)
                        return@setMethodCallHandler
                    }
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        result.success(true)
                    } catch (e: Exception) {
                        result.success(false)
                    }
                }
                "requestIgnoreBatteryOptimizations" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
                        if (powerManager != null && !powerManager.isIgnoringBatteryOptimizations(packageName)) {
                            try {
                                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                    data = Uri.parse("package:$packageName")
                                }
                                startActivity(intent)
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }
                    }
                    result.success(true)
                }
                else -> result.notImplemented()
            }
        }

        // EventChannel: Real-time location stream back to Flutter HUD
        EventChannel(flutterEngine.dartExecutor.binaryMessenger, TELEMETRY_CHANNEL).setStreamHandler(
            object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    eventSink = events
                    
                    // Bind native telemetry listener
                    GpsLoggingService.telemetryListener = { lat, lng, alt, acc, speed, time, distanceM ->
                        // Ensure we post updates back to the UI thread main looper
                        runOnUiThread {
                            eventSink?.success(mapOf(
                                "lat" to lat,
                                "lng" to lng,
                                "alt" to alt,
                                "altitude" to alt,
                                "acc" to acc.toDouble(),
                                "accuracy" to acc.toDouble(),
                                "speed" to speed.toDouble(),
                                "time" to time,
                                "timestamp" to time,
                                // Drift-filtered distance; the HUD shows this instead of re-summing fixes.
                                "distanceM" to distanceM
                            ))
                        }
                    }
                }

                override fun onCancel(arguments: Any?) {
                    eventSink = null
                    GpsLoggingService.telemetryListener = null
                }
            }
        )
    }
}
