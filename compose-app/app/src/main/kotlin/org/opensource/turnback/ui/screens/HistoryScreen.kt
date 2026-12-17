package org.opensource.turnback.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.opensource.turnback.TurnBackApp
import org.opensource.turnback.data.SessionStatus
import org.opensource.turnback.data.SessionSummary
import org.opensource.turnback.settings.Settings
import org.opensource.turnback.ui.Format
import org.opensource.turnback.ui.ScreenScaffold
import java.text.DateFormat
import java.util.Date

@Composable
fun HistoryScreen(app: TurnBackApp, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val sessions by app.sessions.sessions.collectAsState(initial = null)
    val settings by app.settings.settings.collectAsState(initial = Settings())

    ScreenScaffold(title = "History", onBack = onBack) { padding ->
        val list = sessions
        when {
            list == null -> Unit
            list.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("No activities yet. Record one from the home screen.")
            }
            else -> LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(list, key = { it.session.id }) { summary ->
                    SessionRow(summary, settings.imperialUnits) { onOpen(summary.session.id) }
                }
            }
        }
    }
}

@Composable
private fun SessionRow(summary: SessionSummary, imperial: Boolean, onClick: () -> Unit) {
    val s = summary.session
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "${s.activityType.label} · ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.startTime))}",
                fontWeight = FontWeight.Bold,
            )
            Text(
                "${Format.distance(summary.distanceMeters, imperial)} · ${Format.duration(summary.durationMs)} · " +
                    Format.pace(summary.distanceMeters, summary.durationMs, imperial),
                fontSize = 15.sp,
            )
            if (s.status != SessionStatus.COMPLETED) {
                Text(if (s.status == SessionStatus.ACTIVE) "Recording" else "Paused", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
        }
    }
}
