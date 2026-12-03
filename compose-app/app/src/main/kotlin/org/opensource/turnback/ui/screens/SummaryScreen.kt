package org.opensource.turnback.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.opensource.turnback.TurnBackApp
import org.opensource.turnback.data.Session
import org.opensource.turnback.data.SessionStatus
import org.opensource.turnback.data.TrackPoint
import org.opensource.turnback.domain.Geo
import org.opensource.turnback.export.TrackFormats
import org.opensource.turnback.map.TrackMap
import org.opensource.turnback.map.rememberMapCamera
import org.opensource.turnback.settings.Settings
import org.opensource.turnback.ui.Format
import org.opensource.turnback.ui.ScreenScaffold
import org.opensource.turnback.ui.StatTile

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SummaryScreen(app: TurnBackApp, sessionId: Long, onBack: () -> Unit, onEdit: () -> Unit) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val settings by app.settings.settings.collectAsState(initial = Settings())
    var session by remember { mutableStateOf<Session?>(null) }
    var points by remember { mutableStateOf<List<TrackPoint>>(emptyList()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    val camera = rememberMapCamera()

    // Export failures (storage full, no app to share with) show a message; the screen stays usable.
    fun runExport(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                snackbar.showSnackbar("Export failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    LaunchedEffect(sessionId) {
        session = app.sessions.session(sessionId)
        points = app.sessions.points(sessionId)
    }
    val track = remember(points) { points.map { it.lat to it.lng } }
    LaunchedEffect(track, mapSize) {
        camera.follow = false
        camera.fit(track, mapSize, settings.tileSource.maxZoom)
    }

    val s = session
    ScreenScaffold(
        title = s?.let { app.exporter.activityName(it) } ?: "Activity",
        onBack = onBack,
        snackbar = snackbar,
        actions = {
            // A session that is still recording or paused can't be edited or deleted from here.
            val completed = session?.status == SessionStatus.COMPLETED
            IconButton(onClick = onEdit, enabled = completed && points.size >= 2) { Icon(Icons.Default.Edit, contentDescription = "Edit track") }
            IconButton(onClick = { confirmDelete = true }, enabled = completed) { Icon(Icons.Default.Delete, contentDescription = "Delete") }
        },
    ) { padding ->
        if (s == null) return@ScreenScaffold
        val distance = remember(points) { Geo.trackDistanceMeters(points) }
        val elevation = remember(points) { Geo.elevationGainLoss(points.map { it.altitude }) }
        val duration = s.activeElapsedMs ?: ((points.lastOrNull()?.timestamp ?: 0L) - (points.firstOrNull()?.timestamp ?: 0L))
        val maxSpeed = points.maxOfOrNull { it.speed } ?: 0.0

        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            TrackMap(
                tiles = app.tiles,
                source = settings.tileSource,
                camera = camera,
                track = track,
                turnIndex = s.turnBackTriggeredAt?.let { at -> points.indexOfLast { it.timestamp <= at }.takeIf { it >= 0 } },
                modifier = Modifier.fillMaxWidth().height(320.dp).onSizeChanged { mapSize = it },
            )
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    StatTile("Distance", Format.distance(distance, settings.imperialUnits), Modifier.weight(1f), emphasis = true)
                    StatTile("Time", Format.duration(duration), Modifier.weight(1f), emphasis = true)
                }
                Row(Modifier.fillMaxWidth()) {
                    StatTile("Avg pace", Format.pace(distance, duration, settings.imperialUnits), Modifier.weight(1f))
                    StatTile("Max speed", Format.speed(maxSpeed, settings.imperialUnits), Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth()) {
                    StatTile("Climb", Format.elevation(elevation.gain, settings.imperialUnits), Modifier.weight(1f))
                    StatTile("Descent", Format.elevation(elevation.loss, settings.imperialUnits), Modifier.weight(1f))
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Export", fontWeight = FontWeight.Bold)
                Text("Share opens the share sheet; Save copies the file into Downloads/TurnBack.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TrackFormats.Format.entries.forEach { format ->
                        AssistChip(
                            onClick = {
                                runExport {
                                    val file = app.exporter.writeFormat(s, points, format)
                                    app.exporter.share(file, format.mimeType)
                                }
                            },
                            label = { Text("Share ${format.label}") },
                        )
                    }
                    AssistChip(
                        onClick = {
                            runExport {
                                val file = app.exporter.writeZip(s, points)
                                app.exporter.share(file, "application/zip")
                            }
                        },
                        label = { Text("Share all (ZIP)") },
                    )
                    AssistChip(
                        onClick = {
                            runExport {
                                val file = app.exporter.writeFormat(s, points, TrackFormats.Format.GPX)
                                val where = app.exporter.saveToDownloads(file, TrackFormats.Format.GPX.mimeType)
                                snackbar.showSnackbar(where?.let { "Saved to $it" } ?: "Saving needs Android 10+; use Share instead.")
                            }
                        },
                        label = { Text("Save GPX to Downloads") },
                    )
                    AssistChip(
                        onClick = {
                            runExport {
                                val file = app.exporter.writeFormat(s, points, TrackFormats.Format.TCX)
                                val where = app.exporter.saveToDownloads(file, TrackFormats.Format.TCX.mimeType)
                                snackbar.showSnackbar(where?.let { "Saved to $it (upload at strava.com/upload)" } ?: "Saving needs Android 10+; use Share instead.")
                            }
                        },
                        label = { Text("Save TCX for Strava") },
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete activity?") },
            text = { Text("This removes the activity and all its GPS points. It cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        app.sessions.delete(sessionId)
                        onBack()
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}
