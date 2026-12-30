package me.gm.cleaner.plugin.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScopeTargetResolverTest {
    @Test
    fun scopeListResourceMatchesResolverPackages() {
        val stream = checkNotNull(
            javaClass.classLoader?.getResourceAsStream("META-INF/xposed/scope.list")
        ) { "META-INF/xposed/scope.list missing from test classpath" }
        val lines = stream.bufferedReader().readLines().filter { it.isNotBlank() }
        assertEquals(ScopeTargetResolver.ALL_SCOPE_PACKAGES, lines)
    }

    @Test
    fun prefersAuthorityResolvedMediaProviderOverOtherInstalledVariants() {
        val result = ScopeTargetResolver.resolveTargets(
            installedPackages = setOf(
                "com.android.providers.media",
                "com.google.android.providers.media.module",
                "com.android.providers.downloads",
            ),
            mediaStoreAuthorityPackage = "com.google.android.providers.media.module",
            downloadAuthorityPackage = "com.android.providers.downloads",
        )
        assertEquals("com.google.android.providers.media.module", result.primaryMediaProviderPackage)
        assertEquals(
            listOf("com.google.android.providers.media.module", "com.android.providers.media"),
            result.installedMediaProviderPackages,
        )
        assertTrue(result.downloadProviderInstalled)
    }

    @Test
    fun prefersMainlineModuleVariantWhenAuthorityUnavailable() {
        val result = ScopeTargetResolver.resolveTargets(
            installedPackages = setOf(
                "com.android.providers.media",
                "com.android.providers.media.module",
            ),
        )
        assertEquals("com.android.providers.media.module", result.primaryMediaProviderPackage)
        assertEquals(
            listOf("com.android.providers.media.module", "com.android.providers.media"),
            result.installedMediaProviderPackages,
        )
        assertFalse(result.downloadProviderInstalled)
    }

    @Test
    fun detectsSamsungAndFallbackWhenNoneInstalled() {
        val samsung = ScopeTargetResolver.resolveTargets(
            installedPackages = setOf("com.samsung.android.providers.media"),
        )
        assertEquals("com.samsung.android.providers.media", samsung.primaryMediaProviderPackage)

        val none = ScopeTargetResolver.resolveTargets(installedPackages = emptySet())
        assertEquals(ScopeTargetResolver.DEFAULT_MEDIA_PROVIDER_PACKAGE, none.primaryMediaProviderPackage)
        assertTrue(none.installedMediaProviderPackages.isEmpty())
        assertFalse(none.downloadProviderInstalled)
    }
}
