package com.vikraman.mlb

import android.content.Intent
import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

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
    var selectedUploadName by remember { mutableStateOf<String?>(null) }
    var selectedUploadPath by remember { mutableStateOf<String?>(null) }
    var preparingUpload by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var sessionAvailable by remember { mutableStateOf(runCatching { vault.load() != null }.getOrDefault(false)) }
    var notificationPermissionGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        )
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationPermissionGranted = granted
        message = if (granted) "Transfer notifications enabled." else "Notifications are off. Transfers can still run, but progress alerts may be hidden."
    }
    val scope = rememberCoroutineScope()
    val tasks by TransferState.tasks.collectAsState()

    LaunchedEffect(Unit) {
        val savedTasks = withContext(Dispatchers.IO) {
            val store = TransferTaskStore(context)
            try { store.allTasks() } finally { store.close() }
        }
        TransferState.publish(savedTasks)
    }

    val uploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !preparingUpload) {
            preparingUpload = true
            scope.launch {
                val copied = withContext(Dispatchers.IO) {
                    runCatching {
                        val name = context.contentResolver.query(
                            uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
                        )?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getString(0) else null
                        } ?: "upload.bin"
                        val safeName = name.substringAfterLast("/")
                            .replace(Regex("[^A-Za-z0-9._ -]"), "_")
                            .take(140)
                            .ifBlank { "upload.bin" }
                        val target = File(context.filesDir, "queued_uploads").apply { mkdirs() }
                        val file = File(target, UUID.randomUUID().toString() + "_" + safeName)
                        try {
                            val input = context.contentResolver.openInputStream(uri)
                                ?: error("Unable to read the selected file.")
                            input.use { source ->
                                FileOutputStream(file).use { output ->
                                    source.copyTo(output)
                                    output.flush()
                                    output.fd.sync()
                                }
                            }
                        } catch (error: Exception) {
                            file.delete()
                            throw error
                        }
                        file to safeName
                    }
                }
                preparingUpload = false
                if (copied.isSuccess) {
                    selectedUploadPath = copied.getOrThrow().first.absolutePath
                    selectedUploadName = copied.getOrThrow().second
                    message = "Ready to upload: $selectedUploadName"
                } else {
                    message = copied.exceptionOrNull()?.message ?: "File selection failed."
                }
            }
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
                sessionAvailable = true
                message = "Session JSON encrypted and saved on this device."
            } else {
                message = result.exceptionOrNull()?.message ?: "Import failed."
            }
        }
    }

    MaterialTheme(colorScheme = lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF315CBB))) {
        Scaffold(
            topBar = {
                TopAppBar(title = { Text("MLB Manager") }, actions = {
                    IconButton(onClick = { tab = 2 }) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                })
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = tab == 0, onClick = { tab = 0 },
                        icon = { Icon(Icons.Default.CloudDownload, null) }, label = { Text("Transfer") }
                    )
                    NavigationBarItem(
                        selected = tab == 1, onClick = { tab = 1 },
                        icon = { Icon(Icons.Default.Speed, null) }, label = { Text("Tasks") }
                    )
                    NavigationBarItem(
                        selected = tab == 2, onClick = { tab = 2 },
                        icon = { Icon(Icons.Default.Settings, null) }, label = { Text("Settings") }
                    )
                }
            }
        ) { padding ->
            when (tab) {
                0 -> Column(
                    Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text("New transfer", style = MaterialTheme.typography.headlineSmall)
                    OutlinedTextField(
                        value = link,
                        onValueChange = { link = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Telegram message link or direct HTTP(S) URL") },
                        minLines = 2,
                        maxLines = 4
                    )
                    FilledTonalButton(
                        onClick = {
                            val links = link.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
                            val hasInvalidLink = links.any { candidate ->
                                val parsed = android.net.Uri.parse(candidate)
                                (parsed.scheme != "http" && parsed.scheme != "https") || parsed.host.isNullOrBlank()
                            }
                            if (links.isEmpty()) {
                                message = "Enter at least one URL."
                            } else if (hasInvalidLink) {
                                message = "Enter one valid HTTP(S) URL per line."
                            } else {
                                val target = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.absolutePath
                                    ?: context.filesDir.absolutePath + "/downloads"
                                val intent = Intent(context, TransferService::class.java)
                                    .setAction(TransferService.ACTION_DOWNLOAD)
                                    .putExtra(TransferService.EXTRA_LINKS, links.joinToString("\n"))
                                    .putExtra(TransferService.EXTRA_DESTINATION, target)
                                ContextCompat.startForegroundService(context, intent)
                                message = if (links.size == 1) "Download added to the task queue."
                                    else "${links.size} downloads added to the task queue."
                                tab = 1
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        enabled = link.isNotBlank()
                    ) {
                        Text("Download")
                    }
                    Divider()
                    Text("Upload a local file", style = MaterialTheme.typography.titleMedium)
                    Text("Files larger than 1800 MiB are automatically sent as numbered parts.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(
                        onClick = { uploadPicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !preparingUpload
                    ) {
                        Text(if (preparingUpload) "Copying selected file…" else selectedUploadName ?: "Choose file")
                    }
                    FilledTonalButton(
                        onClick = {
                            val path = selectedUploadPath
                            if (path == null) {
                                message = "Choose a file first."
                            } else if (!sessionAvailable) {
                                message = "Import a Telegram session first."
                            } else {
                                val intent = Intent(context, TransferService::class.java)
                                    .setAction(TransferService.ACTION_UPLOAD)
                                    .putExtra(TransferService.EXTRA_FILE_PATH, path)
                                ContextCompat.startForegroundService(context, intent)
                                message = "Upload added to the task queue."
                                tab = 1
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        enabled = selectedUploadPath != null && sessionAvailable && !preparingUpload
                    ) {
                        Text("Upload to Telegram Saved Messages")
                    }
                    if (message.isNotBlank()) {
                        Text(message, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        "Transfers run on this Android device. No separate application server is used.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                1 -> Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Task queue", style = MaterialTheme.typography.headlineSmall)
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("${tasks.count { it.status == TransferTaskStore.QUEUED }} queued", style = MaterialTheme.typography.labelLarge)
                            TextButton(
                                enabled = tasks.any {
                                    it.status == TransferTaskStore.SUCCEEDED ||
                                        it.status == TransferTaskStore.FAILED ||
                                        it.status == TransferTaskStore.CANCELLED
                                },
                                onClick = {
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            val store = TransferTaskStore(context)
                                            try {
                                                val removed = store.clearFinished()
                                                removed to store.allTasks()
                                            } finally {
                                                store.close()
                                            }
                                        }
                                        TransferState.publish(result.second)
                                        message = "${result.first} finished task(s) removed."
                                    }
                                }
                            ) {
                                Text("Clear finished")
                            }
                        }
                    }
                    if (tasks.isEmpty()) {
                        Text("No transfers yet. Start a download or upload from the Transfer tab.")
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(tasks, key = { it.id }) { task ->
                                TransferTaskCard(task)
                            }
                        }
                    }
                }

                else -> Column(
                    Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Connection", style = MaterialTheme.typography.headlineSmall)
                    ElevatedCard {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Telegram session", style = MaterialTheme.typography.titleMedium)
                            Text("Import a Pyrogram/Kurigram JSON session. It is encrypted with an AES key protected by Android Keystore.")
                            OutlinedButton(onClick = { picker.launch(arrayOf("application/json", "text/json", "text/plain")) }) {
                                Text("Import session JSON")
                            }
                            Text(
                                sessionState,
                                color = if (sessionState.startsWith("Not")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelMedium
                            )
                            if (Build.VERSION.SDK_INT >= 33) {
                                Text(
                                    if (notificationPermissionGranted) "Notifications enabled" else "Notifications are disabled; progress notifications may be hidden.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                OutlinedButton(
                                    onClick = {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    },
                                    enabled = !notificationPermissionGranted
                                ) {
                                    Text("Enable transfer notifications")
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    runCatching { vault.clear() }
                                    sessionAvailable = false
                                    sessionState = "Not connected"
                                    message = "Encrypted Telegram session cleared from this device."
                                },
                                enabled = sessionAvailable
                            ) {
                                Text("Remove Telegram session")
                            }
                            FilledTonalButton(
                                onClick = {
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
                                            } else {
                                                message = result.optString("error", "Telegram connection failed.")
                                            }
                                        } else {
                                            message = outcome.exceptionOrNull()?.message ?: "Connection failed."
                                        }
                                    }
                                },
                                enabled = !connecting && sessionAvailable
                            ) {
                                Text(if (connecting) "Connecting…" else "Connect to Telegram")
                            }
                            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("Direct HTTP(S) downloads do not need a Telegram session.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun TransferTaskCard(task: TransferTask) {
    val context = LocalContext.current
    val active = task.status == TransferTaskStore.QUEUED || task.status == TransferTaskStore.RUNNING
    val fraction = if (task.totalBytes > 0L) {
        (task.currentBytes.toFloat() / task.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else null

    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    if (task.action == "UPLOAD") "Telegram upload" else "Download",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(task.status, style = MaterialTheme.typography.labelSmall)
            }
            Text(task.input, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            if (fraction != null) {
                LinearProgressIndicator(progress = fraction, modifier = Modifier.fillMaxWidth())
                Text(
                    "${formatBytes(task.currentBytes)} / ${formatBytes(task.totalBytes)}",
                    style = MaterialTheme.typography.labelSmall
                )
            } else if (task.currentBytes > 0L) {
                Text("${formatBytes(task.currentBytes)} transferred", style = MaterialTheme.typography.labelSmall)
            }
            Text(task.message, style = MaterialTheme.typography.bodySmall)
            if (active || task.status == TransferTaskStore.FAILED || task.status == TransferTaskStore.CANCELLED) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (active) {
                        TextButton(onClick = {
                            val intent = Intent(context, TransferService::class.java)
                                .setAction(TransferService.ACTION_CANCEL_TASK)
                                .putExtra(TransferService.EXTRA_TASK_ID, task.id)
                            ContextCompat.startForegroundService(context, intent)
                        }) {
                            Text("Cancel")
                        }
                    } else {
                        TextButton(onClick = {
                            val intent = Intent(context, TransferService::class.java)
                                .setAction(TransferService.ACTION_RETRY_TASK)
                                .putExtra(TransferService.EXTRA_TASK_ID, task.id)
                            ContextCompat.startForegroundService(context, intent)
                        }) {
                            Text("Retry")
                        }
                    }
                }
            }
        }
    }
}

private fun formatBytes(value: Long): String {
    if (value < 1024L) return "$value B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var amount = value.toDouble()
    var index = -1
    do {
        amount /= 1024.0
        index++
    } while (amount >= 1024.0 && index < units.lastIndex)
    return String.format(Locale.US, "%.1f %s", amount, units[index])
}
