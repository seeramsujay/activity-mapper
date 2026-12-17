package org.opensource.turnback.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.launch
import org.opensource.turnback.TurnBackApp
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.domain.TurnBackMath
import org.opensource.turnback.settings.Settings
import org.opensource.turnback.tracking.LiveTracking
import org.opensource.turnback.ui.Format
import org.opensource.turnback.ui.ScreenScaffold

private const val PREFS = "permissions"
private const val BACKGROUND_DISMISSED = "background_location_dismissed"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    app: TurnBackApp,
    onOpenHud: () -> Unit,
    onHistory: () -> Unit,
    onOfflineMaps: () -> Unit,
    onSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val settings by app.settings.settings.collectAsState(initial = Settings())
    val live by LiveTracking.state.collectAsState()

    var activity by remember(settings.lastActivity) { mutableStateOf(settings.lastActivity) }
    var targetMinutes by remember(settings.lastTargetMinutes) { mutableFloatStateOf(settings.lastTargetMinutes.toFloat()) }
    var bufferPct by remember(settings.lastBufferPct) { mutableFloatStateOf(settings.lastBufferPct.toFloat()) }
    var starting by remember { mutableStateOf(false) }

    // "Allow all the time" lets a killed service restart from the background (Android 14).
    // Android 11+ sends the user to a settings page for it, so it is offered from a card on the
    // home screen, never as a surprise prompt when a workout starts.
    var backgroundPrompt by remember { mutableStateOf(shouldOfferBackground(context)) }
    val backgroundLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        backgroundPrompt = shouldOfferBackground(context)
    }

    fun startWorkout() {
        starting = true
        // Capture the choices once: chips stay tappable while the settings write suspends.
        val selected = activity
        val minutes = targetMinutes.toInt()
        val buffer = bufferPct.toDouble()
        scope.launch {
            val target = if (selected == ActivityType.FREE_RUN) 0 else minutes * 60
            app.settings.update { it.copy(lastActivity = selected, lastTargetMinutes = minutes, lastBufferPct = buffer) }
            val id = app.controller.start(selected, target, buffer)
            starting = false
            if (id != null) onOpenHud()
            else snackbar.showSnackbar("Precise location is required to record a workout.")
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        when {
            result[Manifest.permission.ACCESS_FINE_LOCATION] == true -> startWorkout()
            // Approximate fixes are km-scale and fail the accuracy filter: nothing would be recorded.
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true -> scope.launch {
                snackbar.showSnackbar("Recording needs precise location. Tap START again and choose \"Precise\".")
            }
            else -> scope.launch { snackbar.showSnackbar("Location permission is required to record a workout.") }
        }
    }

    ScreenScaffold(
        title = "TurnBack",
        onBack = null,
        snackbar = snackbar,
        actions = {
            IconButton(onClick = onHistory) { Icon(Icons.Default.History, contentDescription = "History") }
            IconButton(onClick = onOfflineMaps) { Icon(Icons.Default.Map, contentDescription = "Offline maps") }
            IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, contentDescription = "Settings") }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (live.sessionId != null) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (live.isRecording) "Workout in progress" else "Workout paused", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text("${live.activity.label} · ${Format.distance(live.distanceMeters, settings.imperialUnits)} · ${Format.duration(live.elapsedMs())}")
                        Button(onClick = onOpenHud, modifier = Modifier.fillMaxWidth()) { Text("Open live view") }
                    }
                }
                return@Column
            }

            if (backgroundPrompt && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Keep recording if Android stops the app", fontWeight = FontWeight.Bold)
                        Text("Choose \"Allow all the time\" for location so a workout resumes by itself if the phone closes TurnBack in the background.")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { backgroundLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }) { Text("Open settings") }
                            OutlinedButton(onClick = {
                                dismissBackground(context)
                                backgroundPrompt = false
                            }) { Text("Not now") }
                        }
                    }
                }
            }

            Text("Activity", fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActivityType.entries.forEach { type ->
                    FilterChip(selected = activity == type, onClick = { activity = type }, label = { Text(type.label) })
                }
            }

            if (activity != ActivityType.FREE_RUN) {
                Text("Target duration: ${targetMinutes.toInt()} min", fontWeight = FontWeight.Bold)
                Slider(value = targetMinutes, onValueChange = { targetMinutes = (it / 5).toInt() * 5f }, valueRange = 10f..240f)
                Text("Safety margin: ${bufferPct.toInt()} %", fontWeight = FontWeight.Bold)
                Slider(value = bufferPct, onValueChange = { bufferPct = it.toInt().toFloat() }, valueRange = 0f..20f)
                val turnAt = TurnBackMath.outboundLimitSeconds(targetMinutes.toInt() * 60, bufferPct.toDouble(), activity)
                Text(
                    "Turn back after ${Format.duration(turnAt * 1000)} of moving time, leaving " +
                        "${Format.duration((targetMinutes.toInt() * 60 - turnAt) * 1000)} for the slower return.",
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                )
            } else {
                Text("No target: record freely and turn back whenever you choose.", color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
            }

            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    if (hasLocation(context)) startWorkout()
                    else permissionLauncher.launch(requiredPermissions())
                },
                enabled = !starting,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Text("  START", fontSize = 20.sp, fontWeight = FontWeight.Black)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onHistory, modifier = Modifier.weight(1f)) { Text("History") }
                OutlinedButton(onClick = onOfflineMaps, modifier = Modifier.weight(1f)) { Text("Offline maps") }
            }
        }
    }
}

private fun requiredPermissions(): Array<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

/** Precise location: approximate-only grants cannot record a track. */
private fun hasLocation(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** Offer "all the time" location once foreground location is granted, until granted or dismissed. */
private fun shouldOfferBackground(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !hasLocation(context)) return false
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED) return false
    return !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(BACKGROUND_DISMISSED, false)
}

private fun dismissBackground(context: Context) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(BACKGROUND_DISMISSED, true) }
}
