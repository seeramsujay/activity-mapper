package org.opensource.turnback

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import org.opensource.turnback.data.SessionRepository
import org.opensource.turnback.data.TrackDatabase
import org.opensource.turnback.export.Exporter
import org.opensource.turnback.map.OfflinePacks
import org.opensource.turnback.map.TileCache
import org.opensource.turnback.settings.SettingsRepository
import org.opensource.turnback.tracking.SessionController

/** Holds the app's singletons (manual DI: the graph is small). */
class TurnBackApp : Application() {

    companion object {
        const val TRACKING_CHANNEL_ID = "tracking"
    }

    val database by lazy { TrackDatabase(this) }
    val sessions by lazy { SessionRepository(database) }
    val settings by lazy { SettingsRepository(this) }
    val controller by lazy { SessionController(this, database, sessions, settings) }
    val tiles by lazy { TileCache(this) }
    val offlinePacks by lazy { OfflinePacks(this) }
    val exporter by lazy { Exporter(this) }

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            TRACKING_CHANNEL_ID,
            getString(R.string.tracking_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = getString(R.string.tracking_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
}
