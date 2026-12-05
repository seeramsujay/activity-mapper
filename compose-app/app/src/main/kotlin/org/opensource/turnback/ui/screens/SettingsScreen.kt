package org.opensource.turnback.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.opensource.turnback.TurnBackApp
import org.opensource.turnback.map.TileSource
import org.opensource.turnback.settings.Settings
import org.opensource.turnback.ui.ScreenScaffold

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(app: TurnBackApp, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val s by app.settings.settings.collectAsState(initial = Settings())
    var customUrl by remember(s.customTileUrl) { mutableStateOf(s.customTileUrl) }
    // Choosing "Custom server" is a draft until a valid URL is saved; the chips always show the
    // source the map actually uses.
    var editingCustom by remember { mutableStateOf(false) }
    val effectiveId = if (s.tileSource.id.startsWith(TileSource.CUSTOM_ID)) TileSource.CUSTOM_ID else s.tileSource.id
    fun update(transform: (Settings) -> Settings) {
        scope.launch { app.settings.update(transform) }
    }

    ScreenScaffold(title = "Settings", onBack = onBack) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Section("Recording (applies to the next workout)")
            Choice("GPS sampling", listOf(1000, 2000, 5000, 10_000), s.gpsIntervalMs, { "${it / 1000} s" }) { v -> update { it.copy(gpsIntervalMs = v) } }
            Choice("Ignore fixes less accurate than", listOf(20.0, 30.0, 50.0, 100.0), s.maxAccuracyMeters, { "${it.toInt()} m" }) { v -> update { it.copy(maxAccuracyMeters = v) } }
            Choice("Minimum distance between points", listOf(0.0, 2.0, 5.0, 10.0), s.minDistanceMeters, { if (it == 0.0) "Off" else "${it.toInt()} m" }) { v ->
                update { it.copy(minDistanceMeters = v) }
            }

            HorizontalDivider()
            Section("Turn-back alarm")
            Toggle("Alarm sound (not for walks and hikes)", s.audioAlarms) { v -> update { it.copy(audioAlarms = v) } }
            Toggle("Vibration", s.hapticAlarms) { v -> update { it.copy(hapticAlarms = v) } }
            Toggle("Pause music first when riding", s.autoPauseMusic) { v -> update { it.copy(autoPauseMusic = v) } }

            HorizontalDivider()
            Section("Display")
            Toggle("Imperial units (mi, ft)", s.imperialUnits) { v -> update { it.copy(imperialUnits = v) } }
            Choice("Map", TileSource.builtins.map { it.id } + TileSource.CUSTOM_ID, if (editingCustom) TileSource.CUSTOM_ID else effectiveId, { id ->
                TileSource.builtins.firstOrNull { it.id == id }?.label ?: "Custom server"
            }) { v ->
                if (v == TileSource.CUSTOM_ID && !TileSource.isValidTemplate(s.customTileUrl)) {
                    editingCustom = true
                } else {
                    editingCustom = false
                    update { it.copy(tileSourceId = v) }
                }
            }
            if (editingCustom || effectiveId == TileSource.CUSTOM_ID) {
                if (editingCustom) Text("${s.tileSource.label} stays active until a valid URL is saved.")
                OutlinedTextField(
                    value = customUrl,
                    onValueChange = { customUrl = it },
                    label = { Text("Tile URL (https://…/{z}/{x}/{y}.png)") },
                    isError = customUrl.isNotBlank() && !TileSource.isValidTemplate(customUrl.trim()),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            // Capture now: the update runs later, after the field may have changed.
                            val url = customUrl.trim()
                            editingCustom = false
                            update { it.copy(customTileUrl = url, tileSourceId = TileSource.CUSTOM_ID) }
                        },
                        enabled = TileSource.isValidTemplate(customUrl.trim()),
                    ) { Text("Save URL") }
                }
                Text(
                    "Use your own tile server or a provider whose terms allow offline downloads. " +
                        "Offline packs are only available for a custom server: OpenStreetMap's public servers do not permit offline use.",
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                )
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choice(label: String, options: List<T>, selected: T, text: (T) -> String, onSelect: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { o -> FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(text(o)) }) }
        }
    }
}
