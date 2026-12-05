package org.opensource.turnback.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.opensource.turnback.TurnBackApp
import org.opensource.turnback.map.OfflinePack
import org.opensource.turnback.map.OfflinePacks
import org.opensource.turnback.map.TileCache
import org.opensource.turnback.map.TrackMap
import org.opensource.turnback.map.rememberMapCamera
import org.opensource.turnback.settings.Settings
import org.opensource.turnback.tracking.LiveTracking
import org.opensource.turnback.ui.ScreenScaffold
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private val RADII_KM = listOf(1.0, 2.0, 5.0, 10.0, 20.0)

/**
 * Download map tiles for use without signal. Pan the map so the crosshair sits on the area,
 * pick a radius, and download. Packs are capped at [TileCache.MAX_TILES_PER_PACK] tiles.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfflineMapsScreen(app: TurnBackApp, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val settings by app.settings.settings.collectAsState(initial = Settings())
    val live by LiveTracking.state.collectAsState()
    val start = live.lastPoint
    val camera = rememberMapCamera(lat = start?.lat ?: 20.0, lng = start?.lng ?: 0.0, zoom = if (start != null) 13.0 else 2.0)

    var radiusKm by remember { mutableStateOf(5.0) }
    var maxZoom by remember { mutableIntStateOf(16) }
    var name by remember { mutableStateOf("") }
    var packs by remember { mutableStateOf<List<OfflinePack>>(emptyList()) }
    var usage by remember { mutableStateOf(0L to 0) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    // True while "Delete all cached tiles" runs: a download started then could lose its tiles.
    var clearing by remember { mutableStateOf(false) }

    suspend fun refresh() {
        packs = app.offlinePacks.list()
        usage = app.tiles.usage()
    }
    LaunchedEffect(Unit) {
        camera.follow = false
        // Not recording: start where the user last recorded instead of the world view.
        if (start == null) {
            app.sessions.lastRecordedPosition()?.let { (lat, lng) ->
                camera.moveTo(lat, lng)
                camera.zoom = 13.0
            }
        }
        refresh()
    }

    val source = settings.tileSource
    val minZoom = 10
    val effectiveMax = maxZoom.coerceAtMost(source.maxZoom)
    val tileCount = OfflinePacks.count(camera.centerLat, camera.centerLng, radiusKm, minZoom, effectiveMax)
    val tooBig = tileCount > TileCache.MAX_TILES_PER_PACK

    ScreenScaffold(title = "Offline maps", onBack = onBack, snackbar = snackbar) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().height(300.dp)) {
                TrackMap(tiles = app.tiles, source = source, camera = camera, track = emptyList(), modifier = Modifier.fillMaxSize())
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(18.dp)
                        .border(3.dp, Color(0xFFDC2626), CircleShape),
                )
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!source.allowsBulkDownload) {
                    Text(
                        "${source.label} does not permit downloading maps for offline use. Tiles you view are still cached " +
                            "and keep working without signal. To download whole areas, set a custom tile server that allows " +
                            "it in Settings > Map.",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text("Area around the crosshair", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RADII_KM.forEach { r -> FilterChip(selected = radiusKm == r, onClick = { radiusKm = r }, label = { Text("${r.toInt()} km") }) }
                }
                Text("Detail (max zoom)", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(14, 15, 16, 17).filter { it <= source.maxZoom }.forEach { z ->
                        FilterChip(selected = maxZoom == z, onClick = { maxZoom = z }, label = { Text("z$z") })
                    }
                }
                Text(
                    String.format(Locale.US, "%d tiles · about %.0f MB · %s", tileCount, OfflinePacks.estimatedMegabytes(tileCount), source.label),
                    color = if (tooBig) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                if (tooBig) Text("Too large: pick a smaller radius or less detail (limit ${TileCache.MAX_TILES_PER_PACK} tiles, per the map provider's usage policy).")
                OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, label = { Text("Name (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                val current = progress
                if (current != null) {
                    LinearProgressIndicator(progress = { current.first / current.second.toFloat().coerceAtLeast(1f) }, modifier = Modifier.fillMaxWidth())
                    Text("Downloading ${current.first} / ${current.second}")
                    OutlinedButton(onClick = { job?.cancel() }, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
                } else {
                    Button(
                        enabled = !tooBig && tileCount > 0 && source.allowsBulkDownload && !clearing,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        onClick = {
                            val centerLat = camera.centerLat
                            val centerLng = camera.centerLng
                            val keys = OfflinePacks.plan(centerLat, centerLng, radiusKm, minZoom, effectiveMax)
                            job = scope.launch {
                                progress = 0 to keys.size
                                var message: String
                                try {
                                    val result = app.tiles.downloadPack(source, keys) { done, total -> progress = done to total }
                                    val stored = result.stored
                                    val refused = result.refusedWithCode?.let { code ->
                                        if (code == 429) "The tile server is rate-limiting downloads (HTTP 429). Try again later."
                                        else "The tile server refused bulk downloads (HTTP 403)."
                                    }
                                    if (stored == 0) {
                                        message = refused ?: "Nothing downloaded. Check the connection and try again."
                                    } else {
                                        app.offlinePacks.add(
                                            OfflinePack(
                                                id = UUID.randomUUID().toString(),
                                                name = name.ifBlank { String.format(Locale.US, "%.3f, %.3f", centerLat, centerLng) },
                                                sourceId = source.id,
                                                centerLat = centerLat,
                                                centerLng = centerLng,
                                                radiusKm = radiusKm,
                                                minZoom = minZoom,
                                                maxZoom = effectiveMax,
                                                tileCount = stored,
                                                downloadedAt = System.currentTimeMillis(),
                                            ),
                                        )
                                        message = when {
                                            refused != null -> "$refused Saved $stored of ${keys.size} tiles."
                                            stored < keys.size -> "Saved $stored of ${keys.size} tiles (some failed)."
                                            else -> "Offline area saved."
                                        }
                                    }
                                } catch (e: IOException) {
                                    // Tiles are on disk; only the area list couldn't be written. A retry
                                    // skips the stored tiles. (CancellationException is not caught.)
                                    message = "Downloaded the tiles but couldn't save the area: ${e.message ?: "storage error"}. Try again."
                                } finally {
                                    // Runs on Cancel too; NonCancellable lets refresh() finish so the
                                    // tiles fetched so far show up in the usage line right away.
                                    withContext(NonCancellable) {
                                        progress = null
                                        refresh()
                                    }
                                }
                                // Shown after the screen is updated (showSnackbar waits until dismissed).
                                val msg = message
                                scope.launch { snackbar.showSnackbar(msg) }
                            }
                        },
                    ) { Text("Download area") }
                }

                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Saved areas", fontWeight = FontWeight.Bold)
                if (packs.isEmpty()) Text("None yet.")
                packs.forEach { pack ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(pack.name, fontWeight = FontWeight.Bold)
                            Text(
                                "${pack.radiusKm.toInt()} km · z${pack.minZoom}-${pack.maxZoom} · ${pack.tileCount} tiles · " +
                                    DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(pack.downloadedAt)),
                            )
                        }
                        OutlinedButton(onClick = {
                            camera.moveTo(pack.centerLat, pack.centerLng)
                            camera.zoom = 13.0
                        }) { Text("Show") }
                        IconButton(onClick = { scope.launch { app.offlinePacks.remove(pack.id); refresh() } }) {
                            Icon(Icons.Default.Delete, contentDescription = "Forget area")
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(String.format(Locale.US, "Tile cache: %d tiles, %.1f MB", usage.second, usage.first / 1_048_576.0))
                OutlinedButton(
                    onClick = { confirmClear = true },
                    enabled = progress == null && !clearing,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Delete all cached tiles") }
                if (confirmClear) {
                    AlertDialog(
                        onDismissRequest = { confirmClear = false },
                        title = { Text("Delete all cached tiles?") },
                        text = { Text("This removes every cached tile and every saved offline area. Maps will need a connection until areas are downloaded again.") },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmClear = false
                                clearing = true
                                scope.launch {
                                    try {
                                        app.tiles.clear()
                                        app.offlinePacks.clear()
                                    } finally {
                                        withContext(NonCancellable) { refresh() }
                                        clearing = false
                                    }
                                }
                            }) { Text("Delete") }
                        },
                        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
                    )
                }
            }
        }
    }
}
