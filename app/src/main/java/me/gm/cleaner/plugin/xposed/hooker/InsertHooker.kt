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

package me.gm.cleaner.plugin.xposed.hooker

import android.annotation.SuppressLint
import android.content.ClipDescription
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.FileUtils
import android.provider.MediaStore
import android.text.TextUtils
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_INSERT
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import me.gm.cleaner.plugin.util.L
import me.gm.cleaner.plugin.xposed.ManagerService
import me.gm.cleaner.plugin.xposed.util.MimeUtils
import me.gm.cleaner.plugin.xposed.util.Reflection
import java.io.File
import java.util.Locale

class InsertHooker(private val service: ManagerService) : Hooker, MediaProviderHooker {
    override fun intercept(chain: Chain): Any? {
        val blocked = try {
            handleInsert(chain)
        } catch (t: Throwable) {
            L.e("InsertHooker", "Insert hook failed; allowing original insert", t)
            false
        }
        return if (blocked) null else chain.proceed()
    }

    private fun handleInsert(param: Chain): Boolean {
        if (param.isFuseThread) {
            return false
        }
        val callingPackage = param.resolveNonSystemCallingPackage() ?: return false
        /** ARGUMENTS */
        if (L.isDebug) {
            dlog("insertFile called. Args size: ${param.args.size}")
            param.args.forEachIndexed { index, arg ->
                dlog("arg[$index]: ${arg?.javaClass?.name} = $arg")
            }
        }

        val match = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) param.args[2] else param.args[1]
        } catch (t: Throwable) {
            dlog { "Error getting match arg: $t" }
            null
        } as? Int ?: return false

        val uri = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) param.args[3] else param.args[2]
        } catch (t: Throwable) {
            dlog { "Error getting uri arg: $t" }
            null
        } as? Uri ?: return false

        val values = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) param.args[5] else param.args[3]
        } catch (t: Throwable) {
            dlog { "Error getting values arg: $t" }
            null
        } as? ContentValues ?: return false

        val templates = service.ruleSp.templates
        val filteredTemplates = templates.getFilteredTemplates("insert", callingPackage)
        val recordingEnabled = service.recordingEnabled
        if (filteredTemplates.isEmpty() && !recordingEnabled) return false

        // Android 16 compatibility: Skip if this is an Android/data directory operation
        // to avoid interfering with app private storage directory creation
        val inspectionValues = ContentValues(values)
        val relativePath = inspectionValues.getAsString(MediaStore.MediaColumns.RELATIVE_PATH)
        if (isAndroidDataOperation(relativePath)) {
            dlog { "Skipping Android/data directory operation: $relativePath" }
            return false
        }

        /** PARSE */
        var mimeType = inspectionValues.getAsString(MediaStore.MediaColumns.MIME_TYPE)
        val wasPathEmpty = wasPathEmpty(inspectionValues)
        if (wasPathEmpty) {
            // Derive the path from a copy; never mutate the caller's ContentValues.
            ensureUniqueFileColumns(param.provider, match, uri, inspectionValues, mimeType)
        }
        val data = inspectionValues.getAsString(MediaStore.MediaColumns.DATA)
        if (mimeType.isNullOrEmpty()) {
            mimeType = inspectionValues.getAsString(MediaStore.MediaColumns.MIME_TYPE)
        }

        /** INTERCEPT */
        val shouldIntercept = if (filteredTemplates.isNotEmpty()) {
            templates.shouldIntercept(
                filteredTemplates,
                data,
                mimeType,
            )
        } else {
            false
        }

        // Recording failure must not undo a successfully evaluated insert restriction.
        try {
            /** RECORD - use async insert */
            if (recordingEnabled) {
                service.insertRecordAsync(
                    MediaProviderRecord(
                        0,
                        System.currentTimeMillis(),
                        callingPackage,
                        match,
                        OP_INSERT,
                        listOf(data.orEmpty()),
                        listOf(mimeType.orEmpty()),
                        listOf(shouldIntercept)
                    )
                )
            }
        } catch (t: Throwable) {
            L.e("InsertHooker", "Failed to record insert", t)
        }
        return shouldIntercept
    }

    private fun wasPathEmpty(values: ContentValues) =
        !values.containsKey(MediaStore.MediaColumns.DATA) ||
            values.getAsString(MediaStore.MediaColumns.DATA).isNullOrEmpty()

    @SuppressLint("InlinedApi")
    private fun ensureUniqueFileColumns(
        thisObject: Any, match: Int, uri: Uri, values: ContentValues, mimeType: String?
    ) {
        val initialDisplayName = values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
        val mimeTypeFromExt = if (TextUtils.isEmpty(initialDisplayName)) {
            null
        } else {
            MimeUtils.resolveMimeType(File(initialDisplayName))
                .takeUnless { it == ClipDescription.MIMETYPE_UNKNOWN }
        }
        val effectiveMime = mimeType?.takeIf { it.isNotEmpty() } ?: mimeTypeFromExt

        var defaultMimeType = ClipDescription.MIMETYPE_UNKNOWN
        var defaultPrimary = Environment.DIRECTORY_DOWNLOADS
        var defaultSecondary: String? = null
        when (match) {
            MediaTables.AUDIO_MEDIA, MediaTables.AUDIO_MEDIA_ID -> {
                defaultMimeType = "audio/mpeg"
                defaultPrimary = if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (
                        (values.getAsInteger("is_recording") ?: 0) != 0 ||
                            MimeUtils.equalIgnoreCase(effectiveMime, "audio/3gpp") ||
                            MimeUtils.equalIgnoreCase(effectiveMime, "audio/amr")
                    )
                ) {
                    Environment.DIRECTORY_RECORDINGS
                } else {
                    Environment.DIRECTORY_MUSIC
                }
            }

            MediaTables.VIDEO_MEDIA, MediaTables.VIDEO_MEDIA_ID -> {
                defaultMimeType = "video/mp4"
                defaultPrimary = Environment.DIRECTORY_MOVIES
            }

            MediaTables.IMAGES_MEDIA, MediaTables.IMAGES_MEDIA_ID -> {
                defaultMimeType = "image/jpeg"
                defaultPrimary = Environment.DIRECTORY_PICTURES
            }

            MediaTables.AUDIO_ALBUMART, MediaTables.AUDIO_ALBUMART_ID -> {
                defaultMimeType = "image/jpeg"
                defaultPrimary = Environment.DIRECTORY_MUSIC
                defaultSecondary = DIRECTORY_THUMBNAILS
            }

            MediaTables.VIDEO_THUMBNAILS, MediaTables.VIDEO_THUMBNAILS_ID -> {
                defaultMimeType = "image/jpeg"
                defaultPrimary = Environment.DIRECTORY_MOVIES
                defaultSecondary = DIRECTORY_THUMBNAILS
            }

            MediaTables.IMAGES_THUMBNAILS, MediaTables.IMAGES_THUMBNAILS_ID -> {
                defaultMimeType = "image/jpeg"
                defaultPrimary = Environment.DIRECTORY_PICTURES
                defaultSecondary = DIRECTORY_THUMBNAILS
            }

            MediaTables.AUDIO_PLAYLISTS, MediaTables.AUDIO_PLAYLISTS_ID -> {
                defaultMimeType = "audio/mpegurl"
                defaultPrimary = Environment.DIRECTORY_MUSIC
            }

            MediaTables.DOWNLOADS, MediaTables.DOWNLOADS_ID -> {
                defaultPrimary = Environment.DIRECTORY_DOWNLOADS
            }
        }
        // Give ourselves reasonable defaults when missing
        if (TextUtils.isEmpty(initialDisplayName)) {
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, System.currentTimeMillis().toString())
        }
        // Resolve MIME type before calling buildUniqueFile so null is never passed.
        val resolvedMimeType = when {
            !mimeType.isNullOrEmpty() -> mimeType
            mimeTypeFromExt != null -> mimeTypeFromExt
            else -> defaultMimeType
        }
        if (TextUtils.isEmpty(values.getAsString(MediaStore.MediaColumns.MIME_TYPE))) {
            values.put(MediaStore.MediaColumns.MIME_TYPE, resolvedMimeType)
        }
        // Use default directories when missing
        if (TextUtils.isEmpty(values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))) {
            if (defaultSecondary != null) {
                values.put(
                    MediaStore.MediaColumns.RELATIVE_PATH, "$defaultPrimary/$defaultSecondary/"
                )
            } else {
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, "$defaultPrimary/")
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val resolvedVolumeName = Reflection.callMethod(
                    thisObject, "resolveVolumeName", uri
                ) as String
                val volumePath = Reflection.callMethod(
                    thisObject, "getVolumePath", resolvedVolumeName
                ) as File

                val fileUtilsClass = Reflection.findClass(
                    "com.android.providers.media.util.FileUtils", service.classLoader
                )
                val isFuseThread = Reflection.callMethod(thisObject, "isFuseThread")
                        as Boolean
                Reflection.callStaticMethod(
                    fileUtilsClass, "sanitizeValues", values, !isFuseThread
                )
                Reflection.callStaticMethod(
                    fileUtilsClass, "computeDataFromValues", values, volumePath, isFuseThread
                )

                var res = File(values.getAsString(MediaStore.MediaColumns.DATA))
                res = Reflection.callStaticMethod(
                    fileUtilsClass, "buildUniqueFile", res.parentFile, resolvedMimeType, res.name
                ) as File

                values.put(MediaStore.MediaColumns.DATA, res.absolutePath)
            } catch (t: Throwable) {
                // Android 16 compatibility: If internal methods fail or behave differently,
                // return early to let the original implementation handle it
                dlog { "ensureUniqueFileColumns failed, letting original implementation handle: $t" }
                return
            }
        } else {
            val resolvedVolumeName = Reflection.callMethod(
                thisObject, "resolveVolumeName", uri
            ) as String

            val relativePath = Reflection.callMethod(
                thisObject, "sanitizePath",
                values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH)
            )
            val displayName = Reflection.callMethod(
                thisObject, "sanitizeDisplayName",
                values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
            )

            var res = Reflection.callMethod(
                thisObject, "getVolumePath", resolvedVolumeName
            ) as File
            res = Reflection.callStaticMethod(
                Environment::class.java, "buildPath", res, relativePath
            ) as File
            res = Reflection.callStaticMethod(
                FileUtils::class.java, "buildUniqueFile", res, resolvedMimeType, displayName
            ) as File

            values.put(MediaStore.MediaColumns.DATA, res.absolutePath)
        }
    }

    companion object {
        private const val DIRECTORY_THUMBNAILS = ".thumbnails"

        /**
         * Check if the operation targets Android/data or Android/obb directories.
         * Normalizes backslashes and dot segments so traversal paths cannot spoof or evade the check.
         */
        internal fun isAndroidDataOperation(relativePath: String?): Boolean {
            if (relativePath.isNullOrEmpty()) return false
            val normalizedPath = me.gm.cleaner.plugin.xposed.util.FileUtils
                .normalizePath("/" + relativePath.replace('\\', '/'))
                .lowercase(Locale.ROOT)
            return normalizedPath == "/android/data" ||
                normalizedPath.startsWith("/android/data/") ||
                normalizedPath == "/android/obb" ||
                normalizedPath.startsWith("/android/obb/")
        }
    }
}
