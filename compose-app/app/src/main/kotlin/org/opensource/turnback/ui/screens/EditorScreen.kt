package org.opensource.turnback.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.opensource.turnback.TurnBackApp
import org.opensource.turnback.data.Session
import org.opensource.turnback.data.SessionStatus
import org.opensource.turnback.data.TrackPoint
import org.opensource.turnback.data.croppedActiveMs
import org.opensource.turnback.domain.Geo
import org.opensource.turnback.domain.TrackEditor
import org.opensource.turnback.map.TrackMap
import org.opensource.turnback.map.rememberMapCamera
import org.opensource.turnback.settings.Settings
import org.opensource.turnback.ui.Format
import org.opensource.turnback.ui.ScreenScaffold
import org.opensource.turnback.ui.StatTile
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private val TABS = listOf("Crop", "Merge", "Split distance", "Split time")

/**
 * Post-run edits. Every operation saves new completed session(s); the original is kept.
 * [onSaved] receives the new session id (or null when several were created).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(app: TurnBackApp, sessionId: Long, onBack: () -> Unit, onSaved: (Long?) -> Unit) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val settings by app.settings.settings.collectAsState(initial = Settings())
    var session by remember { mutableStateOf<Session?>(null) }
    var points by remember { mutableStateOf<List<TrackPoint>>(emptyList()) }
    var tab by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(sessionId) {
        session = app.sessions.session(sessionId)
        points = app.sessions.points(sessionId)
    }

    val s = session
    ScreenScaffold(title = "Edit track", onBack = onBack, snackbar = snackbar) { padding ->
        if (s == null || points.size < 2) return@ScreenScaffold
        Column(Modifier.fillMaxSize().padding(padding)) {
            PrimaryTabRow(selectedTabIndex = tab) {
                TABS.forEachIndexed { i, title -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title) }) }
            }
            fun save(block: suspend () -> Long?) {
                saving = true
                scope.launch {
                    val id = runCatching { block() }
                    saving = false
                    id.onSuccess(onSaved).onFailure { snackbar.showSnackbar("Could not save: ${it.message}") }
                }
            }
            when (tab) {
                0 -> CropTab(app, s, points, settings, saving) { start, end -> save { app.sessions.saveCrop(s, start, end) } }
                1 -> MergeTab(app, s, settings, saving) { other -> save { app.sessions.saveMerge(s, other) } }
                2 -> ChoiceTab(
                    description = "Split into parts of equal moving distance. Each part becomes its own activity.",
                    options = listOf(2, 3, 4, 5, 6),
                    label = { "$it parts" },
                    action = { "Split into $it parts" },
                    preview = { n ->
                        TrackEditor.splitByDistance(points, n).joinToString(" · ") { Format.distance(Geo.trackDistanceMeters(it), settings.imperialUnits) }
                    },
                    saving = saving,
                ) { n -> save { app.sessions.saveDistanceSplit(s, n).singleOrNull() } }
                else -> ChoiceTab(
                    description = "Split into fixed-length time windows from the start. Each window becomes its own activity.",
                    options = listOf(5, 10, 15, 20, 30, 60),
                    label = { "$it min" },
                    action = { "Split every $it min" },
                    preview = { m -> "${TrackEditor.splitByTime(points, m * 60_000L).size} activities" },
                    saving = saving,
                ) { m -> save { app.sessions.saveTimeSplit(s, m).singleOrNull() } }
            }
        }
    }
}

@Composable
private fun CropTab(app: TurnBackApp, session: Session, points: List<TrackPoint>, settings: Settings, saving: Boolean, onSave: (Int, Int) -> Unit) {
    var range by remember { mutableStateOf(0f..points.lastIndex.toFloat()) }
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    val camera = rememberMapCamera()
    val track = remember(points) { points.map { it.lat to it.lng } }
    LaunchedEffect(mapSize) {
        camera.follow = false
        camera.fit(track, mapSize, settings.tileSource.maxZoom)
    }
    val start = range.start.roundToInt()
    val end = range.endInclusive.roundToInt()
    val selection = remember(start, end) { TrackEditor.crop(points, start, end) }

    Column(Modifier.fillMaxSize()) {
        TrackMap(
            tiles = app.tiles,
            source = settings.tileSource,
            camera = camera,
            track = track,
            highlight = start..end,
            modifier = Modifier.fillMaxWidth().weight(1f).onSizeChanged { mapSize = it },
        )
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth()) {
                StatTile("Distance", Format.distance(Geo.trackDistanceMeters(selection), settings.imperialUnits), Modifier.weight(1f))
                StatTile("Time", Format.duration(croppedActiveMs(session, points.size, selection)), Modifier.weight(1f))
                StatTile("Points", selection.size.toString(), Modifier.weight(1f))
            }
            RangeSlider(value = range, onValueChange = { range = it }, valueRange = 0f..points.lastIndex.toFloat())
            Button(
                onClick = { onSave(start, end) },
                enabled = !saving && end > start && (start > 0 || end < points.lastIndex),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Save cropped activity") }
            Text("The original ${session.activityType.label.lowercase()} is kept.", modifier = Modifier.align(Alignment.CenterHorizontally))
        }
    }
}

@Composable
private fun MergeTab(app: TurnBackApp, session: Session, settings: Settings, saving: Boolean, onSave: (Session) -> Unit) {
    val all by app.sessions.sessions.collectAsState(initial = emptyList())
    val others = all.filter { it.session.id != session.id && it.session.status == SessionStatus.COMPLETED && it.pointCount > 0 }
    var selected by remember { mutableStateOf<Session?>(null) }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Merge with another activity. Points are combined in time order into a new activity.")
        LazyColumn(Modifier.weight(1f)) {
            items(others, key = { it.session.id }) { summary ->
                Row(
                    Modifier.fillMaxWidth().clickable { selected = summary.session }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected?.id == summary.session.id, onClick = { selected = summary.session })
                    Column {
                        Text(
                            "${summary.session.activityType.label} · " +
                                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(summary.session.startTime)),
                            fontWeight = FontWeight.Bold,
                        )
                        Text("${Format.distance(summary.distanceMeters, settings.imperialUnits)} · ${Format.duration(summary.durationMs)}")
                    }
                }
            }
        }
        Button(
            onClick = { selected?.let(onSave) },
            enabled = !saving && selected != null,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text("Merge into a new activity") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceTab(
    description: String,
    options: List<Int>,
    label: (Int) -> String,
    action: (Int) -> String,
    preview: (Int) -> String,
    saving: Boolean,
    onSave: (Int) -> Unit,
) {
    var choice by remember { mutableIntStateOf(options.first()) }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(description)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { o -> FilterChip(selected = choice == o, onClick = { choice = o }, label = { Text(label(o)) }) }
        }
        Text(preview(choice), fontWeight = FontWeight.Bold)
        Button(onClick = { onSave(choice) }, enabled = !saving, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(action(choice)) }
    }
}
