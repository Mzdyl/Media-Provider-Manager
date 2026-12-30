package me.gm.cleaner.plugin.model

import me.gm.cleaner.plugin.xposed.hooker.DownloadProviderProbeResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleDiagnosticsStateTest {
    private val defaultTargets = DetectedScopeTargets(
        primaryMediaProviderPackage = "com.google.android.providers.media.module",
        installedMediaProviderPackages = listOf("com.google.android.providers.media.module"),
        downloadProviderPackage = "com.android.providers.downloads",
        downloadProviderInstalled = true,
    )

    @Test
    fun inactiveFrameworkAndProvidersRequiresAttentionWithoutPolling() {
        val state = ModuleDiagnosticsResolver.resolve(
            frameworkConnected = false,
            frameworkScope = null,
            mediaProviderConnected = false,
            mediaProviderVersion = 0,
            downloadProbe = DownloadProviderProbeResult.DISCONNECTED,
            targets = defaultTargets,
            installedVersion = 700,
        )
        assertEquals(ModuleActivationState.NotActive, state.mediaProviderState)
        assertEquals(ModuleActivationState.NotActive, state.downloadProviderState)
        assertTrue(state.needsAttention)
        assertFalse(state.shouldPoll)
        assertEquals(
            listOf("com.google.android.providers.media.module", "com.android.providers.downloads"),
            state.missingScopePackages,
        )
    }

    @Test
    fun frameworkConnectedWithoutProvidersRequiresRestartAndPolls() {
        val state = ModuleDiagnosticsResolver.resolve(
            frameworkConnected = true,
            frameworkScope = setOf(
                "com.google.android.providers.media.module",
                "com.android.providers.downloads",
            ),
            mediaProviderConnected = false,
            mediaProviderVersion = 0,
            downloadProbe = DownloadProviderProbeResult.DISCONNECTED,
            targets = defaultTargets,
            installedVersion = 700,
        )
        assertEquals(ModuleActivationState.ScopeRestartRequired, state.mediaProviderState)
        assertEquals(ModuleActivationState.ScopeRestartRequired, state.downloadProviderState)
        assertTrue(state.needsAttention)
        assertTrue(state.shouldPoll)
    }

    @Test
    fun mediaActiveWithDownloadNotInScopeWarnsWithoutPolling() {
        val state = ModuleDiagnosticsResolver.resolve(
            frameworkConnected = true,
            frameworkScope = setOf("com.google.android.providers.media.module"),
            mediaProviderConnected = true,
            mediaProviderVersion = 700,
            downloadProbe = DownloadProviderProbeResult.DISCONNECTED,
            targets = defaultTargets,
            installedVersion = 700,
        )
        assertEquals(ModuleActivationState.Active, state.mediaProviderState)
        assertEquals(ModuleActivationState.NotActive, state.downloadProviderState)
        assertTrue(state.needsAttention)
        assertFalse(state.shouldPoll)
        assertEquals(listOf("com.android.providers.downloads"), state.missingScopePackages)
    }

    @Test
    fun mediaActiveWithDownloadInScopePendingRestartPolls() {
        val state = ModuleDiagnosticsResolver.resolve(
            frameworkConnected = true,
            frameworkScope = setOf(
                "com.google.android.providers.media.module",
                "com.android.providers.downloads",
            ),
            mediaProviderConnected = true,
            mediaProviderVersion = 700,
            downloadProbe = DownloadProviderProbeResult.DISCONNECTED,
            targets = defaultTargets,
            installedVersion = 700,
        )
        assertEquals(ModuleActivationState.Active, state.mediaProviderState)
        assertEquals(ModuleActivationState.ScopeRestartRequired, state.downloadProviderState)
        assertTrue(state.needsAttention)
        assertTrue(state.shouldPoll)
    }

    @Test
    fun bothActiveStopsPollingAndClearsBanner() {
        val state = ModuleDiagnosticsResolver.resolve(
            frameworkConnected = true,
            frameworkScope = setOf(
                "com.google.android.providers.media.module",
                "com.android.providers.downloads",
            ),
            mediaProviderConnected = true,
            mediaProviderVersion = 700,
            downloadProbe = DownloadProviderProbeResult(
                connected = true,
                moduleVersion = 700,
                xposedApiVersion = 102,
                packageName = "com.android.providers.downloads",
            ),
            targets = defaultTargets,
            installedVersion = 700,
        )
        assertEquals(ModuleActivationState.Active, state.mediaProviderState)
        assertEquals(ModuleActivationState.Active, state.downloadProviderState)
        assertFalse(state.needsAttention)
        assertFalse(state.shouldPoll)
        assertTrue(state.missingScopePackages.isEmpty())
    }

    @Test
    fun outdatedDownloadProviderVersionRequiresRestart() {
        val state = ModuleDiagnosticsResolver.resolve(
            frameworkConnected = true,
            frameworkScope = setOf(
                "com.google.android.providers.media.module",
                "com.android.providers.downloads",
            ),
            mediaProviderConnected = true,
            mediaProviderVersion = 700,
            downloadProbe = DownloadProviderProbeResult(
                connected = true,
                moduleVersion = 699,
                xposedApiVersion = 102,
                packageName = "com.android.providers.downloads",
            ),
            targets = defaultTargets,
            installedVersion = 700,
        )
        assertEquals(ModuleActivationState.Active, state.mediaProviderState)
        assertEquals(ModuleActivationState.ScopeRestartRequired, state.downloadProviderState)
        assertTrue(state.needsAttention)
        assertTrue(state.shouldPoll)
    }
}
