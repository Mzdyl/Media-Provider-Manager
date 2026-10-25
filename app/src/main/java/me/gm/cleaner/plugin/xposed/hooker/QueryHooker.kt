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

import android.content.ContentResolver
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import androidx.core.os.bundleOf
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import me.gm.cleaner.plugin.xposed.hooker.QueryCircuitBreaker.Companion.RECOVERED
import me.gm.cleaner.plugin.xposed.hooker.QueryCircuitBreaker.Companion.TRIPPED
import me.gm.cleaner.plugin.xposed.hooker.QueryCircuitBreaker.Companion.TRIPPED_NOW
import me.gm.cleaner.plugin.xposed.util.Reflection
import me.gm.cleaner.plugin.BuildConfig
import me.gm.cleaner.plugin.recording.RecordPolicy
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_QUERY
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import me.gm.cleaner.plugin.model.Template
import me.gm.cleaner.plugin.util.L
import me.gm.cleaner.plugin.xposed.ManagerService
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
        if (param.args.size < 4 || param.isFuseThread || param.isSystemCallingPackage) return null

        val uri = param.args[0] as? Uri ?: return null
        val projection = (param.args[1] as? Array<*>)
            ?.mapNotNull { it as? String }
            ?.toTypedArray()
        val queryArgs = param.args[2] as? Bundle ?: Bundle.EMPTY
        val signal = param.args[3] as? CancellationSignal
        val callingPackage = param.callingPackage
        if (callingPackage.isEmpty()) return null

        // The module's own client channel is rare and needs the resolved arguments.
        if (isClientQuery(callingPackage, uri)) {
            return ClientQuery(handleClientQuery(projection, resolveQueryArgs(param, uri, queryArgs, callingPackage)))
        }

        // Rate check before any reflection, template lookup or bundle copy: a runaway caller must
        // pay for nothing but its own counter (2026-10-25 incident: 380 queries/s from one app).
        when (service.queryCircuitBreaker.record(callingPackage)) {
            TRIPPED -> {
                recordCircuitEvent(callingPackage, tripped = true)
                return Bypassed
            }

            TRIPPED_NOW -> return Bypassed

            RECOVERED -> recordCircuitEvent(callingPackage, tripped = false)
        }

        val table = try {
            param.matchUri(uri, param.isCallingPackageAllowedHidden)
        } catch (t: Throwable) {
            dlog("Skipping query hook because matchUri failed for $uri: $t")
            return null
        }
        val templates = service.ruleSp.templates.getFilteredTemplates("query", callingPackage)
        val shouldRecord = service.recordingEnabled
        if (templates.isEmpty() && !shouldRecord) return null

        // Only a query that will actually be filtered or recorded pays for argument normalization.
        val query = resolveQueryArgs(param, uri, queryArgs, callingPackage)
        val sqlFilter = QueryFilter.build(templates, table)
        val filteredQueryArgs = sqlFilter?.let {
            val filteredQueryArgs = Bundle(queryArgs)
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
            query = query,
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
            dlog("Unable to normalize auxiliary query arguments: $t")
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
     * Surfaces a breaker transition in the usage record. Without this the user would see filtering
     * silently stop for a package with no explanation.
     */
    private fun recordCircuitEvent(callingPackage: String, tripped: Boolean) {
        val breaker = service.queryCircuitBreaker
        val windowCount = breaker.takeTripWindowCount(callingPackage)
        val suppressed = if (tripped) 0L else breaker.takeSuppressed(callingPackage)
        // Always logged; persisted only when the user keeps a usage record. A tripped package stops
        // being filtered, so a silent trip would be the worst possible outcome.
        L.w(
            "QueryHooker",
            if (tripped) {
                "Circuit breaker tripped for $callingPackage after $windowCount queries in one minute; " +
                    "passing its queries through unfiltered for ${breaker.cooldownMillis / 1000}s"
            } else {
                "Circuit breaker recovered for $callingPackage; skipped $suppressed queries while tripped"
            },
        )
        if (!service.recordingEnabled) return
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
                filterApplied = false,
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

    private fun queryAuxiliaryRows(
        param: Chain,
        state: QueryState,
        maxRows: Int,
    ): List<MediaRow>? {
        val helper = try {
            Reflection.callMethod(param.provider, "getDatabaseForUri", state.uri)
        } catch (t: Throwable) {
            dlog("Unable to resolve database for auxiliary query: $t")
            return null
        }
        val requestedLimit = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            state.query.getString(ContentResolver.QUERY_ARG_SQL_LIMIT) else state.uri.getQueryParameter("limit")
        val limit = RecordPolicy.capSqlLimit(requestedLimit, maxRows) ?: return null
        val limitedQuery = Bundle(state.query).apply {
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
            add(FileColumns._ID); add(FileColumns.DATA); add(FileColumns.MIME_TYPE)
            if (QueryFilter.needsMediaTypeColumn(state.table)) add(FileColumns.MEDIA_TYPE)
        }.toTypedArray()

        val cursor = try {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Reflection.callMethod(
                    queryBuilder,
                    "query",
                    helper,
                    projection,
                    Bundle(limitedQuery),
                    state.signal,
                )

                Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> {
                    val selection = state.query.getString(ContentResolver.QUERY_ARG_SQL_SELECTION)
                    val selectionArgs = state.query.getStringArray(
                        ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                    )
                    val sortOrder = state.query.getString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER)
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
                }

                else -> return null
            } as Cursor
        } catch (t: Throwable) {
            dlog("Auxiliary query failed: $t")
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
        val query: Bundle,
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
    }

    private val targetSdkCache = ConcurrentHashMap<String, Int>()
}
