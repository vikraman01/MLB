package com.vikraman.mlb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

interface TransferProgressListener {
    fun onProgress(current: Long, total: Long)
    fun isCancelled(): Boolean
}

class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channelId = "mlb_transfers"
    private val notificationId = 4201
    private lateinit var store: TransferTaskStore
    private var processingJob: Job? = null
    @Volatile private var activeTaskId: String? = null
    @Volatile private var activeCancelSignal: AtomicBoolean? = null
    @Volatile private var lastNotificationUpdate = 0L
    @Volatile private var latestStartId = 0

    override fun onCreate() {
        super.onCreate()
        store = TransferTaskStore(this)
        store.recoverInterruptedTasks()
        createChannel()
        refreshTasks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent == null) {
            if (store.hasQueued()) {
                startForeground(notificationId, notification("Resuming queued transfers…"))
                ensureProcessing()
                return START_STICKY
            }
            return START_NOT_STICKY
        }

        startForeground(notificationId, notification("Preparing transfer queue…"))
        when (intent.action) {
            ACTION_DOWNLOAD -> {
                val links = intent.getStringExtra(EXTRA_LINKS)
                    ?.lineSequence()
                    ?.map { it.trim() }
                    ?.filter { it.isNotBlank() }
                    ?.toList()
                    ?: listOf(intent.getStringExtra(EXTRA_LINK)?.trim().orEmpty())
                val destination = intent.getStringExtra(EXTRA_DESTINATION) ?: filesDir.absolutePath
                links.forEach { link ->
                    if (link.isNotBlank()) store.enqueue("DOWNLOAD", link, destination)
                }
            }
            ACTION_UPLOAD -> {
                val path = intent.getStringExtra(EXTRA_FILE_PATH).orEmpty()
                if (path.isNotBlank()) store.enqueue("UPLOAD", path, "")
            }
            ACTION_CANCEL_TASK -> cancelTask(intent.getStringExtra(EXTRA_TASK_ID).orEmpty())
            ACTION_RETRY_TASK -> store.retry(intent.getStringExtra(EXTRA_TASK_ID).orEmpty())
        }
        refreshTasks()
        ensureProcessing()
        return START_STICKY
    }

    private fun ensureProcessing() {
        if (processingJob?.isActive == true) return
        processingJob = scope.launch {
            try {
                while (true) {
                    val task = store.nextQueued() ?: break
                    val cancelSignal = AtomicBoolean(false)
                    activeTaskId = task.id
                    activeCancelSignal = cancelSignal
                    store.updateStatus(task.id, TransferTaskStore.RUNNING, "Starting…")
                    refreshTasks()
                    updateNotification("Starting ${task.action.lowercase()}")

                    try {
                        val result = executeTask(task, cancelSignal)
                        if (!result.optBoolean("ok")) error(result.optString("error", "Transfer failed."))
                        val fileName = result.optString("file_name").takeIf { it.isNotBlank() }
                        if (task.action == "UPLOAD") removeQueuedUploadSource(task.input)
                        val message = if (fileName != null) "Completed: $fileName" else "Completed"
                        store.updateStatus(task.id, TransferTaskStore.SUCCEEDED, message)
                    } catch (error: Exception) {
                        val detail = error.message ?: "Transfer failed."
                        val cancelled = cancelSignal.get() || detail.contains("cancelled by user", ignoreCase = true)
                        store.updateStatus(
                            task.id,
                            if (cancelled) TransferTaskStore.CANCELLED else TransferTaskStore.FAILED,
                            if (cancelled) "Cancelled" else detail
                        )
                    } finally {
                        activeTaskId = null
                        activeCancelSignal = null
                    }
                    refreshTasks()
                }
            } finally {
                withContext(Dispatchers.Main) {
                    processingJob = null
                    refreshTasks()
                    if (store.hasQueued()) {
                        ensureProcessing()
                    } else {
                        // Do not stop the service if a newer start command arrived while
                        // the worker was draining its queue.
                        val stopId = latestStartId
                        if (stopSelfResult(stopId)) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                        } else if (store.hasQueued()) {
                            ensureProcessing()
                        } else {
                            // A newer command may have been a cancel/no-op action.
                            if (stopSelfResult(latestStartId)) {
                                stopForeground(STOP_FOREGROUND_REMOVE)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun executeTask(task: TransferTask, cancelSignal: AtomicBoolean): JSONObject {
        if (!Python.isStarted()) Python.start(AndroidPlatform(applicationContext))
        val module = Python.getInstance().getModule("mlb_android.bridge")
        val listener = object : TransferProgressListener {
            override fun onProgress(current: Long, total: Long) {
                val now = SystemClock.elapsedRealtime()
                store.updateProgress(task.id, current, total, progressText(current, total))
                refreshTasks()
                if (now - lastNotificationUpdate > 900L) {
                    lastNotificationUpdate = now
                    updateNotification("${task.action.lowercase().replaceFirstChar { it.uppercase() }}: ${progressText(current, total)}")
                }
            }

            override fun isCancelled(): Boolean = cancelSignal.get()
        }

        val raw = when (task.action) {
            "DOWNLOAD" -> {
                val target = task.destination.ifBlank { filesDir.absolutePath }
                if (isTelegramMessageLink(task.input)) {
                    val session = SessionVault(this).load()
                        ?: error("Import a Telegram session before downloading private Telegram media.")
                    module.callAttr("download_telegram_message", session, task.input, target, listener).toString()
                } else {
                    module.callAttr("download_direct_url", task.input, target, listener).toString()
                }
            }
            "UPLOAD" -> {
                val session = SessionVault(this).load()
                    ?: error("Import a Telegram session before uploading.")
                module.callAttr("upload_to_saved_messages", session, task.input, listener).toString()
            }
            else -> error("Unsupported transfer type: ${task.action}")
        }
        return JSONObject(raw)
    }

    /** Delete only our own staged source copy after a successful upload. */
    private fun removeQueuedUploadSource(path: String) {
        runCatching {
            val queueDirectory = File(filesDir, "queued_uploads").canonicalFile
            val source = File(path).canonicalFile
            if (source.parentFile == queueDirectory && source.isFile) {
                source.delete()
            }
        }
    }

    private fun isTelegramMessageLink(value: String): Boolean {
        val host = runCatching { Uri.parse(value).host?.lowercase() }.getOrNull() ?: return false
        return host == "t.me" || host.endsWith(".t.me") ||
            host == "telegram.me" || host.endsWith(".telegram.me")
    }

    private fun cancelTask(taskId: String) {
        if (taskId.isBlank()) return
        if (store.cancelQueued(taskId)) {
            refreshTasks()
            return
        }
        if (activeTaskId == taskId) {
            activeCancelSignal?.set(true)
            store.updateStatus(taskId, TransferTaskStore.RUNNING, "Cancelling…")
            refreshTasks()
            updateNotification("Cancelling transfer…")
        }
    }

    private fun refreshTasks() {
        TransferState.publish(store.allTasks())
    }

    private fun progressText(current: Long, total: Long): String {
        val currentText = formatBytes(current)
        return if (total > 0L) "$currentText / ${formatBytes(total)} (${(current * 100L / total).coerceIn(0L, 100L)}%)"
        else "$currentText transferred"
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
        return String.format(java.util.Locale.US, "%.1f %s", amount, units[index])
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "MLB transfers", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(text: String): Notification =
        NotificationCompat.Builder(this, channelId)
            .setContentTitle("MLB Manager")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(notificationId, notification(text))
    }

    override fun onDestroy() {
        // The Python bridge runs synchronously on the IO worker. Avoid closing the
        // database while a cancellation callback could still be writing progress.
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_DOWNLOAD = "com.vikraman.mlb.DOWNLOAD_TELEGRAM"
        const val ACTION_UPLOAD = "com.vikraman.mlb.UPLOAD_TELEGRAM"
        const val ACTION_CANCEL_TASK = "com.vikraman.mlb.CANCEL_TASK"
        const val ACTION_RETRY_TASK = "com.vikraman.mlb.RETRY_TASK"
        const val EXTRA_LINK = "link"
        const val EXTRA_LINKS = "links"
        const val EXTRA_DESTINATION = "destination"
        const val EXTRA_FILE_PATH = "file_path"
        const val EXTRA_TASK_ID = "task_id"
    }
}
