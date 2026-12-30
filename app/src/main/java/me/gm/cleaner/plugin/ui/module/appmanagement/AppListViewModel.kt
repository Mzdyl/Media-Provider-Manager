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

package me.gm.cleaner.plugin.ui.module.appmanagement

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.dao.RootPreferences
import me.gm.cleaner.plugin.dao.RootPreferences.SORT_BY_APP_NAME
import me.gm.cleaner.plugin.dao.RootPreferences.SORT_BY_RULE_COUNT
import me.gm.cleaner.plugin.dao.RootPreferences.SORT_BY_UPDATE_TIME
import me.gm.cleaner.plugin.ktx.getValue
import me.gm.cleaner.plugin.ktx.setValue
import me.gm.cleaner.plugin.ui.module.BinderViewModel
import me.gm.cleaner.plugin.util.collatorComparator
import java.util.concurrent.atomic.AtomicLong

class AppListViewModel(
    application: Application,
    private val binderViewModel: BinderViewModel,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : AndroidViewModel(application) {
    private val _isSearchingFlow = MutableStateFlow(false)
    var isSearching: Boolean by _isSearchingFlow
    val isSearchingFlow: StateFlow<Boolean> = _isSearchingFlow.asStateFlow()
    private val _queryTextFlow = MutableStateFlow("")
    var queryText: String by _queryTextFlow
    val queryTextFlow: StateFlow<String> = _queryTextFlow.asStateFlow()
    private var loadJob: Job? = null
    private val loadGeneration = AtomicLong(0L)

    private val isHideSystemAppFlow = RootPreferences.isHideSystemAppFlowable.asFlow()
    private val isConfiguredOnlyFlow = RootPreferences.isConfiguredOnlyFlowable.asFlow()
    private val sortByFlow = RootPreferences.sortByFlowable.asFlow()
    private val filtersFlow =
        combine(
            _isSearchingFlow,
            _queryTextFlow,
            isHideSystemAppFlow,
            isConfiguredOnlyFlow,
            sortByFlow,
        ) { isSearching, queryText, isHideSystemApp, isConfiguredOnly, sortBy ->
            AppListFilterState(
                isSearching = isSearching,
                queryText = queryText.trim(),
                isHideSystemApp = isHideSystemApp,
                isConfiguredOnly = isConfiguredOnly,
                sortBy = sortBy,
            )
        }

    private val pipeline = AppListStatePipeline(
        filtersFlow = filtersFlow,
        defaultDispatcher = defaultDispatcher,
    )

    val isLoading: Boolean
        get() = pipeline.isLoading

    val appsFlow: Flow<AppListState> = pipeline.appsFlow

    fun load(
        l: AppListLoader.ProgressListener? = object : AppListLoader.ProgressListener {
            override fun onProgress(progress: Int) {
                pipeline.onProgress(progress)
            }
        }
    ) {
        val generation = loadGeneration.incrementAndGet()
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            pipeline.onLoadStarted()
            val active = withContext(Dispatchers.IO) { binderViewModel.pingBinder() }
            if (!active) {
                if (loadGeneration.get() == generation) {
                    pipeline.onInactive()
                }
                return@launch
            }
            val list = AppListLoader(defaultDispatcher).load(
                binderViewModel, getApplication<Application>().packageManager, l
            )
            if (loadGeneration.get() == generation) {
                pipeline.onLoaded(list)
            }
        }
    }

    fun update() {
        val generation = loadGeneration.get()
        viewModelScope.launch {
            if (pipeline.loadStatus != AppListLoadStatus.DONE) return@launch
            val currentList = pipeline.currentRawList ?: return@launch
            val list = AppListLoader(defaultDispatcher).update(currentList, binderViewModel)
            if (loadGeneration.get() == generation && pipeline.loadStatus == AppListLoadStatus.DONE) {
                pipeline.onLoaded(list)
            }
        }
    }

    init {
        load()
        viewModelScope.launch {
            binderViewModel.connectionGeneration.drop(1).collect {
                load()
            }
        }
    }

    companion object {
        fun provideFactory(
            application: Application, binderViewModel: BinderViewModel
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AppListViewModel(application, binderViewModel) as T
            }
        }
    }
}

internal enum class AppListLoadStatus {
    LOADING,
    DONE,
    INACTIVE,
}

internal data class AppListFilterState(
    val isSearching: Boolean,
    val queryText: String,
    val isHideSystemApp: Boolean,
    val sortBy: Int,
    val isConfiguredOnly: Boolean = false,
)

