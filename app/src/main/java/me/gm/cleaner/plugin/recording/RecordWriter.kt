package me.gm.cleaner.plugin.recording

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import me.gm.cleaner.plugin.dao.MediaProviderRecordDatabase
import me.gm.cleaner.plugin.util.L
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** All SQL opening, migration, persistence, pruning and close operations share this worker. */
class RecordWriter(
    private val database: MediaProviderRecordDatabase,
    private val file: File,
    initiallyEnabled: Boolean,
    private val changed: () -> Unit,
) {
    private val buffer = RecordBuffer(initiallyEnabled)
    private val thread = HandlerThread("MediaRecordWriter").also { it.start() }
    private val handler = Handler(thread.looper)
    private var store: RecordStore? = null
    @Volatile private var closed = false
    @Volatile var ready = false
        private set
    @Volatile var statusJson = "{\"state\":\"starting\"}"
        private set
    @Volatile private var writable = false
    val enabled get() = !closed && ready && writable && buffer.enabled
    private var lastNotification = 0L


    fun query(packageName: String, table: Int, filtered: Boolean, now: Long): RecordBuffer.Ticket? =
        if (enabled) buffer.query(packageName, table, filtered, now) else null

    fun offer(record: MediaProviderRecord, ticket: RecordBuffer.Ticket? = null) {
        if (!enabled) return
        synchronized(buffer) {
            if (!buffer.offer(record, ticket)) return
            if (!closed) scheduler.schedule(buffer.hasPending(), buffer.hasPriorityPending() || buffer.hasBacklog())
        }
    }

    private val flush: Runnable = Runnable { runFlush() }
    private val scheduler = FlushScheduler(
        postDelayed = { runnable, delay -> handler.postDelayed(runnable, delay) },
        removeCallbacks = { runnable -> handler.removeCallbacks(runnable) },
        task = flush,
    )

    private fun runFlush() {
        val batch = synchronized(buffer) {
            scheduler.onRunStart()
            if (!closed && ready) buffer.drain() else emptyList()
        }
        if (!closed && ready) {
            try {
                if (buffer.enabled && batch.isNotEmpty()) {
                    if (store!!.append(batch, System.currentTimeMillis())) signalChange()
                    else {
                        buffer.noteDropped(batch.sumOf { it.eventCount.toLong() })
                        writable = false
                        handler.removeCallbacks(maintenanceTask)
                        handler.post(maintenanceTask)
                    }
                }
            } catch (failure: Exception) {
                // Never retry an uncertain commit: retrying could inflate event counts.
                buffer.noteDropped(batch.sumOf { it.eventCount.toLong() })
                writable = false
                handler.removeCallbacks(maintenanceTask)
                handler.post(maintenanceTask)
                L.e("Record batch dropped", failure)
            }
            synchronized(buffer) {
                if (!closed) scheduler.schedule(buffer.hasPending(), buffer.hasPriorityPending() || buffer.hasBacklog())
            }
        }
    }

    private val maintenanceTask = Runnable { maintenance() }

    private fun maintenance() {
        if (closed) return
        var delay = 60_000L
        val previousStatusJson = statusJson
        try {
            val current = store ?: RecordStore(database.openHelper.writableDatabase, file).also { store = it; ready = true }
            var status = current.maintain(System.currentTimeMillis())
            val idleAndClean = !buffer.enabled && !buffer.hasPending() &&
                status.state == "ready" && status.rows == 0L && !status.legacy
            if (idleAndClean && status.walBytes > 0L) {
                current.checkpoint(truncateIfIdle = true)
                status = current.status("ready")
            }
            writable = status.state in setOf("ready", "maintenance", "reusable_space")
            val newStatusJson = JSONObject().put("state", status.state).put("rows", status.rows)
                .put("bytes", status.bytes).put("wal_bytes", status.walBytes)
                .put("legacy", status.legacy).put("dropped", buffer.dropped).toString()
            statusJson = newStatusJson
            if (newStatusJson != previousStatusJson) signalChange()
            if (idleAndClean) return
            if (status.state == "maintenance") delay = 100L
            else if (status.state != "ready" && status.state != "reusable_space") delay = 5_000L
        } catch (failure: Exception) {
            writable = false
            statusJson = "{\"state\":\"error\"}"
            L.e("Record maintenance deferred", failure)
            delay = 5_000L
        }
        handler.postDelayed(maintenanceTask, delay)
    }

    fun setEnabled(value: Boolean) {
        synchronized(buffer) {
            buffer.setEnabled(value)
            if (!value) scheduler.cancel()
        }
        // The barrier ensures a batch already running finishes before disabling returns.
        if (!value) {
            barrier {
                synchronized(buffer) {
                    buffer.reset()
                    scheduler.cancel()
                }
                handler.removeCallbacks(maintenanceTask)
                handler.post(maintenanceTask)
            }
        } else if (!closed) {
            handler.removeCallbacks(maintenanceTask)
            handler.post(maintenanceTask)
        }
    }

    fun clear() = barrier {
        val current = store ?: RecordStore(database.openHelper.writableDatabase, file).also { store = it; ready = true }
        synchronized(buffer) {
            buffer.reset()
            scheduler.cancel()
        }
        current.clear()
        signalChange()
        handler.removeCallbacks(maintenanceTask)
        handler.post(maintenanceTask)
    }

    private fun barrier(action: () -> Unit) {
        check(!closed) { "Record writer is closed" }
        if (Looper.myLooper() == thread.looper) { action(); return }
        val latch = CountDownLatch(1)
        var failure: Throwable? = null
        check(handler.post {
            try { action() } catch (t: Throwable) { failure = t } finally { latch.countDown() }
        })
        check(latch.await(5, TimeUnit.SECONDS)) { "Record writer is busy; try again" }
        failure?.let { throw it }
    }

    private val notification = Runnable {
        lastNotification = android.os.SystemClock.uptimeMillis()
        if (!closed) changed()
    }

    @Synchronized fun signalChange() {
        if (closed || handler.hasCallbacks(notification)) return
        val delay = (2_000 - (android.os.SystemClock.uptimeMillis() - lastNotification)).coerceAtLeast(0)
        handler.postDelayed(notification, delay)
    }

    init { handler.post(maintenanceTask) }

    fun close() {
        synchronized(buffer) {
            closed = true
            ready = false
            buffer.setEnabled(false)
            scheduler.cancel()
        }
        handler.removeCallbacksAndMessages(null)
        handler.post { database.close(); thread.quitSafely() }
    }

    companion object {
        internal const val FAST_FLUSH_DELAY_MS = 100L
        internal const val COALESCE_FLUSH_DELAY_MS = 2_000L
    }
}

internal class FlushScheduler(
    private val postDelayed: (Runnable, Long) -> Unit,
    private val removeCallbacks: (Runnable) -> Unit,
    private val task: Runnable,
) {
    var scheduledDelayMs: Long? = null
        private set

    fun schedule(hasPending: Boolean, hasPriorityPending: Boolean) {
        if (!hasPending) return
        val desiredDelay = if (hasPriorityPending) {
            RecordWriter.FAST_FLUSH_DELAY_MS
        } else {
            RecordWriter.COALESCE_FLUSH_DELAY_MS
        }
        val current = scheduledDelayMs
        if (current == null) {
            scheduledDelayMs = desiredDelay
            postDelayed(task, desiredDelay)
        } else if (desiredDelay < current) {
            removeCallbacks(task)
            scheduledDelayMs = desiredDelay
            postDelayed(task, desiredDelay)
        }
    }

    fun onRunStart() {
        scheduledDelayMs = null
    }

    fun cancel() {
        if (scheduledDelayMs != null) {
            removeCallbacks(task)
            scheduledDelayMs = null
        }
    }
}
