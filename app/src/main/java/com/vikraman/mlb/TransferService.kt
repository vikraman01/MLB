package com.vikraman.mlb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

object TransferState {
    val status = MutableStateFlow("Idle")
}

class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channelId = "mlb_transfers"
    private val notificationId = 4201

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val command = intent ?: return START_NOT_STICKY
        val action = command.action ?: return START_NOT_STICKY
        startForeground(notificationId, notification("Preparing transfer…"))
        scope.launch {
            try {
                val session = SessionVault(this@TransferService).load()
                    ?: error("Import a Telegram session in Settings first.")
                if (!Python.isStarted()) Python.start(AndroidPlatform(applicationContext))
                val module = Python.getInstance().getModule("mlb_android.bridge")
                val raw = when (action) {
                    ACTION_DOWNLOAD -> {
                        val link = command.getStringExtra(EXTRA_LINK) ?: error("Missing Telegram message link.")
                        val destination = command.getStringExtra(EXTRA_DESTINATION) ?: filesDir.absolutePath
                        TransferState.status.value = "Downloading Telegram message…"
                        updateNotification("Downloading from Telegram")
                        module.callAttr("download_telegram_message", session, link, destination).toString()
                    }
                    ACTION_UPLOAD -> {
                        val path = command.getStringExtra(EXTRA_FILE_PATH) ?: error("Missing upload file.")
                        TransferState.status.value = "Uploading to Telegram Saved Messages…"
                        updateNotification("Uploading to Telegram")
                        module.callAttr("upload_to_saved_messages", session, path).toString()
                    }
                    else -> error("Unknown transfer operation.")
                }
                val result = JSONObject(raw)
                if (!result.optBoolean("ok")) error(result.optString("error", "Transfer failed."))
                val summary = if (action == ACTION_DOWNLOAD) {
                    "Downloaded: ${result.optString("file_name")}"
                } else {
                    "Uploaded: ${result.optString("file_name")}"
                }
                TransferState.status.value = summary
                updateNotification(summary)
            } catch (e: Exception) {
                val error = e.message ?: "Transfer failed."
                TransferState.status.value = "Failed: $error"
                updateNotification("Transfer failed")
            } finally {
                withContext(Dispatchers.Main) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "MLB transfers", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(text: String): Notification {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
                .setContentTitle("MLB Manager")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("MLB Manager")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true)
                .build()
        }
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(notificationId, notification(text))
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_DOWNLOAD = "com.vikraman.mlb.DOWNLOAD_TELEGRAM"
        const val ACTION_UPLOAD = "com.vikraman.mlb.UPLOAD_TELEGRAM"
        const val EXTRA_LINK = "link"
        const val EXTRA_DESTINATION = "destination"
        const val EXTRA_FILE_PATH = "file_path"
    }
}
