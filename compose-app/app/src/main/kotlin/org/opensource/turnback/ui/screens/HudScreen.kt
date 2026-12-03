package org.opensource.turnback.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.opensource.turnback.TurnBackApp
import org.opensource.turnback.domain.ReturnPath
import org.opensource.turnback.domain.TurnBackMath
import org.opensource.turnback.map.TrackMap
import org.opensource.turnback.map.rememberMapCamera
import org.opensource.turnback.settings.Settings
import org.opensource.turnback.tracking.LiveTracking
import org.opensource.turnback.ui.Format
import org.opensource.turnback.ui.StatTile

@Composable
fun HudScreen(app: TurnBackApp, onBack: () -> Unit, onFinished: (Long) -> Unit) {
    val live by LiveTracking.state.collectAsState()
    val settings by app.settings.settings.collectAsState(initial = Settings())
    val scope = rememberCoroutineScope()
    val camera = rememberMapCamera(zoom = 16.0)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var confirmFinish by remember { mutableStateOf(false) }
    var acknowledged by rememberSaveable(live.sessionId) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var finishing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    // No open session (it ended elsewhere): leave the HUD. While finishing, onFinished navigates.
    if (live.sessionId == null) {
        if (!finishing) LaunchedEffect(Unit) { onBack() }
        return
    }

    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    LaunchedEffect(live.lastPoint, camera.follow) {
        val p = live.lastPoint ?: return@LaunchedEffect
        if (camera.follow) camera.moveTo(p.lat, p.lng)
    }

    val elapsedMs = live.elapsedMs(now)
    val target = live.targetDurationSeconds
    val outboundLimit = TurnBackMath.outboundLimitSeconds(target, live.safetyBufferPct, live.activity)
    // The outbound prefix can still be filling in (alarm fired before the first fix), so its
    // available length is part of the key; once complete the path stays cached.
    val outboundPoints = live.turnIndex?.let { minOf(live.track.size, it + 1) } ?: 0
    val returnPath = remember(live.sessionId, live.turnIndex, outboundPoints) {
        live.turnIndex?.takeIf { outboundPoints > 0 }?.let { ReturnPath.fromTrack(live.track, it) }
    }
    val remainingMeters = returnPath?.let { path -> live.lastPoint?.let { path.remainingMeters(it.lat, it.lng) } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                TrackMap(
                    tiles = app.tiles,
                    source = settings.tileSource,
                    camera = camera,
                    track = live.track,
                    turnIndex = live.turnIndex,
                    modifier = Modifier.fillMaxSize(),
                )
                Row(
                    Modifier
                        .statusBarsPadding()
                        .padding(12.dp)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    FilledTonalIconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back (keeps recording)") }
                    FilledTonalIconButton(onClick = { camera.follow = true }) { Icon(Icons.Default.MyLocation, contentDescription = "Follow position") }
                }
                if (live.turnBackAlerted && !acknowledged) {
                    TurnBackBanner(
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp, start = 16.dp, end = 16.dp),
                        onAcknowledge = { acknowledged = true },
                    )
                }
            }

            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth()) {
                        StatTile("Time", Format.duration(elapsedMs), Modifier.weight(1f), emphasis = true)
                        StatTile("Distance", Format.distance(live.distanceMeters, settings.imperialUnits), Modifier.weight(1f), emphasis = true)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        if (live.activity.isMotorVehicle || live.activity.isCycling) {
                            StatTile("Speed", Format.speed(live.lastPoint?.speed ?: 0.0, settings.imperialUnits), Modifier.weight(1f))
                        } else {
                            StatTile("Avg pace", Format.pace(live.distanceMeters, elapsedMs, settings.imperialUnits), Modifier.weight(1f))
                        }
                        when {
                            remainingMeters != null -> StatTile("To start", Format.distance(remainingMeters, settings.imperialUnits), Modifier.weight(1f))
                            target > 0 -> StatTile("Turn back in", Format.duration((outboundLimit * 1000 - elapsedMs).coerceAtLeast(0)), Modifier.weight(1f))
                            else -> StatTile("Altitude", Format.elevation(live.lastPoint?.altitude ?: 0.0, settings.imperialUnits), Modifier.weight(1f))
                        }
                    }
                    if (live.turnBackAlerted && target > 0) {
                        Text(
                            "Return leg · ${Format.duration((target * 1000L - elapsedMs).coerceAtLeast(0))} left of the target",
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(live.gpsStatus, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    notice?.let { Text(it, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold) }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                busy = true
                                scope.launch {
                                    notice = null
                                    if (live.isRecording) {
                                        app.controller.pause()
                                    } else if (!app.controller.resume()) {
                                        notice = "Can't resume: precise location permission is off. Allow it in system settings."
                                    }
                                    busy = false
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f).height(56.dp),
                        ) {
                            Icon(if (live.isRecording) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null)
                            Text(if (live.isRecording) "  PAUSE" else "  RESUME", fontWeight = FontWeight.Black)
                        }
                        Button(
                            onClick = { confirmFinish = true },
                            enabled = !busy,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.weight(1f).height(56.dp),
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null)
                            Text("  FINISH", fontWeight = FontWeight.Black)
                        }
                    }
                }
            }
        }
    }

    if (confirmFinish) {
        AlertDialog(
            onDismissRequest = { confirmFinish = false },
            title = { Text("Finish workout?") },
            text = { Text("Recording stops and the activity is saved to your history.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmFinish = false
                    busy = true
                    finishing = true
                    scope.launch {
                        val id = app.controller.finish()
                        busy = false
                        if (id != null) onFinished(id)
                    }
                }) { Text("Finish") }
            },
            dismissButton = { TextButton(onClick = { confirmFinish = false }) { Text("Keep going") } },
        )
    }
}

@Composable
private fun TurnBackBanner(modifier: Modifier, onAcknowledge: () -> Unit) {
    val pulse by rememberInfiniteTransition(label = "turnback").animateFloat(
        initialValue = 1f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
        label = "pulse",
    )
    Box(
        modifier
            .fillMaxWidth()
            .alpha(pulse)
            .background(Color(0xFFDC2626), RoundedCornerShape(12.dp))
            .clickable(onClick = onAcknowledge)
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("TURN BACK NOW", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black)
            Text("Tap to acknowledge", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
        }
    }
}
