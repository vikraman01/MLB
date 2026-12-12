package com.vikraman.mlb

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

data class TransferTask(
    val id: String,
    val action: String,
    val input: String,
    val destination: String,
    val status: String,
    val message: String,
    val currentBytes: Long,
    val totalBytes: Long,
    val createdAt: Long,
    val updatedAt: Long
)

class TransferTaskStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "mlb_transfer_tasks.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE tasks (
                id TEXT PRIMARY KEY,
                action TEXT NOT NULL,
                input TEXT NOT NULL,
                destination TEXT NOT NULL,
                status TEXT NOT NULL,
                message TEXT NOT NULL,
                current_bytes INTEGER NOT NULL DEFAULT 0,
                total_bytes INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX tasks_status_created ON tasks(status, created_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun enqueue(action: String, input: String, destination: String): TransferTask {
        val now = System.currentTimeMillis()
        val task = TransferTask(
            id = UUID.randomUUID().toString(),
            action = action,
            input = input,
            destination = destination,
            status = QUEUED,
            message = "Waiting in queue",
            currentBytes = 0,
            totalBytes = 0,
            createdAt = now,
            updatedAt = now
        )
        writableDatabase.insertOrThrow("tasks", null, task.toValues())
        return task
    }

    fun getTask(id: String): TransferTask? =
        readableDatabase.query("tasks", null, "id = ?", arrayOf(id), null, null, null)
            .use { cursor -> if (cursor.moveToFirst()) cursor.toTask() else null }

    fun allTasks(): List<TransferTask> =
        readableDatabase.query("tasks", null, null, null, null, null, "created_at DESC")
            .use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.toTask())
                }
            }

    fun nextQueued(): TransferTask? =
        readableDatabase.query(
            "tasks", null, "status = ?", arrayOf(QUEUED), null, null, "created_at ASC", "1"
        ).use { cursor -> if (cursor.moveToFirst()) cursor.toTask() else null }

    fun hasQueued(): Boolean =
        readableDatabase.query("tasks", arrayOf("id"), "status = ?", arrayOf(QUEUED), null, null, null)
            .use { it.moveToFirst() }

    fun updateStatus(id: String, status: String, message: String) {
        val values = ContentValues().apply {
            put("status", status)
            put("message", message)
            put("updated_at", System.currentTimeMillis())
            if (status == QUEUED) {
                put("current_bytes", 0L)
                put("total_bytes", 0L)
            }
        }
        writableDatabase.update("tasks", values, "id = ?", arrayOf(id))
    }

    fun updateProgress(id: String, current: Long, total: Long, message: String) {
        val values = ContentValues().apply {
            put("current_bytes", current.coerceAtLeast(0L))
            put("total_bytes", total.coerceAtLeast(0L))
            put("message", message)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("tasks", values, "id = ?", arrayOf(id))
    }

    fun cancelQueued(id: String): Boolean {
        val values = ContentValues().apply {
            put("status", CANCELLED)
            put("message", "Cancelled before starting")
            put("updated_at", System.currentTimeMillis())
        }
        return writableDatabase.update(
            "tasks", values, "id = ? AND status = ?", arrayOf(id, QUEUED)
        ) > 0
    }

    fun retry(id: String): TransferTask? {
        val old = getTask(id) ?: return null
        if (old.status != FAILED && old.status != CANCELLED) return null
        return enqueue(old.action, old.input, old.destination)
    }

    /** Remove terminal task history without touching queued or running transfers. */
    fun clearFinished(): Int = writableDatabase.delete(
        "tasks",
        "status IN (?, ?, ?)",
        arrayOf(SUCCEEDED, FAILED, CANCELLED)
    )

    /** Resume queued work after Android recreates the service/process. */
    fun recoverInterruptedTasks() {
        val values = ContentValues().apply {
            put("status", QUEUED)
            put("message", "Re-queued after an interrupted app session")
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("tasks", values, "status = ?", arrayOf(RUNNING))
    }

    private fun TransferTask.toValues() = ContentValues().apply {
        put("id", id)
        put("action", action)
        put("input", input)
        put("destination", destination)
        put("status", status)
        put("message", message)
        put("current_bytes", currentBytes)
        put("total_bytes", totalBytes)
        put("created_at", createdAt)
        put("updated_at", updatedAt)
    }

    private fun android.database.Cursor.toTask() = TransferTask(
        id = getString(getColumnIndexOrThrow("id")),
        action = getString(getColumnIndexOrThrow("action")),
        input = getString(getColumnIndexOrThrow("input")),
        destination = getString(getColumnIndexOrThrow("destination")),
        status = getString(getColumnIndexOrThrow("status")),
        message = getString(getColumnIndexOrThrow("message")),
        currentBytes = getLong(getColumnIndexOrThrow("current_bytes")),
        totalBytes = getLong(getColumnIndexOrThrow("total_bytes")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        updatedAt = getLong(getColumnIndexOrThrow("updated_at"))
    )

    companion object {
        const val QUEUED = "QUEUED"
        const val RUNNING = "RUNNING"
        const val SUCCEEDED = "SUCCEEDED"
        const val FAILED = "FAILED"
        const val CANCELLED = "CANCELLED"
    }
}

object TransferState {
    val tasks = MutableStateFlow<List<TransferTask>>(emptyList())
    fun publish(items: List<TransferTask>) {
        tasks.value = items
    }
}
