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
import me.gm.cleaner.plugin.dao.RootPreferences.SORT_BY_UPDATE_TIME
import me.gm.cleaner.plugin.ktx.getValue
import me.gm.cleaner.plugin.ktx.setValue
import me.gm.cleaner.plugin.ui.module.BinderViewModel
import me.gm.cleaner.plugin.util.collatorComparator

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

    private val isHideSystemAppFlow = RootPreferences.isHideSystemAppFlowable.asFlow()
    private val sortByFlow = RootPreferences.sortByFlowable.asFlow()
    private val ruleCountFlow = RootPreferences.ruleCountFlowable.asFlow()
    private val filtersFlow =
        combine(
            _isSearchingFlow,
            _queryTextFlow,
            isHideSystemAppFlow,
            sortByFlow,
            ruleCountFlow,
        ) { isSearching, queryText, isHideSystemApp, sortBy, ruleCount ->
            AppListFilterState(
                isSearching = isSearching,
                queryText = queryText.trim(),
                isHideSystemApp = isHideSystemApp,
                sortBy = sortBy,
                ruleCount = ruleCount,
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
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            pipeline.onLoadStarted()
            val active = withContext(Dispatchers.IO) { binderViewModel.pingBinder() }
            if (!active) {
                pipeline.onInactive()
                return@launch
            }
            val list = AppListLoader(defaultDispatcher).load(
                binderViewModel, getApplication<Application>().packageManager, l
            )
            pipeline.onLoaded(list)
        }
    }

    fun update() {
        viewModelScope.launch {
            if (pipeline.loadStatus != AppListLoadStatus.DONE) return@launch
            val currentList = pipeline.currentRawList ?: return@launch
            val list = AppListLoader(defaultDispatcher).update(currentList, binderViewModel)
            pipeline.onLoaded(list)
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
    val ruleCount: Boolean,
)

internal fun transformAppList(
    list: List<AppListModel>,
    filters: AppListFilterState,
): List<AppListModel> {
    var sequence = list.asSequence()
    if (filters.isHideSystemApp) {
        sequence = sequence.filter {
            val flags = it.packageInfo.applicationInfo?.flags ?: 0
            val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            flags and systemFlags == 0
        }
    }
    if (filters.isSearching && filters.queryText.isNotBlank()) {
        sequence = sequence.filter {
            it.label.contains(filters.queryText, true) ||
                it.packageInfo.packageName.contains(filters.queryText, true)
        }
    }
    val primaryComparator: Comparator<AppListModel> = when (filters.sortBy) {
        SORT_BY_APP_NAME -> collatorComparator { it.label }
        SORT_BY_UPDATE_TIME -> compareByDescending { it.packageInfo.lastUpdateTime }
        else -> throw IllegalArgumentException()
    }
    val comparator = if (filters.ruleCount) {
        compareByDescending<AppListModel> { it.ruleCount }.then(primaryComparator)
    } else {
        primaryComparator
    }
    return sequence.sortedWith(comparator).toList()
}

internal class AppListStatePipeline(
    filtersFlow: Flow<AppListFilterState>,
    defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val transformer: (List<AppListModel>, AppListFilterState) -> List<AppListModel> = ::transformAppList,
) {
    private val _rawListFlow = MutableStateFlow<List<AppListModel>?>(null)
    private val _loadStatusFlow = MutableStateFlow(AppListLoadStatus.LOADING)
    private val _loadingProgressFlow = MutableStateFlow(0)

    val isLoading: Boolean
        get() = _loadStatusFlow.value == AppListLoadStatus.LOADING

    val currentRawList: List<AppListModel>?
        get() = _rawListFlow.value

    val loadStatus: AppListLoadStatus
        get() = _loadStatusFlow.value

    private val transformedListFlow: Flow<List<AppListModel>?> =
        combine(_rawListFlow, filtersFlow.distinctUntilChanged()) { rawList, filters ->
            rawList?.let { transformer(it, filters) }
        }.flowOn(defaultDispatcher)

    val appsFlow: Flow<AppListState> =
        combine(
            transformedListFlow,
            _loadStatusFlow,
            _loadingProgressFlow,
        ) { list, status, progress ->
            when (status) {
                AppListLoadStatus.LOADING -> AppListState.Loading(
                    progress = if (list == null) progress else 0,
                    list = list,
                )
                AppListLoadStatus.DONE -> {
                    if (list == null) {
                        AppListState.Loading(progress = progress, list = null)
                    } else {
                        AppListState.Done(list)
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
        _rawListFlow.value = list
        _loadStatusFlow.value = AppListLoadStatus.DONE
    }
}

sealed class AppListState {
    data class Loading(
        val progress: Int,
        val list: List<AppListModel>? = null,
    ) : AppListState()

    data class Done(val list: List<AppListModel>) : AppListState()

    data object Inactive : AppListState()
}
