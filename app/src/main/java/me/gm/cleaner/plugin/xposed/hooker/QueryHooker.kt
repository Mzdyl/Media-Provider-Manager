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
import android.content.ContentResolver
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import androidx.core.os.bundleOf
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import me.gm.cleaner.plugin.BuildConfig
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_QUERY
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import me.gm.cleaner.plugin.model.Template
import me.gm.cleaner.plugin.recording.RecordPolicy
import me.gm.cleaner.plugin.util.L
import me.gm.cleaner.plugin.xposed.ManagerService
import me.gm.cleaner.plugin.xposed.hooker.QueryCircuitBreaker.Companion.RECOVERED
import me.gm.cleaner.plugin.xposed.hooker.QueryCircuitBreaker.Companion.TRIPPED
import me.gm.cleaner.plugin.xposed.hooker.QueryCircuitBreaker.Companion.TRIPPED_NOW
import me.gm.cleaner.plugin.xposed.util.Reflection
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Consumer
import java.util.function.Function

class QueryHooker(
    private val service: ManagerService,
    private val framework: XposedInterface,
) : Hooker, MediaProviderHooker {

    override fun intercept(chain: Chain): Any? {
        val prepared = try {
            prepareQuery(chain)
        } catch (t: Throwable) {
            L.e("QueryHooker", "Failed to prepare query hook; allowing original query", t)
            null
        }
        if (prepared is ClientQuery) return prepared.cursor
        if (prepared is Bypassed) return chain.proceed()
        val state = prepared as? QueryState ?: return chain.proceed()
        val outcome = QueryCall.execute(framework, chain, state.arguments, state.sqlFilterApplied)
        val result = outcome.value
        outcome.filterFailure?.let { failure ->
            L.e(
                "QueryHooker",
                "MediaProvider rejected query filter for ${state.callingPackage} " +
                    "at ${state.uri} (table=${state.table}); returned the unfiltered query instead",
                failure,
            )
        }
        if (result is Cursor) {
            try {
                handleQueryResult(chain, if (outcome.filterFailure == null) state else state.copy(sqlFilterApplied = false, mediaTypeFilterApplied = false))
            } catch (t: Throwable) {
                L.e("QueryHooker", "Failed to record query result; returning original cursor", t)
            }
        }
        return result
    }

    private fun prepareQuery(param: Chain): PreparedQuery? {
        if (param.args.size < 4 || param.isFuseThread) return null
        val callingPackage = param.resolveNonSystemCallingPackage() ?: return null

        val uri = param.args[0] as? Uri ?: return null
        val queryArgs = param.args[2] as? Bundle ?: Bundle.EMPTY
        val signal = param.args[3] as? CancellationSignal

        // The module's own client channel is rare and needs the resolved arguments.
        if (isClientQuery(callingPackage, uri)) {
            return ClientQuery(
                handleClientQuery(
                    extractProjection(param.args[1]),
                    resolveQueryArgs(param, uri, queryArgs, callingPackage),
                )
            )
        }

        // Fast-path exit when neither rules nor recording apply: zero reflection and zero breaker work.
        val templates = service.ruleSp.templates.getFilteredTemplates("query", callingPackage)
        val recordingEnabled = service.recordingEnabled
        if (templates.isEmpty() && !recordingEnabled) return null

        // Rate check before reflection or bundle copy: unregulated runaway callers bypass completely,
        // while regulated packages throttle diagnostic recording while keeping SQL filtering active.
        val regulated = templates.isNotEmpty()
        val shouldRecord = when (service.queryCircuitBreaker.record(callingPackage)) {
            TRIPPED -> {
                recordCircuitEvent(callingPackage, tripped = true, regulated = regulated)
                if (!regulated) return Bypassed
                false
            }

            TRIPPED_NOW -> {
                if (!regulated) return Bypassed
                false
            }

            RECOVERED -> {
                recordCircuitEvent(callingPackage, tripped = false, regulated = regulated)
                recordingEnabled
            }

            else -> recordingEnabled
        }

        val table = try {
            param.matchUri(uri, param.isCallingPackageAllowedHidden)
        } catch (t: Throwable) {
            dlog { "Skipping query hook because matchUri failed for $uri: $t" }
            return null
        }

        if (QueryFilter.isVirtualImageEndpoint(table) && QueryFilter.blocksFixedImageTable(templates)) {
            if (shouldRecord) {
                try {
                    val ticket = service.queryRecordTicket(callingPackage, table, filtered = true)
                    if (ticket != null) {
                        val uriText = uri.toString()
                        val clippedUri = RecordPolicy.clip(uriText, RecordPolicy.MAX_PATH_BYTES)
                        service.insertRecordAsync(
                            MediaProviderRecord(
                                id = 0,
                                timeMillis = ticket.time,
                                packageName = callingPackage,
                                match = table,
                                operation = OP_QUERY,
                                data = listOf(clippedUri),
                                mimeType = listOf("image/*"),
                                intercepted = listOf(true),
                                sampleKind = RecordPolicy.SAMPLE_DETAILS,
                                detailsTruncated = clippedUri != uriText,
                                filterApplied = true,
                            ),
                            ticket,
                        )
                    }
                } catch (t: Throwable) {
                    L.e("QueryHooker", "Failed to record blocked virtual image query", t)
                }
            }
            return ClientQuery(
                MatrixCursor(extractProjection(param.args[1]) ?: arrayOf(FileColumns._ID, FileColumns.DATA))
            )
        }

        val sqlFilter = QueryFilter.build(templates, table)
        if (sqlFilter == null && !shouldRecord) return null

        val filteredQueryArgs = sqlFilter?.let {
            val filteredQueryArgs = Bundle(queryArgs)
            val rawSelection = filteredQueryArgs.getString(ContentResolver.QUERY_ARG_SQL_SELECTION)
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                !rawSelection.isNullOrEmpty() &&
                rawSelection.contains("GROUP BY", ignoreCase = true) &&
                runCatching { callingTargetSdkVersion(param, callingPackage) }
                    .getOrDefault(Build.VERSION_CODES.CUR_DEVELOPMENT) < Build.VERSION_CODES.Q
            ) {
                runCatching {
                    val databaseUtilsClass = Reflection.findClass(
                        "com.android.providers.media.util.DatabaseUtils",
                        service.classLoader,
                    )
                    Reflection.callStaticMethod(
                        databaseUtilsClass,
                        "recoverAbusiveSelection",
                        filteredQueryArgs,
                    )
                }.onFailure { t ->
                    dlog { "Unable to recover abusive selection before merging query filter: $t" }
                }
            }
            val mergedSelection = QueryFilter.merge(
                filteredQueryArgs.getString(ContentResolver.QUERY_ARG_SQL_SELECTION),
                filteredQueryArgs.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS),
                it,
            )
            filteredQueryArgs.putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                mergedSelection.clause,
            )
            filteredQueryArgs.putStringArray(
                ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                mergedSelection.arguments.toTypedArray(),
            )
            filteredQueryArgs
        }

        val arguments = param.args.toTypedArray()
        if (filteredQueryArgs != null) arguments[2] = filteredQueryArgs
        return QueryState(
            uri = uri,
            rawQueryArgs = queryArgs,
            signal = signal,
            callingPackage = callingPackage,
            table = table,
            templates = templates,
            shouldRecord = shouldRecord,
            arguments = arguments,
            sqlFilterApplied = sqlFilter != null,
            mediaTypeFilterApplied = sqlFilter?.filtersMediaTypes == true,
        )
    }

    private fun resolveQueryArgs(
        param: Chain,
        uri: Uri,
        queryArgs: Bundle,
        callingPackage: String,
    ): Bundle {
        val query = Bundle(queryArgs).apply { remove(INCLUDED_DEFAULT_DIRECTORIES) }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return query

        val honoredArgs = Consumer<String> { }
        try {
            val databaseUtilsClass = Reflection.findClass(
                "com.android.providers.media.util.DatabaseUtils",
                service.classLoader,
            )
            Reflection.callStaticMethod(
                databaseUtilsClass,
                "resolveQueryArgs",
                query,
                honoredArgs,
                Function<String, String> { value ->
                    Reflection.callMethod(
                        param.provider,
                        "ensureCustomCollator",
                        value,
                    ) as String
                },
            )

            val targetSdkVersion = callingTargetSdkVersion(param, callingPackage)
            if (targetSdkVersion < Build.VERSION_CODES.R) {
                Reflection.callStaticMethod(databaseUtilsClass, "recoverAbusiveSortOrder", query)
                Reflection.callStaticMethod(databaseUtilsClass, "recoverAbusiveLimit", uri, query)
            }
            if (targetSdkVersion < Build.VERSION_CODES.Q) {
                Reflection.callStaticMethod(databaseUtilsClass, "recoverAbusiveSelection", query)
            }
        } catch (t: Throwable) {
            dlog { "Unable to normalize auxiliary query arguments: $t" }
        }
        return query
    }

    /** An app's target SDK never changes while it is installed; resolve it once per package. */
    private fun callingTargetSdkVersion(param: Chain, callingPackage: String): Int {
        targetSdkCache[callingPackage]?.let { return it }
        val version = Reflection.callMethod(
            param.provider,
            "getCallingPackageTargetSdkVersion",
        ) as Int
        if (targetSdkCache.size >= CACHE_LIMIT) targetSdkCache.clear()
        targetSdkCache[callingPackage] = version
        return version
    }

    /**
     * Surfaces a breaker transition in logs and the usage record.
     */
    private fun recordCircuitEvent(callingPackage: String, tripped: Boolean, regulated: Boolean) {
        val breaker = service.queryCircuitBreaker
        val windowCount = breaker.takeTripWindowCount(callingPackage)
        val suppressed = if (tripped) 0L else breaker.takeSuppressed(callingPackage)
        L.alwaysWarn(
            "QueryHooker",
            if (tripped) {
                val action = if (regulated) {
                    "throttling diagnostics while keeping query filter active"
                } else {
                    "bypassing unfiltered query hook"
                }
                "Circuit breaker tripped for $callingPackage after $windowCount queries in one minute; " +
                    "$action for ${breaker.cooldownMillis / 1000}s"
            } else {
                "Circuit breaker recovered for $callingPackage; skipped $suppressed queries while tripped"
            },
        )
        if (!service.recordingEnabled) return
        if (!tripped && suppressed == 0L) return
        service.insertRecordAsync(
            MediaProviderRecord(
                id = 0,
                timeMillis = System.currentTimeMillis(),
                packageName = callingPackage,
                match = MATCH_NONE,
                operation = OP_QUERY,
                data = emptyList(),
                mimeType = emptyList(),
                intercepted = emptyList(),
                eventCount = maxOf(1L, suppressed).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                sampleKind = if (tripped) {
                    RecordPolicy.SAMPLE_CIRCUIT_TRIPPED
                } else {
                    RecordPolicy.SAMPLE_CIRCUIT_RECOVERED
                },
                filterApplied = regulated,
            ),
        )
    }

    private fun handleQueryResult(
        param: Chain,
        state: QueryState,
    ) {
        if (!state.shouldRecord) return

        val ticket = service.queryRecordTicket(state.callingPackage, state.table, state.sqlFilterApplied) ?: return
        val sample = if (ticket.capture) runCatching {
            queryAuxiliaryRows(param, state, RecordPolicy.MAX_DETAILS + 1)
        }.onFailure { L.e("QueryHooker", "Could not collect diagnostic sample", it) }.getOrNull() else null
        val rows = sample.orEmpty().take(RecordPolicy.MAX_DETAILS)
        service.insertRecordAsync(MediaProviderRecord(
            id = 0, timeMillis = ticket.time, packageName = state.callingPackage,
            match = state.table, operation = OP_QUERY,
            data = rows.map { it.data }, mimeType = rows.map { it.mimeType },
            intercepted = rows.map { it.intercepted },
            sampleKind = if (sample != null) RecordPolicy.SAMPLE_DETAILS else RecordPolicy.SAMPLE_NONE,
            detailsTruncated = sample.orEmpty().size > RecordPolicy.MAX_DETAILS || rows.any { it.truncated },
            filterApplied = state.sqlFilterApplied,
        ), ticket)
    }

    @SuppressLint("InlinedApi")
    private fun queryAuxiliaryRows(
        param: Chain,
        state: QueryState,
        maxRows: Int,
    ): List<MediaRow>? {
        val helper = try {
            Reflection.callMethod(param.provider, "getDatabaseForUri", state.uri)
        } catch (t: Throwable) {
            dlog { "Unable to resolve database for auxiliary query: $t" }
            return null
        }
        val query = resolveQueryArgs(param, state.uri, state.rawQueryArgs, state.callingPackage)
        val requestedLimit = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            query.getString(ContentResolver.QUERY_ARG_SQL_LIMIT) else state.uri.getQueryParameter("limit")
        val limit = RecordPolicy.capSqlLimit(requestedLimit, maxRows) ?: return null
        val limitedQuery = Bundle(query).apply {
            putString(ContentResolver.QUERY_ARG_SQL_LIMIT, limit)
            remove(ContentResolver.QUERY_ARG_LIMIT)
            remove(ContentResolver.QUERY_ARG_OFFSET)
        }
        val honoredArgs = Consumer<String> { }
        val queryBuilder = callGetQueryBuilder(
            param.provider,
            TYPE_QUERY,
            state.table,
            state.uri,
            Bundle(limitedQuery),
            honoredArgs,
        ) ?: return null
        val projection = buildList {
            add(FileColumns._ID)
            add(FileColumns.DATA)
            if (QueryFilter.hasMimeTypeColumn(state.table)) add(FileColumns.MIME_TYPE)
            if (QueryFilter.needsMediaTypeColumn(state.table)) add(FileColumns.MEDIA_TYPE)
        }.toTypedArray()

        val cursor = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Reflection.callMethod(
                    queryBuilder,
                    "query",
                    helper,
                    projection,
                    Bundle(limitedQuery),
                    state.signal,
                )
            } else {
                val selection = query.getString(ContentResolver.QUERY_ARG_SQL_SELECTION)
                val selectionArgs = query.getStringArray(
                    ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                )
                val sortOrder = query.getString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER)
                val groupBy = if (state.table == MediaTables.AUDIO_ARTISTS_ID_ALBUMS) {
                    "audio.album_id"
                } else {
                    null
                }
                Reflection.callMethod(
                    queryBuilder,
                    "query",
                    Reflection.callMethod(helper, "getWritableDatabase"),
                    projection,
                    selection,
                    selectionArgs,
                    groupBy,
                    null,
                    sortOrder,
                    limit,
                    state.signal,
                )
            } as Cursor
        } catch (e: OperationCanceledException) {
            dlog { "Auxiliary query cancelled: $e" }
            return null
        } catch (t: Throwable) {
            dlog { "Auxiliary query failed: $t" }
            return null
        }

        return cursor.use {
            val dataColumn = it.getColumnIndex(FileColumns.DATA)
            val mimeTypeColumn = it.getColumnIndex(FileColumns.MIME_TYPE)
            val mediaTypeColumn = it.getColumnIndex(FileColumns.MEDIA_TYPE)
            val rows = ArrayList<MediaRow>(maxRows)
            while (rows.size < maxRows && it.moveToNext()) {
                val data = it.stringOrNull(dataColumn)
                val mimeType = it.stringOrNull(mimeTypeColumn)
                val mediaType = if (mediaTypeColumn >= 0 && !it.isNull(mediaTypeColumn)) it.getInt(mediaTypeColumn) else null
                val blocked = state.sqlFilterApplied && QueryFilter.rejectsSample(
                    state.templates, state.table, data, mimeType, mediaType,
                )
                val pathSample = RecordPolicy.clip(data.orEmpty(), RecordPolicy.MAX_PATH_BYTES)
                val mimeSample = RecordPolicy.clip(mimeType.orEmpty(), RecordPolicy.MAX_MIME_BYTES)
                rows += MediaRow(pathSample, mimeSample, blocked,
                    pathSample != data.orEmpty() || mimeSample != mimeType.orEmpty())
            }
            rows
        }
    }

    private fun Cursor.stringOrNull(column: Int): String? =
        if (column >= 0 && !isNull(column)) getString(column) else null

    private fun isClientQuery(callingPackage: String, uri: Uri): Boolean =
        callingPackage == BuildConfig.APPLICATION_ID &&
            service.isAuthorizedCaller() &&
            uri == MediaStore.Images.Media.INTERNAL_CONTENT_URI

    private fun handleClientQuery(table: Array<String>?, queryArgs: Bundle): Cursor {
        if (table == null || queryArgs.isEmpty) {
            return MatrixCursor(arrayOf("binder")).apply {
                extras = bundleOf(BINDER_EXTRA_KEY to service)
            }
        }

        val start = queryArgs.getString(ContentResolver.QUERY_ARG_SQL_SELECTION)?.toLongOrNull()
            ?: return MatrixCursor(MediaProviderRecordColumns.ALL)
        val end = queryArgs.getString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER)?.toLongOrNull()
            ?: return MatrixCursor(MediaProviderRecordColumns.ALL)
        val operations = table.mapNotNull { it.toIntOrNull() }
            .filter { it in OP_QUERY..me.gm.cleaner.plugin.dao.MediaProviderOperation.OP_DELETE }
            .distinct()
            .toIntArray()
        if (operations.isEmpty()) return MatrixCursor(MediaProviderRecordColumns.ALL)

        @Suppress("WrongConstant")
        return service.loadRecords(start, end, operations)
    }

    private sealed interface PreparedQuery

    /** The package is tripped: run the original query untouched. */
    private object Bypassed : PreparedQuery

    private data class ClientQuery(val cursor: Cursor) : PreparedQuery

    private data class QueryState(
        val uri: Uri,
        val rawQueryArgs: Bundle,
        val signal: CancellationSignal?,
        val callingPackage: String,
        val table: Int,
        val templates: List<Template>,
        val shouldRecord: Boolean,
        val arguments: Array<Any?>,
        val sqlFilterApplied: Boolean,
        val mediaTypeFilterApplied: Boolean,
    ) : PreparedQuery

    private data class MediaRow(val data: String, val mimeType: String, val intercepted: Boolean, val truncated: Boolean)

    private object MediaProviderRecordColumns {
        val ALL = arrayOf(
            "id",
            "time_millis",
            "package_name",
            "match",
            "operation",
            "data",
            "mime_type",
            "intercepted",
        )
    }

    companion object {
        private const val BINDER_EXTRA_KEY = "me.gm.cleaner.plugin.cursor.extra.BINDER"
        private const val INCLUDED_DEFAULT_DIRECTORIES = "android:included-default-directories"
        private const val TYPE_QUERY = 0
        private const val MATCH_NONE = 0
        private const val CACHE_LIMIT = 256

        internal fun extractProjection(arg: Any?): Array<String>? =
            (arg as? Array<*>)
                ?.mapNotNull { it as? String }
                ?.toTypedArray()
    }

    private val targetSdkCache = ConcurrentHashMap<String, Int>()
}
