package com.speedtester.app

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** What SpeedTester may decide by itself. */
internal class AutomationSettings(private val prefs: SharedPreferences) {
    var automaticServer: Boolean
        get() = prefs.getBoolean("automatic_server", true)
        set(value) = prefs.edit().putBoolean("automatic_server", value).apply()
    var shortOnMetered: Boolean
        get() = prefs.getBoolean("short_on_metered", true)
        set(value) = prefs.edit().putBoolean("short_on_metered", value).apply()
    var askOnMetered: Boolean
        get() = prefs.getBoolean("ask_on_metered", true)
        set(value) = prefs.edit().putBoolean("ask_on_metered", value).apply()
    var testOnOpen: Boolean
        get() = prefs.getBoolean("test_on_open", false)
        set(value) = prefs.edit().putBoolean("test_on_open", value).apply()
}

@Composable
internal fun SpeedAutomationScreen(settings: AutomationSettings, modifier: Modifier = Modifier) {
    var server by remember { mutableStateOf(settings.automaticServer) }
    var short by remember { mutableStateOf(settings.shortOnMetered) }
    var ask by remember { mutableStateOf(settings.askOnMetered) }
    var open by remember { mutableStateOf(settings.testOnOpen) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp)) {
        SwitchRow("Choose the server", "Uses the server that gave you the best results on this network. " +
            "Picking one yourself switches this off.", server) { server = it; settings.automaticServer = it }
        SwitchRow("Shorter tests on mobile data", "Stops as soon as the speed is steady and uses about a third less data.",
            short) { short = it; settings.shortOnMetered = it }
        SwitchRow("Ask before using mobile data", "Shows how much data a test will use.", ask) { ask = it; settings.askOnMetered = it }
        SwitchRow("Test when the app opens", "Only on Wi-Fi without a data limit.", open) { open = it; settings.testOnOpen = it }
        Text("SpeedTester compares each result with your earlier ones on the same network. That happens on this phone.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp))
    }
}

@Composable
private fun SwitchRow(title: String, explanation: String, checked: Boolean, onChange: (Boolean) -> Unit) = ListItem(
    headlineContent = { Text(title) },
    supportingContent = { Text(explanation) },
    trailingContent = { Switch(checked = checked, onCheckedChange = null) },
    modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange),
)

/** Says how a result compares with earlier ones on the same network. */
@Composable
internal fun SpeedInsightCard(findings: List<SpeedInsight.Finding>, modifier: Modifier = Modifier) {
    if (findings.isEmpty()) return
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
                Text("What this means", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            findings.forEach { finding ->
                Text(finding.text, style = MaterialTheme.typography.bodyMedium, color = when (finding.tone) {
                    SpeedInsight.Tone.ATTENTION -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                })
            }
        }
    }
}

@Composable
internal fun MobileDataQuestion(estimateMb: Int?, start: (askAgain: Boolean) -> Unit, cancel: () -> Unit) {
    var stopAsking by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text("Test on mobile data?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(estimateMb?.let { "This test will use about $it MB." }
                    ?: "A test can use a few hundred MB on a fast connection.")
                Row(Modifier.fillMaxWidth().toggleable(stopAsking, role = Role.Checkbox) { stopAsking = it },
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = stopAsking, onCheckedChange = null)
                    Spacer(Modifier.width(10.dp))
                    Text("Don't ask again")
                }
            }
        },
        confirmButton = { TextButton(onClick = { start(!stopAsking) }) { Text("Start test") } },
        dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } },
    )
}
