package me.gm.cleaner.plugin.xposed.hooker

import android.os.Process

data class DownloadProviderProbeResult(
    val connected: Boolean,
    val moduleVersion: Int,
    val xposedApiVersion: Int,
    val packageName: String? = null,
) {
    companion object {
        val DISCONNECTED = DownloadProviderProbeResult(
            connected = false,
            moduleVersion = 0,
            xposedApiVersion = 0,
            packageName = null,
        )
    }
}

object DownloadProbeContract {
    const val AUTHORITY = "downloads"
    const val PROBE_URI = "content://downloads/my_downloads"
    const val FALLBACK_PROBE_URI = "content://downloads"
    const val METHOD_HEALTH_PROBE = "me.gm.cleaner.plugin.DOWNLOAD_PROVIDER_HEALTH_PROBE"

    const val EXTRA_ACTIVE = "active"
    const val EXTRA_MODULE_VERSION = "module_version"
    const val EXTRA_XPOSED_API_VERSION = "xposed_api_version"
    const val EXTRA_PACKAGE_NAME = "package_name"

    /** Matches ManagerService caller UID authorization: system UID or the module app UID only. */
    fun isAuthorizedCaller(callingUid: Int, appUid: Int): Boolean =
        callingUid == Process.SYSTEM_UID || (appUid != -1 && callingUid == appUid)

    fun parseResult(
        active: Boolean,
        moduleVersion: Int,
        xposedApiVersion: Int,
        expectedApiVersion: Int,
        packageName: String? = null,
    ): DownloadProviderProbeResult {
        val connected = active && xposedApiVersion == expectedApiVersion && moduleVersion > 0
        return if (connected) {
            DownloadProviderProbeResult(
                connected = true,
                moduleVersion = moduleVersion,
                xposedApiVersion = xposedApiVersion,
                packageName = packageName,
            )
        } else {
            DownloadProviderProbeResult.DISCONNECTED
        }
    }
}
