package com.vikraman.mlb

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MLBApp() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MLBApp() {
    var tab by remember { mutableIntStateOf(0) }
    var link by remember { mutableStateOf("") }
    val actions = listOf("Mirror to cloud", "Leech to Telegram", "Clone Google Drive", "Check task status", "Cancel task")
    MaterialTheme(colorScheme = lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF315CBB))) {
        Scaffold(
            topBar = { TopAppBar(title = { Text("MLB Manager") }, actions = {
                IconButton(onClick = { tab = 2 }) { Icon(Icons.Default.Settings, contentDescription = "Settings") }
            }) },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(tab == 0, { tab = 0 }, icon = { Icon(Icons.Default.CloudDownload, null) }, label = { Text("Transfer") })
                    NavigationBarItem(tab == 1, { tab = 1 }, icon = { Icon(Icons.Default.Speed, null) }, label = { Text("Tasks") })
                    NavigationBarItem(tab == 2, { tab = 2 }, icon = { Icon(Icons.Default.Settings, null) }, label = { Text("Settings") })
                }
            }
        ) { padding ->
            when (tab) {
                0 -> Column(Modifier.padding(padding).fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("New transfer", style = MaterialTheme.typography.headlineSmall)
                    OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), label = { Text("Paste link or Telegram message link") }, minLines = 3)
                    Text("Choose an action", style = MaterialTheme.typography.titleMedium)
                    actions.forEach { action ->
                        FilledTonalButton(
                            onClick = { /* Telethon command bridge will be connected in the next phase. */ },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            enabled = link.isNotBlank() || action.contains("status", true) || action.contains("cancel", true)
                        ) { Text(action) }
                    }
                    Text("Connect your MLTB bot account in Settings before starting transfers.", style = MaterialTheme.typography.bodySmall)
                }
                1 -> Column(Modifier.padding(padding).fillMaxSize().padding(20.dp)) {
                    Text("Tasks", style = MaterialTheme.typography.headlineSmall)
                    ElevatedCard(Modifier.padding(top = 12.dp)) {
                        Text("No task data yet. Live MLTB status messages will appear here after Telegram is connected.", Modifier.padding(16.dp))
                    }
                }
                else -> Column(Modifier.padding(padding).fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Connection", style = MaterialTheme.typography.headlineSmall)
                    ElevatedCard {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Telegram session", style = MaterialTheme.typography.titleMedium)
                            Text("Import the session JSON. It will be encrypted with Android Keystore and stored only on this device.")
                            OutlinedButton(onClick = { /* Add JSON document picker and encrypted persistence. */ }) { Text("Import session JSON") }
                            Text("Not connected", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Text("Standalone app; no separate application server is planned.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
