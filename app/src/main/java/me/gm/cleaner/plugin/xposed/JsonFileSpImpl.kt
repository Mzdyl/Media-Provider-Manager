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
import android.util.AtomicFile
import me.gm.cleaner.plugin.dao.JsonSharedPreferencesImpl
import me.gm.cleaner.plugin.dao.SharedPreferencesWrapper
import me.gm.cleaner.plugin.util.L
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.charset.StandardCharsets

open class JsonFileSpImpl internal constructor(
    val file: File,
    private val storage: FileStorage,
    eagerRead: Boolean = true,
    private val delegateFactory: ((String?) -> SharedPreferences)? = null,
    private val allowMissingAsEmpty: () -> Boolean = { true },
) : SharedPreferencesWrapper() {
    internal interface FileStorage {
        @Throws(IOException::class)
        fun readText(): String

        @Throws(IOException::class)
        fun writeText(content: String)
    }

    private class AtomicFileStorage(private val file: File) : FileStorage {
        private val atomicFile = AtomicFile(file)

        override fun readText(): String =
            atomicFile.openRead().bufferedReader(StandardCharsets.UTF_8).use { it.readText() }

        override fun writeText(content: String) {
            var output = atomicFile.startWrite()
            try {
                output.write(content.toByteArray(StandardCharsets.UTF_8))
                atomicFile.finishWrite(output)
                output = null
            } catch (t: Throwable) {
                output?.let { atomicFile.failWrite(it) }
                throw IOException("Failed to atomically write ${file.path}", t)
            }
        }
    }

    constructor(src: File) : this(src, AtomicFileStorage(src), eagerRead = true)

    protected val writeLock = Any()

    @Volatile
    protected var contentCache: String? = null

    private var lastReadErrorKey: String? = null

    init {
        delegate = createDelegate(null)
        if (eagerRead) {
            read()
        }
    }

    private fun createDelegate(content: String?): SharedPreferences =
        delegateFactory?.invoke(content) ?: parseDelegate(content)

    protected open fun validateContent(what: String) {
        // Legacy installs can have an empty file, which read() treats as defaults.
        // Accept that same representation when restoring settings through Binder.
        if (what.isNotEmpty()) JSONObject(what)
    }

    protected open fun onContentLoadedLocked(content: String) {
        // Subclasses can publish derived snapshots atomically under writeLock.
    }

    private fun parseDelegate(content: String?): JsonSharedPreferencesImpl {
        if (content?.trimStart()?.startsWith("[") == true) {
            return JsonSharedPreferencesImpl()
        }
        return try {
            JsonSharedPreferencesImpl(
                if (content.isNullOrEmpty()) JSONObject() else JSONObject(content),
            )
        } catch (e: JSONException) {
            L.e("Invalid preferences JSON in ${file.path}; using defaults", e)
            JsonSharedPreferencesImpl()
        }
    }

    private fun errorKey(e: IOException): String = "${e.javaClass.name}:${e.message.orEmpty()}"

    fun read(): String {
        contentCache?.let { return it }
        synchronized(writeLock) {
            contentCache?.let { return it }
            return try {
                val content = storage.readText()
                publishLoadedLocked(content)
                content
            } catch (_: FileNotFoundException) {
                if (allowMissingAsEmpty()) {
                    publishLoadedLocked("")
                }
                ""
            } catch (e: IOException) {
                // Do not poison contentCache on transient I/O errors such as Direct Boot ENOKEY.
                // Deduplicate identical error logs until the failure clears or changes.
                val key = errorKey(e)
                if (lastReadErrorKey != key) {
                    lastReadErrorKey = key
                    L.e("Failed to read ${file.path}", e)
                }
                ""
            }
        }
    }

    fun readOrThrow(): String {
        contentCache?.let { return it }
        synchronized(writeLock) {
            contentCache?.let { return it }
            return try {
                val content = storage.readText()
                publishLoadedLocked(content)
                content
            } catch (_: FileNotFoundException) {
                if (allowMissingAsEmpty()) {
                    publishLoadedLocked("")
                    ""
                } else {
                    throw IllegalStateException("Unable to read ${file.name} while storage is locked")
                }
            } catch (e: IOException) {
                val key = errorKey(e)
                if (lastReadErrorKey != key) {
                    lastReadErrorKey = key
                    L.e("Failed to read ${file.path}", e)
                }
                throw IllegalStateException("Unable to read ${file.name}", e)
            }
        }
    }

    private fun publishLoadedLocked(content: String) {
        lastReadErrorKey = null
        contentCache = content
        delegate = createDelegate(content)
        onContentLoadedLocked(content)
    }

    protected fun writeVerified(what: String) {
        synchronized(writeLock) {
            writeVerifiedLocked(what)
        }
    }

    protected fun writeVerifiedLocked(what: String) {
        storage.writeText(what)
        lastReadErrorKey = null
        contentCache = what
        delegate = createDelegate(what)
    }

    open fun write(what: String) {
        validateContent(what)
        writeVerified(what)
    }

    companion object {
        internal fun defaultStorage(file: File): FileStorage = AtomicFileStorage(file)
    }
}
