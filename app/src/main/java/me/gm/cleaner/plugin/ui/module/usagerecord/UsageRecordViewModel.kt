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

package me.gm.cleaner.plugin.ui.module.usagerecord

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_DELETE
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_INSERT
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_QUERY
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import me.gm.cleaner.plugin.dao.RootPreferences
import me.gm.cleaner.plugin.ktx.getValue
import me.gm.cleaner.plugin.ktx.setValue
import me.gm.cleaner.plugin.ui.module.BinderViewModel
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.Optional

class UsageRecordViewModel(
    application: Application,
    private val binderViewModel: BinderViewModel,
) : AndroidViewModel(application) {
    private val tag = "MPM/UsageRecordVM"
    private val _storageState = MutableStateFlow("starting")
    val storageState: StateFlow<String> = _storageState.asStateFlow()
    private val _droppedCount = MutableStateFlow(0L)
    val droppedCount: StateFlow<Long> = _droppedCount.asStateFlow()

    // Cache for package info to avoid repeated Binder calls (supports negative lookups safely)
    private val packageInfoCache = HashMap<String, Optional<PackageInfo>>()

    private val pipeline = UsageRecordPipeline(
        scope = viewModelScope,
        isHideQueryFlow = RootPreferences.isHideQueryFlowable.asFlow(),
        isHideInsertFlow = RootPreferences.isHideInsertFlowable.asFlow(),
        isHideDeleteFlow = RootPreferences.isHideDeleteFlowable.asFlow(),
        loadRecords = { params ->
            val (start, end) = calculateSelectedTime(params.date)
            load(
                start = start,
                end = end,
                isHideQuery = params.isHideQuery,
                isHideInsert = params.isHideInsert,
                isHideDelete = params.isHideDelete,
            )
        },
    )

    val isSearchingFlow: StateFlow<Boolean> = pipeline.isSearchingFlow
    var isSearching: Boolean
        get() = pipeline.isSearching
        set(value) {
            pipeline.isSearching = value
        }
    val queryTextFlow: StateFlow<String> = pipeline.queryTextFlow
    var queryText: String
        get() = pipeline.queryText
        set(value) {
            pipeline.queryText = value
        }
    val selectedDateFlow: StateFlow<LocalDate> = pipeline.selectedDateFlow
    val recordsFlow: Flow<UsageRecordState> = pipeline.recordsFlow

    fun selectDate(date: LocalDate) {
        pipeline.selectDate(date)
    }

    fun stepDate(days: Long) {
        pipeline.stepDate(days)
    }

    fun toggleSearch() {
        pipeline.toggleSearch()
    }

    fun reload() {
        pipeline.reload()
    }

    fun onMediaChanged() {
        pipeline.onMediaChanged()
    }

    /**
     * Find the start and the end epoch millis of a local calendar day.
     */
    private fun calculateSelectedTime(date: LocalDate): Pair<Long, Long> {
        val zone = ZoneId.systemDefault()
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
        return start to end
    }

    private suspend inline fun queryRecord(
        start: Long, end: Long, operations: List<Int>
    ): List<MediaProviderRecord> = withContext(Dispatchers.IO) {
        if (!binderViewModel.pingBinder()) {
            Log.d(tag, "Skipping usage record query because module binder is unavailable")
            return@withContext emptyList()
        }
        val projection = operations.map { it.toString() }.toTypedArray()
        val selection = start.toString()
        val sortOrder = end.toString()

        runCatching {
            getApplication<Application>().contentResolver.query(
                MediaStore.Images.Media.INTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                sortOrder
            )?.use { cursor ->
                MediaProviderRecord.convert(cursor)
            }
        }.onFailure { throwable ->
            Log.w(tag, "Usage record query failed, returning empty result", throwable)
        }.getOrNull()?.let { records ->
            return@withContext records
        }
        return@withContext emptyList()
    }

    private suspend fun load(
        start: Long, end: Long,
        isHideQuery: Boolean, isHideInsert: Boolean, isHideDelete: Boolean
    ): List<MediaProviderRecord> = withContext(Dispatchers.IO) {
        val statusJson = runCatching {
            JSONObject(binderViewModel.recordStorageStatus())
        }.getOrNull()
        _storageState.value = statusJson?.optString("state", "error") ?: "error"
        _droppedCount.value = statusJson?.optLong("dropped", 0L) ?: 0L
        val operations = buildEnabledOperations(isHideQuery, isHideInsert, isHideDelete)
        if (operations.isEmpty()) {
            return@withContext emptyList()
        }
        val packageManager = getApplication<Application>().packageManager
        queryRecord(start, end, operations).map { record ->
            val cached = synchronized(packageInfoCache) {
                packageInfoCache[record.packageName]
            }
            val pi = if (cached != null) {
                cached.orElse(null)
            } else {
                val resolved = runCatching {
                    // Try local PackageManager first (faster than Binder)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        packageManager.getPackageInfo(
                            record.packageName,
                            PackageManager.PackageInfoFlags.of(0),
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        packageManager.getPackageInfo(record.packageName, 0)
                    }
                }.getOrNull() ?: binderViewModel.getPackageInfo(record.packageName)
                synchronized(packageInfoCache) {
                    packageInfoCache[record.packageName] = Optional.ofNullable(resolved)
                }
                resolved
            }
            record.packageInfo = pi
            record.label = pi?.applicationInfo?.loadLabel(packageManager)?.toString()
            record
        }
    }

    override fun onCleared() {
        super.onCleared()
        synchronized(packageInfoCache) {
            packageInfoCache.clear()
        }
        pipeline.cancel()
    }

    companion object {
        fun provideFactory(
            application: Application, binderViewModel: BinderViewModel
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return UsageRecordViewModel(application, binderViewModel) as T
            }
        }
    }
}

