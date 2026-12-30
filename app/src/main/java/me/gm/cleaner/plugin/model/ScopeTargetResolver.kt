package me.gm.cleaner.plugin.model

import android.content.pm.PackageManager
import android.provider.MediaStore
import me.gm.cleaner.plugin.xposed.hooker.DownloadProbeContract

data class DetectedScopeTargets(
    val primaryMediaProviderPackage: String,
    val installedMediaProviderPackages: List<String>,
    val downloadProviderPackage: String,
    val downloadProviderInstalled: Boolean,
)

object ScopeTargetResolver {
    val MEDIA_PROVIDER_PACKAGES: List<String> = listOf(
        "com.android.providers.media",
        "com.android.providers.media.module",
        "com.google.android.providers.media",
        "com.google.android.providers.media.module",
        "com.samsung.android.providers.media",
    )

    const val DEFAULT_MEDIA_PROVIDER_PACKAGE = "com.android.providers.media.module"
    const val DOWNLOAD_PROVIDER_PACKAGE = "com.android.providers.downloads"

    val ALL_SCOPE_PACKAGES: List<String> = MEDIA_PROVIDER_PACKAGES + DOWNLOAD_PROVIDER_PACKAGE

    fun resolve(packageManager: PackageManager): DetectedScopeTargets {
        val mediaStoreAuthorityPackage = runCatching {
            packageManager.resolveContentProvider(MediaStore.AUTHORITY, 0)?.packageName
        }.getOrNull()
        val downloadAuthorityPackage = runCatching {
            packageManager.resolveContentProvider(DownloadProbeContract.AUTHORITY, 0)?.packageName
        }.getOrNull()

        val installed = buildSet {
            ALL_SCOPE_PACKAGES.forEach { pkg ->
                val isInstalled = runCatching {
                    packageManager.getPackageInfo(pkg, 0)
                    true
                }.getOrDefault(false)
                if (isInstalled) add(pkg)
            }
            if (!mediaStoreAuthorityPackage.isNullOrBlank()) add(mediaStoreAuthorityPackage)
            if (!downloadAuthorityPackage.isNullOrBlank()) add(downloadAuthorityPackage)
        }

        return resolveTargets(
            installedPackages = installed,
            mediaStoreAuthorityPackage = mediaStoreAuthorityPackage,
            downloadAuthorityPackage = downloadAuthorityPackage,
        )
    }

    fun resolvePrimaryMediaProvider(packageManager: PackageManager): String =
        resolve(packageManager).primaryMediaProviderPackage

    internal fun resolveTargets(
        installedPackages: Set<String>,
        mediaStoreAuthorityPackage: String? = null,
        downloadAuthorityPackage: String? = null,
    ): DetectedScopeTargets {
        val installedMedia = buildList {
            if (!mediaStoreAuthorityPackage.isNullOrBlank() &&
                mediaStoreAuthorityPackage in MEDIA_PROVIDER_PACKAGES
            ) {
                add(mediaStoreAuthorityPackage)
            }
            // Prefer Mainline .module variants over legacy stub packages when authority resolution is unavailable.
            val preferredOrder = listOf(
                "com.google.android.providers.media.module",
                "com.android.providers.media.module",
                "com.samsung.android.providers.media",
                "com.google.android.providers.media",
                "com.android.providers.media",
            )
            preferredOrder.forEach { pkg ->
                if (pkg in installedPackages && pkg !in this) {
                    add(pkg)
                }
            }
        }

        val primaryMedia = when {
            installedMedia.isNotEmpty() -> installedMedia.first()
            !mediaStoreAuthorityPackage.isNullOrBlank() -> mediaStoreAuthorityPackage
            else -> DEFAULT_MEDIA_PROVIDER_PACKAGE
        }

        val downloadInstalled = DOWNLOAD_PROVIDER_PACKAGE in installedPackages ||
            downloadAuthorityPackage == DOWNLOAD_PROVIDER_PACKAGE

        return DetectedScopeTargets(
            primaryMediaProviderPackage = primaryMedia,
            installedMediaProviderPackages = installedMedia,
            downloadProviderPackage = DOWNLOAD_PROVIDER_PACKAGE,
            downloadProviderInstalled = downloadInstalled,
        )
    }
}
