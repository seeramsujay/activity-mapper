package org.opensource.turnback.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.map.TileSource

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** User preferences. Defaults match the Flutter app's. */
data class Settings(
    val gpsIntervalMs: Int = 1000,
    val minDistanceMeters: Double = 0.0,
    val maxAccuracyMeters: Double = 50.0,
    val audioAlarms: Boolean = true,
    val hapticAlarms: Boolean = true,
    val autoPauseMusic: Boolean = true,
    val imperialUnits: Boolean = false,
    val tileSourceId: String = TileSource.OSM.id,
    /** `https://…/{z}/{x}/{y}.png` of a server that permits offline prefetching (optional). */
    val customTileUrl: String = "",
    val lastActivity: ActivityType = ActivityType.RUN,
    val lastTargetMinutes: Int = 60,
    val lastBufferPct: Double = 8.0,
) {
    val tileSource: TileSource get() = TileSource.resolve(tileSourceId, customTileUrl)
}

class SettingsRepository(private val context: Context) {

    private object Keys {
        val gpsInterval = intPreferencesKey("gps_interval_ms")
        val minDistance = doublePreferencesKey("min_distance_m")
        val maxAccuracy = doublePreferencesKey("max_accuracy_m")
        val audio = booleanPreferencesKey("audio_alarms")
        val haptics = booleanPreferencesKey("haptic_alarms")
        val autoPauseMusic = booleanPreferencesKey("auto_pause_music")
        val imperial = booleanPreferencesKey("imperial_units")
        val tileSource = stringPreferencesKey("tile_source")
        val customTileUrl = stringPreferencesKey("custom_tile_url")
        val lastActivity = stringPreferencesKey("last_activity")
        val lastTarget = intPreferencesKey("last_target_minutes")
        val lastBuffer = doublePreferencesKey("last_buffer_pct")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { settingsFrom(it) }

    suspend fun current(): Settings = settings.first()

    suspend fun update(transform: (Settings) -> Settings) {
        context.dataStore.edit { p ->
            val s = transform(settingsFrom(p))
            p[Keys.gpsInterval] = s.gpsIntervalMs.coerceIn(1000, 15_000)
            p[Keys.minDistance] = s.minDistanceMeters.coerceIn(0.0, 100.0)
            p[Keys.maxAccuracy] = s.maxAccuracyMeters.coerceIn(5.0, 500.0)
            p[Keys.audio] = s.audioAlarms
            p[Keys.haptics] = s.hapticAlarms
            p[Keys.autoPauseMusic] = s.autoPauseMusic
            p[Keys.imperial] = s.imperialUnits
            p[Keys.tileSource] = s.tileSourceId
            p[Keys.customTileUrl] = s.customTileUrl.trim()
            p[Keys.lastActivity] = s.lastActivity.id
            p[Keys.lastTarget] = s.lastTargetMinutes.coerceIn(5, 24 * 60)
            p[Keys.lastBuffer] = s.lastBufferPct.coerceIn(0.0, 20.0)
        }
    }

    private fun settingsFrom(p: Preferences): Settings {
        val d = Settings()
        return Settings(
            gpsIntervalMs = p[Keys.gpsInterval] ?: d.gpsIntervalMs,
            minDistanceMeters = p[Keys.minDistance] ?: d.minDistanceMeters,
            maxAccuracyMeters = p[Keys.maxAccuracy] ?: d.maxAccuracyMeters,
            audioAlarms = p[Keys.audio] ?: d.audioAlarms,
            hapticAlarms = p[Keys.haptics] ?: d.hapticAlarms,
            autoPauseMusic = p[Keys.autoPauseMusic] ?: d.autoPauseMusic,
            imperialUnits = p[Keys.imperial] ?: d.imperialUnits,
            tileSourceId = p[Keys.tileSource] ?: d.tileSourceId,
            customTileUrl = p[Keys.customTileUrl] ?: d.customTileUrl,
            lastActivity = ActivityType.fromId(p[Keys.lastActivity]),
            lastTargetMinutes = p[Keys.lastTarget] ?: d.lastTargetMinutes,
            lastBufferPct = p[Keys.lastBuffer] ?: d.lastBufferPct,
        )
    }
}
