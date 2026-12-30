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
import android.provider.MediaStore
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.BuildConfig
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_DELETE
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_INSERT
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_QUERY
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import me.gm.cleaner.plugin.dao.RootPreferences
import me.gm.cleaner.plugin.ktx.getValue
import me.gm.cleaner.plugin.ktx.setValue
import me.gm.cleaner.plugin.model.ModuleActivationState
import me.gm.cleaner.plugin.model.ScopeTargetResolver
import me.gm.cleaner.plugin.ui.module.BinderViewModel
import me.gm.cleaner.plugin.util.ModuleActivationStore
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

    private val _isSearchingFlow: MutableStateFlow<Boolean> = MutableStateFlow(false)
    val isSearchingFlow: StateFlow<Boolean> = _isSearchingFlow.asStateFlow()
    var isSearching: Boolean by _isSearchingFlow
    private val _queryTextFlow: MutableStateFlow<String> = MutableStateFlow("")
    val queryTextFlow: StateFlow<String> = _queryTextFlow.asStateFlow()
    var queryText: String by _queryTextFlow
    private val _selectedDateFlow: MutableStateFlow<LocalDate> = MutableStateFlow(LocalDate.now())
    val selectedDateFlow: StateFlow<LocalDate> = _selectedDateFlow.asStateFlow()

    fun selectDate(date: LocalDate) {
        _selectedDateFlow.value = date
    }

    private val _recordsFlow = MutableStateFlow<UsageRecordState>(UsageRecordState.Loading)
    val recordsFlow =
        combine(_recordsFlow, _isSearchingFlow, _queryTextFlow) { source, isSearching, queryText ->
            when (source) {
                is UsageRecordState.Loading -> UsageRecordState.Loading
                is UsageRecordState.Disconnected -> source
                is UsageRecordState.Done -> withContext(Dispatchers.Default) {
                    var sequence = source.list.asSequence()
                    if (isSearching) {
                        sequence = sequence.filter {
                            it.data.any { data -> data.contains(queryText, true) } ||
                                it.label?.contains(queryText, true) == true ||
                                it.packageName.contains(queryText, true)
                        }
                    }
                    UsageRecordState.Done(sequence.toList())
                }
            }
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

    // Cache for package info to avoid repeated Binder calls (supports negative lookups safely)
    private val packageInfoCache = HashMap<String, Optional<PackageInfo>>()

    private suspend fun load(
        start: Long, end: Long,
        isHideQuery: Boolean, isHideInsert: Boolean, isHideDelete: Boolean
    ): UsageRecordState = withContext(Dispatchers.IO) {
        val packageManager = getApplication<Application>().packageManager
        if (!binderViewModel.pingBinder()) {
            _storageState.value = STORAGE_STATE_DISCONNECTED
            _droppedCount.value = 0L
            val activationState = ModuleActivationState.resolve(
                frameworkConnected = ModuleActivationStore.frameworkConnected.value,
                providerConnected = false,
                providerVersion = 0,
                installedVersion = BuildConfig.VERSION_CODE,
            )
            val detectedPackage = ScopeTargetResolver.resolvePrimaryMediaProvider(packageManager)
            return@withContext UsageRecordState.Disconnected(
                activationState = activationState,
                mediaProviderPackage = detectedPackage,
            )
        }
        val statusJson = runCatching {
            JSONObject(binderViewModel.recordStorageStatus())
        }.getOrNull()
        _storageState.value = statusJson?.optString("state", "error") ?: "error"
        _droppedCount.value = statusJson?.optLong("dropped", 0L) ?: 0L
        val operations = mutableListOf<Int>()
        if (!isHideQuery) {
            operations += OP_QUERY
        }
        if (!isHideInsert) {
            operations += OP_INSERT
        }
        if (!isHideDelete) {
            operations += OP_DELETE
        }
        val records = queryRecord(start, end, operations).map { record ->
            val cached = synchronized(packageInfoCache) {
                packageInfoCache[record.packageName]
            }
            val pi = if (cached != null) {
                cached.orElse(null)
            } else {
                val resolved = runCatching {
                    // Try local PackageManager first (faster than Binder)
                    packageManager.getPackageInfo(record.packageName, 0)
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
        UsageRecordState.Done(records)
    }

    private val isHideQueryFlow: StateFlow<Boolean> = RootPreferences.isHideQueryFlowable.asFlow()
    private val isHideInsertFlow: StateFlow<Boolean> = RootPreferences.isHideInsertFlowable.asFlow()
    private val isHideDeleteFlow: StateFlow<Boolean> = RootPreferences.isHideDeleteFlowable.asFlow()
    private var reloadJob: Job? = null

    fun reload() {
        reloadJob?.cancel()
        _recordsFlow.value = UsageRecordState.Loading
        reloadJob = viewModelScope.launch {
            val (start, end) = calculateSelectedTime(_selectedDateFlow.value)
            _recordsFlow.value = load(
                start, end,
                isHideQueryFlow.value,
                isHideInsertFlow.value,
                isHideDeleteFlow.value,
            )
        }
    }

    // Listen to filter preferences changes and reload data automatically
    private var filterPreferencesJob = viewModelScope.launch {
        combine(
            isHideQueryFlow,
            isHideInsertFlow,
            isHideDeleteFlow,
            _selectedDateFlow,
        ) { isHideQuery, isHideInsert, isHideDelete, selectedDate ->
            UsageRecordQueryParams(selectedDate, isHideQuery, isHideInsert, isHideDelete)
        }.collectLatest { params ->
            _recordsFlow.value = UsageRecordState.Loading
            val (start, end) = calculateSelectedTime(params.date)
            _recordsFlow.value = load(
                start,
                end,
                params.isHideQuery,
                params.isHideInsert,
                params.isHideDelete,
            )
        }
    }

    private var connectionObserverJob = viewModelScope.launch {
        binderViewModel.connectionGeneration.drop(1).collect {
            reload()
        }
    }

    private var frameworkObserverJob = viewModelScope.launch {
        ModuleActivationStore.frameworkConnected.drop(1).collect {
            if (_recordsFlow.value is UsageRecordState.Disconnected) {
                reload()
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        synchronized(packageInfoCache) {
            packageInfoCache.clear()
        }
        reloadJob?.cancel()
        filterPreferencesJob.cancel()
        connectionObserverJob.cancel()
        frameworkObserverJob.cancel()
    }

    companion object {
        const val STORAGE_STATE_DISCONNECTED = "disconnected"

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

private data class UsageRecordQueryParams(
    val date: LocalDate,
    val isHideQuery: Boolean,
    val isHideInsert: Boolean,
    val isHideDelete: Boolean,
)

sealed class UsageRecordState {
    data object Loading : UsageRecordState()
    data class Disconnected(
        val activationState: ModuleActivationState,
        val mediaProviderPackage: String,
    ) : UsageRecordState()
    data class Done(val list: List<MediaProviderRecord>) : UsageRecordState()
}
