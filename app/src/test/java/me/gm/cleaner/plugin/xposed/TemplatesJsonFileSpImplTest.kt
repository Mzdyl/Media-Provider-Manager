package me.gm.cleaner.plugin.xposed

import android.content.SharedPreferences
import android.util.Log
import me.gm.cleaner.plugin.model.Templates
import me.gm.cleaner.plugin.util.L
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Delayed
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class TemplatesJsonFileSpImplTest {
    private var previousLogger: ((Int, String, Throwable?) -> Unit)? = null
    private val loggedErrors = CopyOnWriteArrayList<Pair<String, Throwable?>>()

    @Before
    fun setUp() {
        previousLogger = L.frameworkLogger
        loggedErrors.clear()
        L.frameworkLogger = { priority, message, throwable ->
            if (priority == Log.ERROR) {
                loggedErrors.add(message to throwable)
            }
        }
    }

    @After
    fun tearDown() {
        L.frameworkLogger = previousLogger
    }

    @Test
    fun concurrentReadersReturnImmediatelyWhileRuleFileIsUnreadableAndSlow() {
        val readStarted = CountDownLatch(1)
        val allowReadFinish = CountDownLatch(1)
        val storage = object : JsonFileSpImpl.FileStorage {
            override fun readText(): String {
                readStarted.countDown()
                allowReadFinish.await(5, TimeUnit.SECONDS)
                throw IOException("ENOKEY")
            }

            override fun writeText(content: String) = Unit
        }
        val executor = newWorker()
        val sp = TemplatesJsonFileSpImpl(
            src = File("/tmp/rule-unreadable"),
            storage = storage,
            executor = executor,
            ownsExecutor = true,
            initialBackoffMs = 5_000L,
            maxBackoffMs = 30_000L,
            delegateFactory = { NOOP_PREFS },
        )
        try {
            assertTrue("Background read should start", readStarted.await(2, TimeUnit.SECONDS))

            val readerThreads = 8
            val startGate = CountDownLatch(1)
            val readersDone = CountDownLatch(readerThreads)
            val errors = CopyOnWriteArrayList<Throwable>()

            repeat(readerThreads) {
                Thread {
                    try {
                        startGate.await(2, TimeUnit.SECONDS)
                        repeat(500) {
                            val snapshot = sp.templates
                            assertTrue(snapshot.values.isEmpty())
                        }
                    } catch (t: Throwable) {
                        errors.add(t)
                    } finally {
                        readersDone.countDown()
                    }
                }.start()
            }

            startGate.countDown()
            assertTrue(
                "Concurrent readers must not block on unreadable disk I/O",
                readersDone.await(1, TimeUnit.SECONDS),
            )
            assertTrue("Unexpected reader errors: $errors", errors.isEmpty())
        } finally {
            allowReadFinish.countDown()
            sp.close()
        }
    }

    @Test
    fun writeDoesNotBlockReadersDuringFinishWriteAndPublishesAtomicallyWithoutClearingOldCache() {
        val writeStarted = CountDownLatch(1)
        val allowWriteFinish = CountDownLatch(1)
        val persisted = AtomicReference(RULE_V1)
        val storage = object : JsonFileSpImpl.FileStorage {
            override fun readText(): String = persisted.get()

            override fun writeText(content: String) {
                writeStarted.countDown()
                assertTrue(allowWriteFinish.await(5, TimeUnit.SECONDS))
                persisted.set(content)
            }
        }
        val manualExecutor = ManualScheduledExecutorService()
        val sp = TemplatesJsonFileSpImpl(
            src = File("/tmp/rule-write"),
            storage = storage,
            executor = manualExecutor,
            ownsExecutor = false,
            delegateFactory = { NOOP_PREFS },
        )
        try {
            // Complete initial load of RULE_V1.
            assertTrue(manualExecutor.runNextPending())
            val oldSnapshot = sp.templates
            assertEquals(listOf("v1"), oldSnapshot.values.map { it.templateName })
            // Warm old snapshot's filteredCache so we can verify write() does not clear it.
            assertEquals(listOf("v1"), oldSnapshot.getFilteredTemplates("query", "com.example.app").map { it.templateName })

            val writerError = AtomicReference<Throwable?>(null)
            val writerThread = Thread {
                try {
                    sp.write(RULE_V2)
                } catch (t: Throwable) {
                    writerError.set(t)
                }
            }
            writerThread.start()
            assertTrue("Writer should enter storage.writeText", writeStarted.await(2, TimeUnit.SECONDS))

            // While write() is paused inside finishWrite(), readers must not block and must see oldSnapshot.
            val readerThreads = 8
            val readersDone = CountDownLatch(readerThreads)
            val readerErrors = CopyOnWriteArrayList<Throwable>()
            repeat(readerThreads) {
                Thread {
                    try {
                        repeat(300) {
                            val current = sp.templates
                            assertSame(oldSnapshot, current)
                            assertEquals(
                                listOf("v1"),
                                current.getFilteredTemplates("query", "com.example.app").map { it.templateName },
                            )
                        }
                    } catch (t: Throwable) {
                        readerErrors.add(t)
                    } finally {
                        readersDone.countDown()
                    }
                }.start()
            }
            assertTrue("Readers must not block during write()", readersDone.await(1, TimeUnit.SECONDS))
            assertTrue("Unexpected reader errors: $readerErrors", readerErrors.isEmpty())

            // Allow write() to finish and verify atomic switch.
            allowWriteFinish.countDown()
            writerThread.join(2_000L)
            assertFalse("Writer thread should finish", writerThread.isAlive)
            assertEquals(null, writerError.get())

            val newSnapshot = sp.templates
            assertNotSame(oldSnapshot, newSnapshot)
            assertEquals(listOf("v2"), newSnapshot.values.map { it.templateName })
            assertEquals(RULE_V2, persisted.get())

            // Verify oldSnapshot's filteredCache was NOT cleared.
            val cacheField = Templates::class.java.getDeclaredField("filteredCache").apply { isAccessible = true }
            val oldCache = cacheField.get(oldSnapshot) as Map<*, *>
            assertFalse("Old Templates filteredCache must not be cleared", oldCache.isEmpty())
        } finally {
            allowWriteFinish.countDown()
            sp.close()
        }
    }

    @Test
    fun writeCancelsPendingRetriesAndMarksLoaded() {
        val persisted = AtomicReference<String?>(null)
        val storage = object : JsonFileSpImpl.FileStorage {
            override fun readText(): String {
                return persisted.get() ?: throw IOException("ENOKEY")
            }

            override fun writeText(content: String) {
                persisted.set(content)
            }
        }
        val manualExecutor = ManualScheduledExecutorService()
        val sp = TemplatesJsonFileSpImpl(
            src = File("/tmp/rule-write-cancels-retry"),
            storage = storage,
            executor = manualExecutor,
            ownsExecutor = false,
            delegateFactory = { NOOP_PREFS },
        )
        try {
            // Initial read fails -> schedules a 1s retry.
            assertTrue(manualExecutor.runNextPending())
            assertEquals(1, manualExecutor.pendingCount())

            // Write succeeds -> cancels pending retry and publishes new templates.
            sp.write(RULE_V2)
            assertEquals(0, manualExecutor.pendingCount())
            assertEquals(listOf("v2"), sp.templates.values.map { it.templateName })

            // Subsequent triggerReload() is a no-op once loaded.
            sp.triggerReload()
            assertEquals(0, manualExecutor.pendingCount())
        } finally {
            sp.close()
        }
    }

    @Test
    fun repeatedUnreadableFailuresUseBoundedExponentialBackoffAndEmitOneErrorLogPerErrorState() {
        val currentError = AtomicReference<IOException?>(IOException("ENOKEY"))
        val storage = object : JsonFileSpImpl.FileStorage {
            override fun readText(): String {
                currentError.get()?.let { throw it }
                return RULE_V1
            }

            override fun writeText(content: String) = Unit
        }
        val manualExecutor = ManualScheduledExecutorService()
        val sp = TemplatesJsonFileSpImpl(
            src = File("/tmp/rule-backoff"),
            storage = storage,
            executor = manualExecutor,
            ownsExecutor = false,
            initialBackoffMs = 1_000L,
            maxBackoffMs = 30_000L,
            delegateFactory = { NOOP_PREFS },
        )
        try {
            // Execute initial attempt + 7 retries under the same ENOKEY failure.
            repeat(8) {
                assertTrue("Expected pending retry #$it", manualExecutor.runNextPending())
            }
            assertEquals(
                listOf(0L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L, 30_000L),
                manualExecutor.recordedDelaysMs,
            )
            assertEquals(
                "Repeated identical IOException should emit only one error log",
                1,
                loggedErrors.size,
            )

            // Changing error state should emit one new error log, then deduplicate again.
            currentError.set(IOException("EACCES"))
            repeat(3) {
                assertTrue(manualExecutor.runNextPending())
            }
            assertEquals(
                "Distinct IOException should emit one additional error log",
                2,
                loggedErrors.size,
            )

            // Clearing the error should load templates and stop scheduling retries.
            currentError.set(null)
            assertTrue(manualExecutor.runNextPending())
            assertEquals(listOf("v1"), sp.templates.values.map { it.templateName })
            assertEquals(0, manualExecutor.pendingCount())
        } finally {
            sp.close()
        }
    }

    @Test
    fun userUnlockSignalTriggersImmediateReloadAndTransitionsFromEmptyToPersistedRules() {
        val unlocked = AtomicReference(false)
        val storage = object : JsonFileSpImpl.FileStorage {
            override fun readText(): String {
                if (!unlocked.get()) throw IOException("ENOKEY")
                return RULE_V1
            }

            override fun writeText(content: String) = Unit
        }
        val manualExecutor = ManualScheduledExecutorService()
        val sp = TemplatesJsonFileSpImpl(
            src = File("/tmp/rule-unlock"),
            storage = storage,
            executor = manualExecutor,
            ownsExecutor = false,
            initialBackoffMs = 1_000L,
            maxBackoffMs = 30_000L,
            delegateFactory = { NOOP_PREFS },
        )
        try {
            // Initial attempt during Direct Boot fails and schedules a 1s backoff retry.
            assertTrue(manualExecutor.runNextPending())
            assertTrue(sp.templates.values.isEmpty())
            assertEquals(listOf(0L, 1_000L), manualExecutor.recordedDelaysMs)
            assertEquals(1, manualExecutor.pendingCount())

            // Simulate Intent.ACTION_USER_UNLOCKED.
            unlocked.set(true)
            sp.triggerReload()

            // Previous backoff task is cancelled and an immediate (0ms) reload is queued.
            assertEquals(listOf(0L, 1_000L, 0L), manualExecutor.recordedDelaysMs)
            assertEquals(1, manualExecutor.pendingCount())

            assertTrue(manualExecutor.runNextPending())
            assertEquals(listOf("v1"), sp.templates.values.map { it.templateName })
            assertEquals(0, manualExecutor.pendingCount())
        } finally {
            sp.close()
        }
    }

    @Test
    fun p99ReadLatencyRemainsSubMillisecondUnderConcurrentSlowDiskIo() {
        val readCalls = AtomicInteger(0)
        val writeCalls = AtomicInteger(0)
        val storage = object : JsonFileSpImpl.FileStorage {
            override fun readText(): String {
                readCalls.incrementAndGet()
                Thread.sleep(30)
                throw IOException("ENOKEY")
            }

            override fun writeText(content: String) {
                writeCalls.incrementAndGet()
                Thread.sleep(30)
            }
        }
        val executor = newWorker()
        val sp = TemplatesJsonFileSpImpl(
            src = File("/tmp/rule-bench"),
            storage = storage,
            executor = executor,
            ownsExecutor = true,
            initialBackoffMs = 10L,
            maxBackoffMs = 20L,
            delegateFactory = { NOOP_PREFS },
        )
        try {
            // Warm up JVM/JIT briefly.
            repeat(500) { sp.templates }

            val stopWriter = CountDownLatch(1)
            val writerThread = Thread {
                var toggle = false
                while (stopWriter.count > 0) {
                    toggle = !toggle
                    sp.write(if (toggle) RULE_V1 else RULE_V2)
                }
            }
            // Let at least one slow background read happen first.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (readCalls.get() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }
            assertTrue("Expected slow background read to execute", readCalls.get() > 0)

            writerThread.start()

            val readerThreads = 4
            val iterationsPerThread = 2_000
            val latenciesByThread = Array(readerThreads) { LongArray(iterationsPerThread) }
            val startGate = CountDownLatch(1)
            val done = CountDownLatch(readerThreads)

            for (t in 0 until readerThreads) {
                Thread {
                    val samples = latenciesByThread[t]
                    startGate.await(2, TimeUnit.SECONDS)
                    for (i in 0 until iterationsPerThread) {
                        val t0 = System.nanoTime()
                        val snapshot = sp.templates
                        val elapsed = System.nanoTime() - t0
                        if (snapshot.values.size < 0) error("unreachable")
                        samples[i] = elapsed
                    }
                    done.countDown()
                }.start()
            }

            startGate.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            stopWriter.countDown()
            writerThread.join(2_000L)

            val allLatencies = LongArray(readerThreads * iterationsPerThread)
            var offset = 0
            for (samples in latenciesByThread) {
                System.arraycopy(samples, 0, allLatencies, offset, samples.size)
                offset += samples.size
            }
            allLatencies.sort()
            val p99Ns = allLatencies[(allLatencies.size * 99) / 100]
            assertTrue(
                "Expected sub-millisecond p99 read latency, got ${p99Ns}ns (${p99Ns / 1_000_000.0}ms)",
                p99Ns < TimeUnit.MILLISECONDS.toNanos(1),
            )
            assertTrue("Expected concurrent slow writes to execute", writeCalls.get() > 0)
        } finally {
            sp.close()
        }
    }

    @Test
    fun readOrThrowStillPropagatesErrorsAndRecoversWhenReadable() {
        val readable = AtomicReference(false)
        val storage = object : JsonFileSpImpl.FileStorage {
            override fun readText(): String {
                if (!readable.get()) throw IOException("ENOKEY")
                return RULE_V1
            }

            override fun writeText(content: String) = Unit
        }
        val manualExecutor = ManualScheduledExecutorService()
        val sp = TemplatesJsonFileSpImpl(
            src = File("/tmp/rule-read-or-throw"),
            storage = storage,
            executor = manualExecutor,
            ownsExecutor = false,
            autoStart = false,
            delegateFactory = { NOOP_PREFS },
        )
        try {
            assertThrows(IllegalStateException::class.java) {
                sp.readOrThrow()
            }
            assertTrue(sp.templates.values.isEmpty())

            readable.set(true)
            assertEquals(RULE_V1, sp.readOrThrow())
            assertEquals(listOf("v1"), sp.templates.values.map { it.templateName })
        } finally {
            sp.close()
        }
    }

    @Test
    fun writeRejectsInvalidJsonWithoutMutatingCurrentSnapshot() {
        val writeCount = AtomicInteger(0)
        val storage = object : JsonFileSpImpl.FileStorage {
            override fun readText(): String = RULE_V1

            override fun writeText(content: String) {
                writeCount.incrementAndGet()
            }
        }
        val manualExecutor = ManualScheduledExecutorService()
        val sp = TemplatesJsonFileSpImpl(
            src = File("/tmp/rule-invalid-write"),
            storage = storage,
            executor = manualExecutor,
            ownsExecutor = false,
            delegateFactory = { NOOP_PREFS },
        )
        try {
            assertTrue(manualExecutor.runNextPending())
            val before = sp.templates
            assertThrows(RuntimeException::class.java) {
                sp.write("not valid json")
            }
            assertSame(before, sp.templates)
            assertEquals(0, writeCount.get())
        } finally {
            sp.close()
        }
    }

    @Test
    fun closeCancelsPendingRetriesAndShutsDownOwnedExecutor() {
        val storage = object : JsonFileSpImpl.FileStorage {
            override fun readText(): String = throw IOException("ENOKEY")
            override fun writeText(content: String) = Unit
        }
        val executor = newWorker()
        val sp = TemplatesJsonFileSpImpl(
            src = File("/tmp/rule-close"),
            storage = storage,
            executor = executor,
            ownsExecutor = true,
            initialBackoffMs = 60_000L,
            maxBackoffMs = 60_000L,
            delegateFactory = { NOOP_PREFS },
        )
        sp.close()
        assertTrue("Owned executor must be shut down on close()", executor.isShutdown)
    }

    private fun newWorker(): ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "TestTemplatesWorker").apply { isDaemon = true }
        }

    private class ManualScheduledExecutorService : AbstractExecutorService(), ScheduledExecutorService {
        private class Entry(val task: Runnable) : ScheduledFuture<Any?> {
            @Volatile
            var cancelled = false

            @Volatile
            var done = false

            override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                if (done || cancelled) return false
                cancelled = true
                return true
            }

            override fun isCancelled(): Boolean = cancelled
            override fun isDone(): Boolean = done || cancelled
            override fun get(): Any? = null
            override fun get(timeout: Long, unit: TimeUnit): Any? = null
            override fun getDelay(unit: TimeUnit): Long = 0L
            override fun compareTo(other: Delayed?): Int = 0
        }

        private val queue = ArrayDeque<Entry>()
        val recordedDelaysMs = mutableListOf<Long>()
        private var shutdown = false

        @Synchronized
        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            recordedDelaysMs.add(unit.toMillis(delay))
            val entry = Entry(command)
            queue.addLast(entry)
            return entry
        }

        @Synchronized
        fun pendingCount(): Int = queue.count { !it.cancelled && !it.done }

        fun runNextPending(): Boolean {
            val next = synchronized(this) {
                var candidate: Entry? = null
                while (queue.isNotEmpty()) {
                    val entry = queue.removeFirst()
                    if (!entry.cancelled && !entry.done) {
                        candidate = entry
                        break
                    }
                }
                candidate
            } ?: return false
            next.task.run()
            next.done = true
            return true
        }

        override fun <V : Any?> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V> =
            throw UnsupportedOperationException()

        override fun scheduleAtFixedRate(command: Runnable, initialDelay: Long, period: Long, unit: TimeUnit): ScheduledFuture<*> =
            throw UnsupportedOperationException()

        override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
            throw UnsupportedOperationException()

        override fun shutdown() {
            shutdown = true
        }

        override fun shutdownNow(): MutableList<Runnable> {
            shutdown = true
            return mutableListOf()
        }

        override fun isShutdown(): Boolean = shutdown
        override fun isTerminated(): Boolean = shutdown
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = shutdown
        override fun execute(command: Runnable) {
            schedule(command, 0L, TimeUnit.MILLISECONDS)
        }
    }

    companion object {
        private const val RULE_V1 = """[
            {"template_name":"v1","hook_operation":["query","insert"],"apply_to_app":["com.example.app"],"filter_path":["/storage/emulated/0/Private"]}
        ]"""

        private const val RULE_V2 = """[
            {"template_name":"v2","hook_operation":["query","insert"],"apply_to_app":["com.example.app"],"filter_path":["/storage/emulated/0/Secret"]}
        ]"""

        private val NOOP_PREFS = object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any?>()
            override fun getString(key: String?, defValue: String?): String? = defValue
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
            override fun getInt(key: String?, defValue: Int): Int = defValue
            override fun getLong(key: String?, defValue: Long): Long = defValue
            override fun getFloat(key: String?, defValue: Float): Float = defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
            override fun contains(key: String?): Boolean = false
            override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
            override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        }
    }

    @Test
    fun fileNotFoundWhileLockedDoesNotPoisonCacheAndLoadsAfterUnlock() {
        var unlocked = false
        val ruleJson = "[{\"template_name\":\"Block\",\"hook_operation\":[\"query\"],\"apply_to_app\":[\"com.example\"],\"permitted_media_types\":[1],\"filter_path\":null}]"
        val storage = object : JsonFileSpImpl.FileStorage {
            override fun readText(): String {
                if (!unlocked) throw java.io.FileNotFoundException("CE storage locked")
                return ruleJson
            }
            override fun writeText(content: String) = Unit
        }
        val executor = ManualScheduledExecutorService()
        val sp = TemplatesJsonFileSpImpl(
            src = File("rule"),
            storage = storage,
            executor = executor,
            ownsExecutor = false,
            autoStart = true,
            isStorageUnlocked = { unlocked },
        )
        executor.runNextPending()
        assertTrue(sp.templates.values.isEmpty())

        unlocked = true
        sp.triggerReload()
        executor.runNextPending()
        assertEquals(1, sp.templates.values.size)
        assertEquals("Block", sp.templates.values.first().templateName)
    }
}