internal fun buildEnabledOperations(
    isHideQuery: Boolean,
    isHideInsert: Boolean,
    isHideDelete: Boolean,
): List<Int> = buildList(3) {
    if (!isHideQuery) add(OP_QUERY)
    if (!isHideInsert) add(OP_INSERT)
    if (!isHideDelete) add(OP_DELETE)
}

internal class UsageRecordPipeline(
    scope: CoroutineScope,
    isHideQueryFlow: StateFlow<Boolean>,
    isHideInsertFlow: StateFlow<Boolean>,
    isHideDeleteFlow: StateFlow<Boolean>,
    private val loadRecords: suspend (UsageRecordQueryParams) -> List<MediaProviderRecord>,
    private val todayProvider: () -> LocalDate = { LocalDate.now() },
    private val filterDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val _isSearchingFlow: MutableStateFlow<Boolean> = MutableStateFlow(false)
    val isSearchingFlow: StateFlow<Boolean> = _isSearchingFlow.asStateFlow()
    var isSearching: Boolean by _isSearchingFlow

    private val _queryTextFlow: MutableStateFlow<String> = MutableStateFlow("")
    val queryTextFlow: StateFlow<String> = _queryTextFlow.asStateFlow()
    var queryText: String by _queryTextFlow

    private val _selectedDateFlow: MutableStateFlow<LocalDate> = MutableStateFlow(todayProvider())
    val selectedDateFlow: StateFlow<LocalDate> = _selectedDateFlow.asStateFlow()

    private val _refreshTriggerFlow: MutableStateFlow<Long> = MutableStateFlow(0L)
    private val _recordsFlow = MutableStateFlow<UsageRecordState>(UsageRecordState.Loading)

    val recordsFlow: Flow<UsageRecordState> =
        combine(_recordsFlow, _isSearchingFlow, _queryTextFlow) { source, isSearching, queryText ->
            when (source) {
                is UsageRecordState.Loading -> UsageRecordState.Loading
                is UsageRecordState.Done -> withContext(filterDispatcher) {
                    var sequence = source.list.asSequence()
                    if (isSearching && queryText.isNotBlank()) {
                        sequence = sequence.filter {
                            it.data.any { data -> data.contains(queryText, true) } ||
                                it.label?.contains(queryText, true) == true ||
                                it.packageName.contains(queryText, true)
                        }
                    }
                    UsageRecordState.Done(sequence.toList(), isRefreshing = source.isRefreshing)
                }
            }
        }

    private var lastLoadedParams: UsageRecordQueryParams? = null

    private val loadJob: Job = scope.launch {
        combine(
            isHideQueryFlow,
            isHideInsertFlow,
            isHideDeleteFlow,
            _selectedDateFlow,
            _refreshTriggerFlow,
        ) { isHideQuery, isHideInsert, isHideDelete, selectedDate, refreshToken ->
            UsageRecordLoadRequest(
                params = UsageRecordQueryParams(
                    date = selectedDate,
                    isHideQuery = isHideQuery,
                    isHideInsert = isHideInsert,
                    isHideDelete = isHideDelete,
                ),
                refreshToken = refreshToken,
            )
        }.collectLatest { request ->
            val paramsChanged = lastLoadedParams != null && lastLoadedParams != request.params
            if (paramsChanged) {
                _recordsFlow.value = UsageRecordState.Loading
            } else {
                _recordsFlow.update { current ->
                    when (current) {
                        is UsageRecordState.Loading -> UsageRecordState.Loading
                        is UsageRecordState.Done -> current.copy(isRefreshing = true)
                    }
                }
            }
            try {
                val records = loadRecords(request.params)
                lastLoadedParams = request.params
                _recordsFlow.value = UsageRecordState.Done(records, isRefreshing = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                _recordsFlow.update { current ->
                    when (current) {
                        is UsageRecordState.Loading -> UsageRecordState.Done(emptyList(), isRefreshing = false)
                        is UsageRecordState.Done -> current.copy(isRefreshing = false)
                    }
                }
            }
        }
    }

    fun selectDate(date: LocalDate) {
        _selectedDateFlow.value = date
    }

    fun stepDate(days: Long) {
        val today = todayProvider()
        val candidate = _selectedDateFlow.value.plusDays(days)
        _selectedDateFlow.value = if (candidate.isAfter(today)) today else candidate
    }

    fun toggleSearch() {
        val nextSearching = !_isSearchingFlow.value
        _isSearchingFlow.value = nextSearching
        if (!nextSearching) {
            _queryTextFlow.value = ""
        }
    }

    fun reload() {
        _refreshTriggerFlow.update { it + 1L }
    }

    fun onMediaChanged() {
        if (_selectedDateFlow.value == todayProvider()) {
            reload()
        }
    }

    fun cancel() {
        loadJob.cancel()
    }
}

internal data class UsageRecordQueryParams(
    val date: LocalDate,
    val isHideQuery: Boolean,
    val isHideInsert: Boolean,
    val isHideDelete: Boolean,
)

private data class UsageRecordLoadRequest(
    val params: UsageRecordQueryParams,
    val refreshToken: Long,
)

sealed class UsageRecordState {
    data object Loading : UsageRecordState()
    data class Done(
        val list: List<MediaProviderRecord>,
        val isRefreshing: Boolean = false,
    ) : UsageRecordState()
}
