package org.opensource.turnback.map

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.cos

/** A downloaded offline area: a circle around a centre, at a range of zoom levels. */
@Serializable
data class OfflinePack(
    val id: String,
    val name: String,
    val sourceId: String,
    val centerLat: Double,
    val centerLng: Double,
    val radiusKm: Double,
    val minZoom: Int,
    val maxZoom: Int,
    val tileCount: Int,
    val downloadedAt: Long,
)

/** Plans pack downloads and keeps the list of saved packs in files/offline_packs.json. */
class OfflinePacks(context: Context) {
    private val file = File(context.filesDir, "offline_packs.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    companion object {
        /** Tiles covering a circle of [radiusKm] around a centre, for zooms [minZoom]..[maxZoom]. */
        fun plan(centerLat: Double, centerLng: Double, radiusKm: Double, minZoom: Int, maxZoom: Int): List<TileKey> {
            val dLat = radiusKm / 110.574
            val dLng = radiusKm / (111.320 * cos(centerLat * Math.PI / 180.0)).coerceAtLeast(0.01)
            return (minZoom..maxZoom).flatMap { z ->
                TileMath.tilesInBox(centerLat - dLat, centerLng - dLng, centerLat + dLat, centerLng + dLng, z)
            }
        }

        /** Number of tiles [plan] would return, without building the list (cheap while panning). */
        fun count(centerLat: Double, centerLng: Double, radiusKm: Double, minZoom: Int, maxZoom: Int): Int {
            val dLat = radiusKm / 110.574
            val dLng = radiusKm / (111.320 * cos(centerLat * Math.PI / 180.0)).coerceAtLeast(0.01)
            return (minZoom..maxZoom).sumOf { z ->
                val xs = kotlin.math.abs(TileMath.tileX(centerLng + dLng, z) - TileMath.tileX(centerLng - dLng, z)) + 1
                val ys = kotlin.math.abs(TileMath.tileY(centerLat - dLat, z) - TileMath.tileY(centerLat + dLat, z)) + 1
                xs * ys
            }
        }

        /** Rough download size: ~25 KB per raster tile. */
        fun estimatedMegabytes(tileCount: Int): Double = tileCount * 25.0 / 1024.0
    }

    suspend fun list(): List<OfflinePack> = withContext(Dispatchers.IO) {
        if (!file.exists()) emptyList() else runCatching { json.decodeFromString<List<OfflinePack>>(file.readText()) }.getOrDefault(emptyList())
    }

    // One read-modify-write at a time, so a finishing download and a delete can't lose an entry.
    private val lock = Mutex()

    suspend fun add(pack: OfflinePack) = lock.withLock { save(list() + pack) }

    /** Forgets a pack. Its tiles stay cached (other packs or the live map may use them). */
    suspend fun remove(id: String) = lock.withLock { save(list().filterNot { it.id == id }) }

    /** Forgets every pack. */
    suspend fun clear() = lock.withLock { save(emptyList()) }

    private suspend fun save(packs: List<OfflinePack>) = withContext(Dispatchers.IO) {
        val tmp = File.createTempFile("offline_packs", ".tmp", file.parentFile)
        tmp.writeText(json.encodeToString(packs))
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw java.io.IOException("Could not save offline areas")
        }
    }
}
