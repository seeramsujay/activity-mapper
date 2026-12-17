package org.opensource.turnback.tracking

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.opensource.turnback.settings.Settings

/** Recording settings handed to [TrackingService] (and persisted for sticky restarts). */
@Serializable
data class TrackingConfig(
    val intervalMs: Long = 1000,
    val maxAccuracyMeters: Double = 50.0,
    val minDistanceMeters: Double = 0.0,
    val audioAlarms: Boolean = true,
    val hapticAlarms: Boolean = true,
    val autoPauseMusic: Boolean = true,
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(raw: String?): TrackingConfig =
            raw?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() } ?: TrackingConfig()

        fun from(settings: Settings) = TrackingConfig(
            intervalMs = settings.gpsIntervalMs.toLong(),
            maxAccuracyMeters = settings.maxAccuracyMeters,
            minDistanceMeters = settings.minDistanceMeters,
            audioAlarms = settings.audioAlarms,
            hapticAlarms = settings.hapticAlarms,
            autoPauseMusic = settings.autoPauseMusic,
        )
    }
}
