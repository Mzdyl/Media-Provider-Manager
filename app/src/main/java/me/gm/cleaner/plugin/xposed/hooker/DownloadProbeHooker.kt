package me.gm.cleaner.plugin.xposed.hooker

import android.content.Context
import android.os.Binder
import android.os.Bundle
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import me.gm.cleaner.plugin.BuildConfig
import me.gm.cleaner.plugin.util.L

/**
 * Read-only, UID-authorized health probe for com.android.providers.downloads.
 * Always falls through to the original ContentProvider.call for non-probe methods,
 * unauthorized callers, or any unexpected error.
 */
class DownloadProbeHooker(
    private val resolveAppUid: () -> Int,
    private val packageName: String,
    private val callingUidProvider: () -> Int = { Binder.getCallingUid() },
    private val moduleVersion: Int = BuildConfig.VERSION_CODE,
    private val xposedApiVersion: Int = BuildConfig.XPOSED_API_VERSION,
    private val responseBuilder: (Int, Int, String) -> Any = { version, api, pkg ->
        defaultResponseBundle(version, api, pkg)
    },
) : Hooker {

    constructor(context: Context) : this(
        resolveAppUid = {
            kotlin.runCatching {
                context.packageManager.getPackageUid(BuildConfig.APPLICATION_ID, 0)
            }.getOrDefault(-1)
        },
        packageName = context.packageName,
    )

    @Volatile
    private var cachedAppUid: Int = -1

    override fun intercept(chain: Chain): Any? {
        val probeResponse = try {
            handleIfAuthorizedProbe(chain.args)
        } catch (t: Throwable) {
            L.e("DownloadProbeHooker", "DownloadProvider health probe failed; allowing original call", t)
            null
        }
        return probeResponse ?: chain.proceed()
    }

    internal fun handleIfAuthorizedProbe(args: List<Any?>): Any? {
        val method: String?
        val authority: String?
        when {
            args.size >= 4 -> {
                authority = args[0] as? String
                method = args[1] as? String
                if (authority != null && authority != DownloadProbeContract.AUTHORITY) {
                    return null
                }
            }
            args.size >= 3 -> {
                method = args[0] as? String
            }
            else -> return null
        }

        if (method != DownloadProbeContract.METHOD_HEALTH_PROBE) {
            return null
        }

        val appUid = currentAppUid()
        val callingUid = callingUidProvider()
        if (!DownloadProbeContract.isAuthorizedCaller(callingUid, appUid)) {
            return null
        }

        return responseBuilder(moduleVersion, xposedApiVersion, packageName)
    }

    private fun currentAppUid(): Int {
        val cached = cachedAppUid
        if (cached != -1) return cached
        val resolved = resolveAppUid()
        if (resolved != -1) {
            cachedAppUid = resolved
        }
        return resolved
    }

    companion object {
        private fun defaultResponseBundle(
            moduleVersion: Int,
            xposedApiVersion: Int,
            packageName: String,
        ): Bundle = Bundle().apply {
            putBoolean(DownloadProbeContract.EXTRA_ACTIVE, true)
            putInt(DownloadProbeContract.EXTRA_MODULE_VERSION, moduleVersion)
            putInt(DownloadProbeContract.EXTRA_XPOSED_API_VERSION, xposedApiVersion)
            putString(DownloadProbeContract.EXTRA_PACKAGE_NAME, packageName)
        }
    }
}
