package me.gm.cleaner.plugin.model

import me.gm.cleaner.plugin.BuildConfig
import me.gm.cleaner.plugin.xposed.hooker.DownloadProviderProbeResult

enum class ProviderRole {
    MEDIA_PROVIDER,
    DOWNLOAD_PROVIDER,
}

data class ProviderHookDiagnostic(
    val role: ProviderRole,
    val packageName: String,
    val installed: Boolean,
    val inFrameworkScope: Boolean?,
    val state: ModuleActivationState,
    val moduleVersion: Int,
    val additionalInstalledPackages: List<String> = emptyList(),
)

data class ModuleDiagnosticsUiState(
    val frameworkConnected: Boolean = false,
    val installedVersion: Int = BuildConfig.VERSION_CODE,
    val mediaProviderConnected: Boolean = false,
    val mediaProviderState: ModuleActivationState = ModuleActivationState.NotActive,
    val mediaProviderVersion: Int = 0,
    val detectedMediaProviderPackage: String = ScopeTargetResolver.DEFAULT_MEDIA_PROVIDER_PACKAGE,
    val installedMediaProviderPackages: List<String> = emptyList(),
    val downloadProviderConnected: Boolean = false,
    val downloadProviderState: ModuleActivationState = ModuleActivationState.NotActive,
    val downloadProviderVersion: Int = 0,
    val downloadProviderInstalled: Boolean = true,
    val downloadProviderPackage: String = ScopeTargetResolver.DOWNLOAD_PROVIDER_PACKAGE,
    val providers: List<ProviderHookDiagnostic> = emptyList(),
    val isRefreshing: Boolean = false,
    val isPolling: Boolean = false,
    val canRequestScope: Boolean = false,
    val hasCheckedOnce: Boolean = false,
) {
    val needsAttention: Boolean
        get() = hasCheckedOnce && (
            mediaProviderState != ModuleActivationState.Active ||
                (downloadProviderInstalled && downloadProviderState != ModuleActivationState.Active)
            )

    val shouldPoll: Boolean
        get() = mediaProviderState == ModuleActivationState.ScopeRestartRequired ||
            (downloadProviderInstalled && downloadProviderState == ModuleActivationState.ScopeRestartRequired)

    val missingScopePackages: List<String>
        get() = buildList {
            if (mediaProviderState != ModuleActivationState.Active) {
                add(detectedMediaProviderPackage)
            }
            if (downloadProviderInstalled && downloadProviderState != ModuleActivationState.Active) {
                add(downloadProviderPackage)
            }
        }
}

object ModuleDiagnosticsResolver {
    fun resolve(
        frameworkConnected: Boolean,
        frameworkScope: Set<String>?,
        mediaProviderConnected: Boolean,
        mediaProviderVersion: Int,
        downloadProbe: DownloadProviderProbeResult,
        targets: DetectedScopeTargets,
        installedVersion: Int = BuildConfig.VERSION_CODE,
        canRequestScope: Boolean = frameworkConnected,
        isRefreshing: Boolean = false,
        isPolling: Boolean = false,
    ): ModuleDiagnosticsUiState {
        val mediaProviderState = ModuleActivationState.resolve(
            frameworkConnected = frameworkConnected,
            providerConnected = mediaProviderConnected,
            providerVersion = mediaProviderVersion,
            installedVersion = installedVersion,
        )

        val mediaInScope = frameworkScope?.let { scope ->
            targets.primaryMediaProviderPackage in scope ||
                targets.installedMediaProviderPackages.any { it in scope }
        }
        val downloadInScope = frameworkScope?.let { scope ->
            targets.downloadProviderPackage in scope
        }

        // DownloadProvider is verified independently: if the framework reports it is not in scope
        // and the probe is not connected, treat it as NotActive so MediaProvider-only setups do not
        // poll indefinitely while still surfacing a clear warning.
        val downloadFrameworkSignal = frameworkConnected && (downloadInScope != false)
        val downloadProviderState = if (targets.downloadProviderInstalled || downloadProbe.connected) {
            ModuleActivationState.resolve(
                frameworkConnected = downloadFrameworkSignal,
                providerConnected = downloadProbe.connected,
                providerVersion = downloadProbe.moduleVersion,
                installedVersion = installedVersion,
            )
        } else {
            ModuleActivationState.NotActive
        }

        val additionalMediaPackages = targets.installedMediaProviderPackages
            .filter { it != targets.primaryMediaProviderPackage }

        val providers = buildList {
            add(
                ProviderHookDiagnostic(
                    role = ProviderRole.MEDIA_PROVIDER,
                    packageName = targets.primaryMediaProviderPackage,
                    installed = targets.installedMediaProviderPackages.isNotEmpty(),
                    inFrameworkScope = mediaInScope,
                    state = mediaProviderState,
                    moduleVersion = mediaProviderVersion,
                    additionalInstalledPackages = additionalMediaPackages,
                )
            )
            add(
                ProviderHookDiagnostic(
                    role = ProviderRole.DOWNLOAD_PROVIDER,
                    packageName = targets.downloadProviderPackage,
                    installed = targets.downloadProviderInstalled,
                    inFrameworkScope = downloadInScope,
                    state = downloadProviderState,
                    moduleVersion = downloadProbe.moduleVersion,
                )
            )
        }

        return ModuleDiagnosticsUiState(
            frameworkConnected = frameworkConnected,
            installedVersion = installedVersion,
            mediaProviderConnected = mediaProviderConnected,
            mediaProviderState = mediaProviderState,
            mediaProviderVersion = mediaProviderVersion,
            detectedMediaProviderPackage = targets.primaryMediaProviderPackage,
            installedMediaProviderPackages = targets.installedMediaProviderPackages,
            downloadProviderConnected = downloadProbe.connected,
            downloadProviderState = downloadProviderState,
            downloadProviderVersion = downloadProbe.moduleVersion,
            downloadProviderInstalled = targets.downloadProviderInstalled,
            downloadProviderPackage = targets.downloadProviderPackage,
            providers = providers,
            isRefreshing = isRefreshing,
            isPolling = isPolling,
            canRequestScope = canRequestScope,
            hasCheckedOnce = true,
        )
    }
}
