package me.gm.cleaner.plugin.ui.module

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.BuildConfig
import me.gm.cleaner.plugin.model.ModuleActivationState
import me.gm.cleaner.plugin.model.ModuleDiagnosticsResolver
import me.gm.cleaner.plugin.model.ModuleDiagnosticsUiState
import me.gm.cleaner.plugin.model.ScopeTargetResolver
import me.gm.cleaner.plugin.util.ModuleActivationStore

class ModuleDiagnosticsViewModel(
    application: Application,
    private val binderViewModel: BinderViewModel,
) : AndroidViewModel(application) {

    private val refreshMutex = Mutex()
    private val _uiState = MutableStateFlow(ModuleDiagnosticsUiState())
    val uiState: StateFlow<ModuleDiagnosticsUiState> = _uiState.asStateFlow()

    private val _activationEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val activationEvents: SharedFlow<Unit> = _activationEvents.asSharedFlow()

    fun refresh(forceRebind: Boolean = true) {
        viewModelScope.launch {
            refreshInternal(forceRebind = forceRebind, showRefreshingIndicator = true)
        }
    }

    /**
     * Runs only while collected inside `repeatOnLifecycle(Lifecycle.State.STARTED)`.
     * Refreshes immediately on foreground entry and polls only while at least one
     * required provider is in `ScopeRestartRequired`, stopping automatically once active.
     */
    suspend fun monitorWhileForeground() = coroutineScope {
        refreshInternal(forceRebind = true, showRefreshingIndicator = false)

        launch {
            ModuleActivationStore.frameworkConnected.drop(1).collect {
                refreshInternal(forceRebind = true, showRefreshingIndicator = false)
            }
        }
        launch {
            binderViewModel.connectionGeneration.drop(1).collect {
                refreshInternal(forceRebind = false, showRefreshingIndicator = false)
            }
        }

        try {
            _uiState
                .map { it.shouldPoll }
                .distinctUntilChanged()
                .collectLatest { shouldPoll ->
                    if (!shouldPoll) {
                        _uiState.update { it.copy(isPolling = false) }
                        return@collectLatest
                    }
                    _uiState.update { it.copy(isPolling = true) }
                    while (_uiState.value.shouldPoll) {
                        delay(POLL_INTERVAL_MS)
                        refreshInternal(forceRebind = true, showRefreshingIndicator = false)
                    }
                    _uiState.update { it.copy(isPolling = false) }
                }
        } finally {
            _uiState.update { it.copy(isPolling = false) }
        }
    }

    fun requestScope(
        packages: List<String>,
        onResult: (approved: List<String>?, error: String?) -> Unit,
    ) {
        ModuleActivationStore.requestScope(packages) { approved, error ->
            viewModelScope.launch {
                if (error == null) {
                    refreshInternal(forceRebind = true, showRefreshingIndicator = false)
                }
                onResult(approved, error)
            }
        }
    }

    private suspend fun refreshInternal(
        forceRebind: Boolean,
        showRefreshingIndicator: Boolean,
    ) = refreshMutex.withLock {
        val previousMediaState = _uiState.value.mediaProviderState
        val previousPolling = _uiState.value.isPolling
        if (showRefreshingIndicator) {
            _uiState.update { it.copy(isRefreshing = true) }
        }

        val resolved = withContext(Dispatchers.IO) {
            val frameworkConnected = ModuleActivationStore.frameworkConnected.value
            val canRequestScope = ModuleActivationStore.canRequestScope.value
            val frameworkScope = ModuleActivationStore.currentScope()
            val targets = ScopeTargetResolver.resolve(getApplication<Application>().packageManager)

            if (forceRebind) {
                binderViewModel.refreshBinder()
            }
            val mediaConnected = binderViewModel.pingBinder()
            val mediaVersion = if (mediaConnected) binderViewModel.moduleVersion else 0
            val downloadProbe = binderViewModel.probeDownloadProvider()

            ModuleDiagnosticsResolver.resolve(
                frameworkConnected = frameworkConnected,
                frameworkScope = frameworkScope,
                mediaProviderConnected = mediaConnected,
                mediaProviderVersion = mediaVersion,
                downloadProbe = downloadProbe,
                targets = targets,
                installedVersion = BuildConfig.VERSION_CODE,
                canRequestScope = canRequestScope,
                isRefreshing = false,
                isPolling = previousPolling,
            )
        }

        val finalState = if (resolved.shouldPoll) resolved else resolved.copy(isPolling = false)
        _uiState.value = finalState

        if (previousMediaState == ModuleActivationState.ScopeRestartRequired &&
            finalState.mediaProviderState == ModuleActivationState.Active
        ) {
            _activationEvents.tryEmit(Unit)
        }
    }

    companion object {
        private const val POLL_INTERVAL_MS = 500L

        fun provideFactory(
            application: Application,
            binderViewModel: BinderViewModel,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ModuleDiagnosticsViewModel(application, binderViewModel) as T
            }
        }
    }
}