internal fun transformAppList(
    list: List<AppListModel>,
    filters: AppListFilterState,
): List<AppListModel> = filterAndSortApps(
    list = list,
    filters = filters,
    label = { it.label },
    packageName = { it.packageInfo.packageName },
    isSystemApp = {
        val flags = it.packageInfo.applicationInfo?.flags ?: 0
        val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        flags and systemFlags != 0
    },
    lastUpdateTime = { it.packageInfo.lastUpdateTime },
    ruleCount = { it.ruleCount },
)

internal fun <T> filterAndSortApps(
    list: List<T>,
    filters: AppListFilterState,
    label: (T) -> String,
    packageName: (T) -> String,
    isSystemApp: (T) -> Boolean,
    lastUpdateTime: (T) -> Long,
    ruleCount: (T) -> Int,
): List<T> {
    var sequence = list.asSequence()
    if (filters.isHideSystemApp) {
        sequence = sequence.filterNot(isSystemApp)
    }
    if (filters.isConfiguredOnly) {
        sequence = sequence.filter { ruleCount(it) > 0 }
    }
    if (filters.isSearching && filters.queryText.isNotBlank()) {
        sequence = sequence.filter {
            label(it).contains(filters.queryText, true) ||
                packageName(it).contains(filters.queryText, true)
        }
    }
    sequence = when (filters.sortBy) {
        SORT_BY_APP_NAME -> sequence.sortedWith(collatorComparator(label))
        SORT_BY_UPDATE_TIME -> sequence.sortedBy { -lastUpdateTime(it) }
        SORT_BY_RULE_COUNT -> sequence.sortedWith(
            compareByDescending(ruleCount)
                .then(collatorComparator(label))
        )
        else -> sequence.sortedWith(collatorComparator(label))
    }
    return sequence.toList()
}

private data class VersionedList<T>(
    val version: Long,
    val list: List<T>,
)

internal class AppListStatePipeline(
    filtersFlow: Flow<AppListFilterState>,
    defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val transformer: (List<AppListModel>, AppListFilterState) -> List<AppListModel> = ::transformAppList,
) {
    private val rawVersion = AtomicLong(0L)
    private val _rawListFlow = MutableStateFlow<VersionedList<AppListModel>?>(null)
    private val _loadStatusFlow = MutableStateFlow(AppListLoadStatus.LOADING)
    private val _loadingProgressFlow = MutableStateFlow(0)

    val isLoading: Boolean
        get() = _loadStatusFlow.value == AppListLoadStatus.LOADING

    val currentRawList: List<AppListModel>?
        get() = _rawListFlow.value?.list

    val loadStatus: AppListLoadStatus
        get() = _loadStatusFlow.value

    private val transformedListFlow: Flow<VersionedList<AppListModel>?> =
        combine(_rawListFlow, filtersFlow.distinctUntilChanged()) { snapshot, filters ->
            snapshot?.let { VersionedList(it.version, transformer(it.list, filters)) }
        }.flowOn(defaultDispatcher)

    val appsFlow: Flow<AppListState> =
        combine(
            transformedListFlow,
            _loadStatusFlow,
            _loadingProgressFlow,
        ) { transformed, status, progress ->
            val currentVersion = _rawListFlow.value?.version
            when (status) {
                AppListLoadStatus.LOADING -> AppListState.Loading(
                    progress = if (transformed == null) progress else 0,
                    list = transformed?.list,
                )
                AppListLoadStatus.DONE -> {
                    if (transformed == null || (currentVersion != null && transformed.version != currentVersion)) {
                        AppListState.Loading(progress = progress, list = transformed?.list)
                    } else {
                        AppListState.Done(transformed.list)
                    }
                }
                AppListLoadStatus.INACTIVE -> AppListState.Inactive
            }
        }.distinctUntilChanged()

    fun onLoadStarted() {
        _loadingProgressFlow.value = 0
        _loadStatusFlow.value = AppListLoadStatus.LOADING
    }

    fun onProgress(progress: Int) {
        if (_rawListFlow.value == null) {
            _loadingProgressFlow.value = progress
        }
    }

    fun onInactive() {
        _rawListFlow.value = null
        _loadStatusFlow.value = AppListLoadStatus.INACTIVE
    }

    fun onLoaded(list: List<AppListModel>) {
        _rawListFlow.value = VersionedList(rawVersion.incrementAndGet(), list)
        _loadStatusFlow.value = AppListLoadStatus.DONE
    }
}

sealed class AppListState {
    data class Loading(
        val progress: Int,
        val list: List<AppListModel>? = null,
    ) : AppListState()

    data class Done(
        val list: List<AppListModel>
    ) : AppListState()

    data object Inactive : AppListState()
}
