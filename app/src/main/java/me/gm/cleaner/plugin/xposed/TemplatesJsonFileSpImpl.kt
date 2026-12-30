/*
 * Copyright 2021 Green Mushroom
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package me.gm.cleaner.plugin.xposed

import android.content.SharedPreferences
import me.gm.cleaner.plugin.model.Templates
import me.gm.cleaner.plugin.util.L
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class TemplatesJsonFileSpImpl internal constructor(
    src: File,
    storage: FileStorage,
    private val executor: ScheduledExecutorService,
    private val ownsExecutor: Boolean,
    private val initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
    private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
    autoStart: Boolean = true,
    delegateFactory: ((String?) -> SharedPreferences)? = null,
    private val isStorageUnlocked: () -> Boolean = { true },
) : JsonFileSpImpl(
    src,
    storage,
    eagerRead = false,
    delegateFactory = delegateFactory,
    allowMissingAsEmpty = isStorageUnlocked,
) {

    constructor(src: File, isStorageUnlocked: () -> Boolean = { true }) : this(
        src = src,
        storage = defaultStorage(src),
        executor = createDefaultExecutor(),
        ownsExecutor = true,
        isStorageUnlocked = isStorageUnlocked,
    )

    @Volatile
    private var templatesValue: Templates = Templates(null)

    @Volatile
    private var loadedFromDisk: Boolean = false

    @Volatile
    private var closed: Boolean = false

    private val schedulerLock = Any()
    private var pendingRetry: ScheduledFuture<*>? = null
    private var scheduleGeneration: Long = 0L
    private var nextBackoffMs: Long = initialBackoffMs

    val templates: Templates
        get() = templatesValue

    init {
        if (autoStart) {
            triggerReload()
        }
    }

    /** Performs a single initial read when storage is unlocked so early queries do not bypass rules. */
    fun loadNowIfUnlocked() {
        if (closed || loadedFromDisk || !isStorageUnlocked()) return
        read()
    }

    fun triggerReload() {
        if (closed || loadedFromDisk) return
        synchronized(schedulerLock) {
            if (closed || loadedFromDisk) return
            pendingRetry?.cancel(false)
            nextBackoffMs = initialBackoffMs
            val generation = ++scheduleGeneration
            pendingRetry = scheduleAttemptLocked(generation, 0L)
        }
    }

    private fun scheduleAttemptLocked(generation: Long, delayMs: Long): ScheduledFuture<*>? = try {
        executor.schedule({ attemptLoad(generation) }, delayMs, TimeUnit.MILLISECONDS)
    } catch (_: RejectedExecutionException) {
        null
    }

    private fun attemptLoad(expectedGeneration: Long) {
        if (closed || loadedFromDisk) return
        read()
        if (closed || loadedFromDisk) return
        synchronized(schedulerLock) {
            if (closed || loadedFromDisk || scheduleGeneration != expectedGeneration) return
            val delay = nextBackoffMs
            nextBackoffMs = (nextBackoffMs * 2L).coerceAtMost(maxBackoffMs)
            val nextGeneration = ++scheduleGeneration
            pendingRetry = scheduleAttemptLocked(nextGeneration, delay)
        }
    }

    private fun cancelPendingRetry() {
        synchronized(schedulerLock) {
            scheduleGeneration++
            pendingRetry?.cancel(false)
            pendingRetry = null
        }
    }

    override fun onContentLoadedLocked(content: String) {
        templatesValue = parseTemplates(content)
        loadedFromDisk = true
        cancelPendingRetry()
    }

    override fun validateContent(what: String) {
        Templates(what)
    }

    override fun write(what: String) {
        val updatedTemplates = Templates(what)
        synchronized(writeLock) {
            writeVerifiedLocked(what)
            templatesValue = updatedTemplates
            loadedFromDisk = true
            cancelPendingRetry()
        }
    }

    fun close() {
        closed = true
        cancelPendingRetry()
        if (ownsExecutor) {
            executor.shutdownNow()
        }
    }

    private fun parseTemplates(content: String?): Templates = try {
        Templates(content)
    } catch (t: Throwable) {
        L.e("Invalid template JSON in ${file.path}; disabling templates", t)
        Templates(null)
    }

    companion object {
        const val DEFAULT_INITIAL_BACKOFF_MS = 1_000L
        const val DEFAULT_MAX_BACKOFF_MS = 30_000L

        private fun createDefaultExecutor(): ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "TemplatesRuleLoader").apply { isDaemon = true }
            }
    }
}
