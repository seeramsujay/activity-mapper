package org.opensource.turnback.map

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext

/**
 * Disk-first map tile store: memory LRU -> files/tiles/<source>/<z>/<x>/<y>.png -> network.
 *
 * Follows the OpenStreetMap tile usage policy (operations.osmfoundation.org/policies/tiles):
 * a distinct, stable User-Agent naming the app; tiles kept for at least 7 days and then
 * revalidated with If-Modified-Since; at most two concurrent requests for the live map; and
 * bulk downloads only for sources that permit them ([TileSource.allowsBulkDownload]).
 * Responses the server marks as blocked (`x-blocked`) are never cached or shown.
 */
class TileCache(context: Context) {

    companion object {
        /** Stable product identity; the version may change, the name must not. */
        const val USER_AGENT = "TurnBack/2.0 (Android; activity tracker)"
        private const val REVALIDATE_AFTER_MS = 7L * 24 * 60 * 60 * 1000
        const val MAX_TILES_PER_PACK = 3000
        private const val PACK_REQUEST_SPACING_MS = 250L
        private const val TIMEOUT_MS = 10_000
        private const val HTTP_TOO_MANY_REQUESTS = 429
    }

    private val root = File(context.filesDir, "tiles")
    private val memory = object : LruCache<String, ImageBitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val liveRequests = Semaphore(2)
    // One loader per tile at a time: concurrent requests for a key wait and reuse its result.
    private val keyLocks = ConcurrentHashMap<String, Mutex>()

    fun file(source: TileSource, key: TileKey) = File(root, "${source.id}/${key.z}/${key.x}/${key.y}.png")

    fun memoryTile(source: TileSource, key: TileKey): ImageBitmap? = memory.get(cacheKey(source, key))

    /** Tile for the live map: memory, then disk, then (when [allowNetwork]) the provider. */
    suspend fun load(source: TileSource, key: TileKey, allowNetwork: Boolean): ImageBitmap? {
        memory.get(cacheKey(source, key))?.let { return it }
        val lock = keyLocks.getOrPut(cacheKey(source, key)) { Mutex() }
        return lock.withLock {
            // Another caller may have loaded it while this one waited.
            memory.get(cacheKey(source, key)) ?: loadUnlocked(source, key, allowNetwork)
        }
    }

    private suspend fun loadUnlocked(source: TileSource, key: TileKey, allowNetwork: Boolean): ImageBitmap? {
        return withContext(Dispatchers.IO) {
            val f = file(source, key)
            val stale = f.exists() && System.currentTimeMillis() - f.lastModified() > REVALIDATE_AFTER_MS
            val bytes = when {
                f.exists() && !(stale && allowNetwork) -> f.readBytes()
                allowNetwork -> liveRequests.withPermit { download(source, key, ifModifiedSince = if (stale) f.lastModified() else null) }
                    ?: f.takeIf { it.exists() }?.readBytes() // offline or failed: keep showing the cached copy
                else -> null
            }
            bytes?.let { decode(it) }?.also { memory.put(cacheKey(source, key), it) }
        }
    }

    /** Outcome of [downloadPack]: tiles now on disk, and the HTTP code if the server refused more. */
    data class PackResult(val stored: Int, val refusedWithCode: Int? = null)

    /**
     * Downloads every missing tile of [keys] (already capped by the caller) one at a time.
     * Stops at the first 403 or 429: the server has refused or rate-limited us, and continuing
     * would only hammer it. Reports progress as (done, total).
     */
    suspend fun downloadPack(source: TileSource, keys: List<TileKey>, onProgress: (Int, Int) -> Unit): PackResult =
        withContext(Dispatchers.IO) {
            require(source.allowsBulkDownload) { "${source.label} does not allow bulk downloads" }
            var stored = 0
            for ((i, key) in keys.withIndex()) {
                coroutineContext.ensureActive()
                val lock = keyLocks.getOrPut(cacheKey(source, key)) { Mutex() }
                val ok = try {
                    lock.withLock { file(source, key).exists() || download(source, key, failOnRefusal = true) != null }
                } catch (e: TileServerRefused) {
                    return@withContext PackResult(stored, e.code)
                }
                if (ok) stored++
                else delay(PACK_REQUEST_SPACING_MS) // back off a little more after a failure
                onProgress(i + 1, keys.size)
                delay(PACK_REQUEST_SPACING_MS)
            }
            PackResult(stored)
        }

    /** Total bytes and file count of the tile cache. */
    suspend fun usage(): Pair<Long, Int> = withContext(Dispatchers.IO) {
        var bytes = 0L
        var count = 0
        root.walkTopDown().filter { it.isFile }.forEach { bytes += it.length(); count++ }
        bytes to count
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        memory.evictAll()
        root.deleteRecursively()
    }

    /**
     * Fetches one tile and stores it. Returns null on any failure; with [failOnRefusal], a 403 or
     * 429 throws [TileServerRefused] instead so a bulk download can stop.
     */
    private fun download(source: TileSource, key: TileKey, ifModifiedSince: Long? = null, failOnRefusal: Boolean = false): ByteArray? {
        val connection = (URL(source.url(key.z, key.x, key.y)).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", USER_AGENT)
            ifModifiedSince?.let { this.ifModifiedSince = it }
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
        }
        return try {
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                // Still current: restart the 7-day clock and serve the cached copy.
                val f = file(source, key)
                f.setLastModified(System.currentTimeMillis())
                return f.readBytes()
            }
            if (failOnRefusal && (code == HttpURLConnection.HTTP_FORBIDDEN || code == HTTP_TOO_MANY_REQUESTS)) throw TileServerRefused(code)
            if (code != HttpURLConnection.HTTP_OK) return null
            // OSM answers 200 with a "blocked" image and an x-blocked header: never cache that.
            if (connection.getHeaderField("x-blocked") != null) return null
            val bytes = connection.inputStream.use { it.readBytes() }
            if (decode(bytes) == null) return null // not an image (error page, captive portal)
            val f = file(source, key)
            f.parentFile?.mkdirs()
            // Write a unique temp file then rename, so readers never see a partial tile.
            val tmp = File.createTempFile("tile", ".tmp", f.parentFile)
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) {
                tmp.delete()
                return null // not stored: a pack must not count a tile that isn't on disk
            }
            bytes
        } catch (e: TileServerRefused) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun decode(bytes: ByteArray): ImageBitmap? =
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()

    private fun cacheKey(source: TileSource, key: TileKey) = "${source.id}/${key.z}/${key.x}/${key.y}"
}

/** The tile server answered 403 (refused) or 429 (rate limited). */
class TileServerRefused(val code: Int) : Exception("Tile server refused the request (HTTP $code)")
