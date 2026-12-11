package com.vikraman.mlb

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.collectAsState
import android.os.Environment
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MLBApp(SessionVault(this)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MLBApp(vault: SessionVault) {
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var link by remember { mutableStateOf("") }
    var sessionState by remember {
        mutableStateOf(if (runCatching { vault.load() }.getOrNull() != null) "Session imported (encrypted)" else "Not connected")
    }
    var message by remember { mutableStateOf("") }
    var lastDownloadedPath by remember { mutableStateOf<String?>(null) }
    var selectedUploadName by remember { mutableStateOf<String?>(null) }
    var selectedUploadPath by remember { mutableStateOf<String?>(null) }
    var uploading by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val transferState by TransferState.status.collectAsState()

    val uploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val copied = runCatching {
                val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: "upload.bin"
                val target = File(context.cacheDir, "mlb_uploads").apply { mkdirs() }
                val safeName = name.substringAfterLast("/").take(180)
                val file = File(target, safeName)
                context.contentResolver.openInputStream(uri)?.use { input -> FileOutputStream(file).use { output -> input.copyTo(output) } }
                    ?: error("Unable to read the selected file.")
                file
            }
            if (copied.isSuccess) {
                selectedUploadPath = copied.getOrThrow().absolutePath
                selectedUploadName = copied.getOrThrow().name
                message = "Ready to upload: $selectedUploadName"
            } else message = copied.exceptionOrNull()?.message ?: "File selection failed."
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val result = runCatching {
                val json = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("Could not read the selected file.")
                JSONObject(json)
                vault.save(json)
            }
            if (result.isSuccess) {
                sessionState = "Session imported (encrypted)"
                message = "Session JSON encrypted and saved on this device."
            } else {
                message = result.exceptionOrNull()?.message ?: "Import failed."
            }
        }
    }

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
                    FilledTonalButton(
                        onClick = {
                            if (vault.load() == null) {
                                message = "Import a Telegram session first."
                            } else {
                                val target = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.absolutePath
                                    ?: context.filesDir.absolutePath + "/downloads"
                                val intent = android.content.Intent(context, TransferService::class.java)
                                    .setAction(TransferService.ACTION_DOWNLOAD)
                                    .putExtra(TransferService.EXTRA_LINK, link)
                                    .putExtra(TransferService.EXTRA_DESTINATION, target)
                                androidx.core.content.ContextCompat.startForegroundService(context, intent)
                                message = "Telegram download started in background."
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        enabled = link.isNotBlank() && vault.load() != null
                    ) { Text("Download Telegram message") }
                    OutlinedButton(
                        onClick = { uploadPicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(selectedUploadName ?: "Choose local file to upload") }
                    FilledTonalButton(
                        onClick = {
                            val path = selectedUploadPath
                            if (path == null) {
                                message = "Choose a file first."
                            } else {
                                val intent = android.content.Intent(context, TransferService::class.java)
                                    .setAction(TransferService.ACTION_UPLOAD)
                                    .putExtra(TransferService.EXTRA_FILE_PATH, path)
                                androidx.core.content.ContextCompat.startForegroundService(context, intent)
                                message = "Telegram upload started in background."
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        enabled = selectedUploadPath != null && !uploading && vault.load() != null
                    ) { Text(if (uploading) "Uploading…" else "Upload to Saved Messages") }
                    actions.forEach { action ->
                        FilledTonalButton(
                            onClick = { message = "This MLTB module has not yet been ported to the local Android engine." },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            enabled = false
                        ) { Text("$action — not ported yet") }
                    }
                    if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
                    Text("Transfer engine: $transferState", style = MaterialTheme.typography.bodySmall)
                    if (lastDownloadedPath != null) Text("Saved in app Downloads: $lastDownloadedPath", style = MaterialTheme.typography.bodySmall)
                }
                1 -> Column(Modifier.padding(padding).fillMaxSize().padding(20.dp)) {
                    Text("Tasks", style = MaterialTheme.typography.headlineSmall)
                    ElevatedCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Text(transferState, Modifier.padding(16.dp))
                    }
                    ElevatedCard(Modifier.padding(top = 12.dp)) {
                        Text("Live MLTB task monitoring will appear here after Telegram transport is integrated.", Modifier.padding(16.dp))
                    }
                }
                else -> Column(Modifier.padding(padding).fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Connection", style = MaterialTheme.typography.headlineSmall)
                    ElevatedCard {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Telegram session", style = MaterialTheme.typography.titleMedium)
                            Text("Import a JSON session file. Its contents are encrypted using an AES key protected by Android Keystore.")
                            OutlinedButton(onClick = { picker.launch(arrayOf("application/json", "text/json", "text/plain")) }) { Text("Import session JSON") }
                            Text(sessionState, color = if (sessionState.startsWith("Not")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                            FilledTonalButton(onClick = {
                                connecting = true
                                message = "Checking Telegram session on this device…"
                                scope.launch {
                                    val outcome = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val sessionJson = vault.load() ?: error("Import a session JSON first.")
                                            if (!Python.isStarted()) Python.start(AndroidPlatform(context))
                                            Python.getInstance().getModule("mlb_android.bridge")
                                                .callAttr("check_session", sessionJson).toString()
                                        }
                                    }
                                    connecting = false
                                    if (outcome.isSuccess) {
                                        val result = JSONObject(outcome.getOrThrow())
                                        if (result.optBoolean("ok")) {
                                            sessionState = "Connected as @${result.optString("username", "user")}"
                                            message = "Telegram authentication successful."
                                        } else message = result.optString("error", "Telegram connection failed.")
                                    } else message = outcome.exceptionOrNull()?.message ?: "Connection failed."
                                }
                            }, enabled = !connecting && vault.load() != null) { Text(if (connecting) "Connecting…" else "Connect to Telegram") }
                            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("Standalone app; no separate application server is planned.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
