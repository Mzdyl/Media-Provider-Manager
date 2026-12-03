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

import android.content.ContentResolver.QUERY_ARG_SQL_SELECTION
import android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore.Files.FileColumns
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_DELETE
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import me.gm.cleaner.plugin.recording.RecordPolicy
import me.gm.cleaner.plugin.util.L
import me.gm.cleaner.plugin.xposed.ManagerService
import me.gm.cleaner.plugin.xposed.util.Reflection

class DeleteHooker(private val service: ManagerService) : Hooker, MediaProviderHooker {
    override fun intercept(chain: Chain): Any? {
        try {
            recordDelete(chain)
        } catch (t: Throwable) {
            L.e("DeleteHooker", "Delete hook failed; allowing original delete", t)
        }
        return chain.proceed()
    }

    private fun recordDelete(param: Chain) {
        if (!service.recordingEnabled || param.isFuseThread || param.isSystemCallingPackage) {
            return
        }
        val callingPackage = param.callingPackage
        if (callingPackage.isEmpty()) return

        /** ARGUMENTS */
        val uri = param.args[0] as? Uri ?: return
        val extras = param.args[1] as? Bundle ?: Bundle.EMPTY
        dlog("deleteInternal called: uri=$uri, callingPackage=$callingPackage")
        val userWhere: String? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                extras.getString(QUERY_ARG_SQL_SELECTION)
            } else {
                param.args[1] as? String
            }
        } catch (t: Throwable) {
            dlog("Error getting userWhere: $t")
            null
        }
        val userWhereArgs: Array<String>? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                extras.getStringArray(QUERY_ARG_SQL_SELECTION_ARGS)
            } else {
                (param.args[2] as? Array<*>)?.mapNotNull { it as? String }?.toTypedArray()
            }
        } catch (t: Throwable) {
            dlog("Error getting userWhereArgs: $t")
            null
        }

        /** PARSE */
        val match = try {
            param.matchUri(uri, param.isCallingPackageAllowedHidden)
        } catch (t: Throwable) {
            dlog("Error matching URI: $t")
            return
        }
        dlog("Matched table: $match")
        val data = mutableListOf<String>()
        val mimeType = mutableListOf<String>()
        var hasMore = false
        var anyClipped = false
        when (match) {
            MediaTables.AUDIO_MEDIA_ID, MediaTables.VIDEO_MEDIA_ID, MediaTables.IMAGES_MEDIA_ID -> {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Reflection.callMethod(
                            param.provider, "enforceCallingPermission", uri, extras, true
                        )
                    } else {
                        Reflection.callMethod(
                            param.provider, "enforceCallingPermission", uri, true
                        )
                    }
                } catch (_: SecurityException) {
                    // Let the original operation perform its permission check or escalation.
                    return
                }

                val qb = callGetQueryBuilderDelete(param.provider, TYPE_DELETE, match, uri, extras)
                if (qb == null) return
                val helper = try {
                    Reflection.callMethod(param.provider, "getDatabaseForUri", uri)
                } catch (t: Throwable) {
                    dlog("Error calling getDatabaseForUri in DeleteHooker: $t")
                    null
                }
                if (helper == null) return
                val projection = arrayOf(
                    FileColumns.MEDIA_TYPE,
                    FileColumns.DATA,
                    FileColumns._ID,
                    FileColumns.IS_DOWNLOAD,
                    FileColumns.MIME_TYPE,
                )

                val c = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Reflection.callMethod(
                        qb, "query", helper, projection, userWhere, userWhereArgs,
                        null, null, null, (RecordPolicy.MAX_DETAILS + 1).toString(), null
                    )
                } else {
                    Reflection.callMethod(
                        qb, "query", Reflection.callMethod(helper, "getWritableDatabase"),
                        projection, userWhere, userWhereArgs, null, null, null, (RecordPolicy.MAX_DETAILS + 1).toString(), null
                    )
                } as Cursor
                c.use { cursor ->
                    while (cursor.moveToNext()) {
                        if (data.size >= RecordPolicy.MAX_DETAILS) {
                            hasMore = true
                            break
                        }
                        val rawData = if (cursor.isNull(1)) "" else cursor.getString(1).orEmpty()
                        val rawMime = if (cursor.isNull(4)) "" else cursor.getString(4).orEmpty()
                        val clippedData = RecordPolicy.clip(rawData, RecordPolicy.MAX_PATH_BYTES)
                        val clippedMime = RecordPolicy.clip(rawMime, RecordPolicy.MAX_MIME_BYTES)
                        if (clippedData != rawData || clippedMime != rawMime) {
                            anyClipped = true
                        }
                        data += clippedData
                        mimeType += clippedMime
                    }
                }
            }

            MediaTables.FILES, MediaTables.FILES_ID -> Unit // Selection arguments are not proof of affected paths.
            else -> Unit
        }

        // There is a system confirm dialog before deletion, thus we don't intercept delete operation.

        /** RECORD - use async insert */
        if (service.recordingEnabled) {
            service.insertRecordAsync(
                MediaProviderRecord(
                    0,
                    System.currentTimeMillis(),
                    callingPackage,
                    match,
                    OP_DELETE,
                    data,
                    mimeType,
                    MutableList(data.size) { false },
                    sampleKind = if (data.isEmpty()) RecordPolicy.SAMPLE_NONE else RecordPolicy.SAMPLE_DETAILS,
                    detailsTruncated = hasMore || anyClipped,
                )
            )
        }
    }

    private val TYPE_DELETE: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) 3 else 2
}
