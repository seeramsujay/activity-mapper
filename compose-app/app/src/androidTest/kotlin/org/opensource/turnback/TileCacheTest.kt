package org.opensource.turnback

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opensource.turnback.map.TileCache
import org.opensource.turnback.map.TileKey
import org.opensource.turnback.map.TileSource
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/**
 * TileCache against a local HTTPS server (the app only accepts https tile URLs, and cleartext is
 * blocked on modern targets). Each test uses its own source id, so only its own cache folder is
 * touched and removed.
 */
@RunWith(AndroidJUnit4::class)
class TileCacheTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private lateinit var cache: TileCache
    private lateinit var source: TileSource
    private lateinit var defaultFactory: SSLSocketFactory
    private lateinit var defaultVerifier: HostnameVerifier

    private val png: ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun tile() = MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setBody(Buffer().write(png))
    private fun status(code: Int) = MockResponse().setResponseCode(code)
    private val keys = (0 until 4).map { TileKey(12, 2000 + it, 1300) }

    @Before fun setUp() {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
        server.start()
        defaultFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
        defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        HttpsURLConnection.setDefaultSSLSocketFactory(HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build().sslSocketFactory())
        HttpsURLConnection.setDefaultHostnameVerifier { _, _ -> true }

        cache = TileCache(context)
        source = TileSource(
            id = "test-" + UUID.randomUUID(),
            label = "Test server",
            urlTemplate = "https://${server.hostName}:${server.port}/{z}/{x}/{y}.png",
            attribution = "test",
            maxZoom = 19,
            allowsBulkDownload = true,
        )
    }

    @After fun tearDown() {
        HttpsURLConnection.setDefaultSSLSocketFactory(defaultFactory)
        HttpsURLConnection.setDefaultHostnameVerifier(defaultVerifier)
        server.shutdown()
        cache.file(source, keys[0]).parentFile?.parentFile?.parentFile?.deleteRecursively()
    }

    @Test fun packDownloadStopsAtTheFirst429() = runBlocking {
        listOf(tile(), tile(), status(429), tile()).forEach(server::enqueue)
        val result = cache.downloadPack(source, keys) { _, _ -> }
        assertEquals(TileCache.PackResult(stored = 2, refusedWithCode = 429), result)
        assertEquals(3, server.requestCount) // the fourth tile is never requested
        assertTrue(cache.file(source, keys[1]).exists())
        assertFalse(cache.file(source, keys[2]).exists())
    }

    @Test fun packDownloadStopsAtTheFirst403() = runBlocking {
        listOf(status(403), tile()).forEach(server::enqueue)
        assertEquals(TileCache.PackResult(0, 403), cache.downloadPack(source, keys) { _, _ -> })
        assertEquals(1, server.requestCount)
    }

    @Test fun packDownloadSkipsOtherFailuresAndReportsProgress() = runBlocking {
        listOf(tile(), status(500), tile(), tile()).forEach(server::enqueue)
        val progress = mutableListOf<Pair<Int, Int>>()
        val result = cache.downloadPack(source, keys) { done, total -> progress += done to total }
        assertEquals(TileCache.PackResult(3, null), result)
        assertEquals((1..4).map { it to 4 }, progress)
    }

    @Test fun packDownloadDoesNotRefetchTilesOnDisk() = runBlocking {
        repeat(4) { server.enqueue(tile()) }
        cache.downloadPack(source, keys) { _, _ -> }
        val again = cache.downloadPack(source, keys) { _, _ -> }
        assertEquals(TileCache.PackResult(4, null), again)
        assertEquals(4, server.requestCount)
    }

    @Test fun requestsIdentifyTheApp() = runBlocking {
        server.enqueue(tile())
        cache.downloadPack(source, keys.take(1)) { _, _ -> }
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals(TileCache.USER_AGENT, request.getHeader("User-Agent"))
        assertEquals("/12/2000/1300.png", request.path)
    }

    @Test(expected = IllegalArgumentException::class)
    fun bulkDownloadIsRefusedForPublicServers(): Unit = runBlocking {
        cache.downloadPack(TileSource.OSM, keys) { _, _ -> }
    }

    @Test fun blockedTilesAreNeitherShownNorCached() = runBlocking {
        server.enqueue(tile().setHeader("x-blocked", "1"))
        assertNull(cache.load(source, keys[0], allowNetwork = true))
        assertFalse(cache.file(source, keys[0]).exists())
    }

    @Test fun nonImageResponsesAreNotCached() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>captive portal</html>"))
        assertNull(cache.load(source, keys[0], allowNetwork = true))
        assertFalse(cache.file(source, keys[0]).exists())
    }

    @Test fun concurrentLoadsOfOneTileMakeOneRequest() = runBlocking {
        server.enqueue(tile().setBodyDelay(300, TimeUnit.MILLISECONDS))
        repeat(4) { server.enqueue(tile()) } // would be used if the loads did not share
        val results = (1..5).map { async { cache.load(source, keys[0], allowNetwork = true) } }.awaitAll()
        assertTrue(results.all { it != null })
        assertEquals(1, server.requestCount)
    }

    @Test fun offlineLoadOnlyReadsDisk() = runBlocking {
        assertNull(cache.load(source, keys[0], allowNetwork = false))
        assertEquals(0, server.requestCount)
    }

    @Test fun staleTileIsRevalidatedAndKeptOn304() = runBlocking {
        val f = cache.file(source, keys[0]).apply { parentFile!!.mkdirs(); writeBytes(png) }
        val eightDaysAgo = System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000
        f.setLastModified(eightDaysAgo)
        server.enqueue(status(304))
        assertNotNull(cache.load(source, keys[0], allowNetwork = true))
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertNotNull(request.getHeader("If-Modified-Since"))
        assertTrue("7-day clock restarts", f.lastModified() > eightDaysAgo + 24 * 60 * 60 * 1000)
        assertArrayEquals(png, f.readBytes())
    }

    @Test fun staleTileIsStillShownWhenRevalidationFails() = runBlocking {
        val f = cache.file(source, keys[0]).apply { parentFile!!.mkdirs(); writeBytes(png) }
        f.setLastModified(System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000)
        server.enqueue(status(503))
        assertNotNull(cache.load(source, keys[0], allowNetwork = true))
    }
}
