package me.gm.cleaner.plugin.xposed.hooker

import android.os.Process
import io.github.libxposed.api.XposedInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Executable

class DownloadProbeHookerTest {
    private val sentinelOriginal = Any()

    private fun fakeChain(args: List<Any?>): XposedInterface.Chain = object : XposedInterface.Chain {
        override fun getExecutable(): Executable = throw UnsupportedOperationException()
        override fun getThisObject(): Any? = null
        override fun getArgs(): List<Any?> = args
        override fun getArg(index: Int): Any? = args[index]
        override fun proceed(): Any = sentinelOriginal
        override fun proceed(args: Array<Any?>): Any = sentinelOriginal
        override fun proceedWith(thisObject: Any): Any = sentinelOriginal
        override fun proceedWith(thisObject: Any, args: Array<Any?>): Any = sentinelOriginal
    }

    @Test
    fun nonProbeMethodFallsThroughWithoutCheckingUid() {
        var uidChecked = false
        val hooker = DownloadProbeHooker(
            resolveAppUid = {
                uidChecked = true
                10123
            },
            packageName = "com.android.providers.downloads",
            callingUidProvider = {
                uidChecked = true
                10123
            },
            moduleVersion = 700,
            xposedApiVersion = 102,
            responseBuilder = { v, api, pkg -> "$v:$api:$pkg" },
        )

        val result = hooker.intercept(
            fakeChain(listOf("downloads", "create_download", null, null))
        )
        assertEquals(sentinelOriginal, result)
        assertFalse(uidChecked)
    }

    @Test
    fun unauthorizedCallerFallsThroughWithoutLeakingPresence() {
        val hooker = DownloadProbeHooker(
            resolveAppUid = { 10123 },
            packageName = "com.android.providers.downloads",
            callingUidProvider = { 10999 },
            moduleVersion = 700,
            xposedApiVersion = 102,
            responseBuilder = { v, api, pkg -> "$v:$api:$pkg" },
        )

        val result = hooker.intercept(
            fakeChain(listOf("downloads", DownloadProbeContract.METHOD_HEALTH_PROBE, null, null))
        )
        assertEquals(sentinelOriginal, result)
    }

    @Test
    fun unresolvedAppUidRejectsNonSystemCaller() {
        assertFalse(DownloadProbeContract.isAuthorizedCaller(callingUid = 10123, appUid = -1))
        assertTrue(DownloadProbeContract.isAuthorizedCaller(callingUid = Process.SYSTEM_UID, appUid = -1))
    }

    @Test
    fun authorizedAppUidReturnsProbePayload() {
        val hooker = DownloadProbeHooker(
            resolveAppUid = { 10123 },
            packageName = "com.android.providers.downloads",
            callingUidProvider = { 10123 },
            moduleVersion = 700,
            xposedApiVersion = 102,
            responseBuilder = { v, api, pkg -> "$v:$api:$pkg" },
        )

        val result = hooker.intercept(
            fakeChain(listOf("downloads", DownloadProbeContract.METHOD_HEALTH_PROBE, null, null))
        )
        assertEquals("700:102:com.android.providers.downloads", result)
    }

    @Test
    fun systemUidIsAuthorizedAndWrongAuthorityFallsThrough() {
        val hooker = DownloadProbeHooker(
            resolveAppUid = { 10123 },
            packageName = "com.android.providers.downloads",
            callingUidProvider = { Process.SYSTEM_UID },
            moduleVersion = 700,
            xposedApiVersion = 102,
            responseBuilder = { v, api, pkg -> "$v:$api:$pkg" },
        )

        val ok = hooker.intercept(
            fakeChain(listOf("downloads", DownloadProbeContract.METHOD_HEALTH_PROBE, null, null))
        )
        assertEquals("700:102:com.android.providers.downloads", ok)

        val wrongAuthority = hooker.intercept(
            fakeChain(listOf("other_authority", DownloadProbeContract.METHOD_HEALTH_PROBE, null, null))
        )
        assertEquals(sentinelOriginal, wrongAuthority)
    }

    @Test
    fun exceptionInsideProbeFallsThroughSafely() {
        val hooker = DownloadProbeHooker(
            resolveAppUid = { error("boom") },
            packageName = "com.android.providers.downloads",
            callingUidProvider = { 10123 },
            moduleVersion = 700,
            xposedApiVersion = 102,
            responseBuilder = { v, api, pkg -> "$v:$api:$pkg" },
        )

        val result = hooker.intercept(
            fakeChain(listOf("downloads", DownloadProbeContract.METHOD_HEALTH_PROBE, null, null))
        )
        assertEquals(sentinelOriginal, result)
    }

    @Test
    fun parseResultValidatesApiAndModuleVersion() {
        val valid = DownloadProbeContract.parseResult(
            active = true,
            moduleVersion = 700,
            xposedApiVersion = 102,
            expectedApiVersion = 102,
            packageName = "com.android.providers.downloads",
        )
        assertTrue(valid.connected)
        assertEquals(700, valid.moduleVersion)
        assertEquals(102, valid.xposedApiVersion)
        assertEquals("com.android.providers.downloads", valid.packageName)

        val wrongApi = DownloadProbeContract.parseResult(
            active = true,
            moduleVersion = 700,
            xposedApiVersion = 100,
            expectedApiVersion = 102,
        )
        assertFalse(wrongApi.connected)
        assertEquals(0, wrongApi.moduleVersion)
        assertNull(wrongApi.packageName)

        val inactive = DownloadProbeContract.parseResult(
            active = false,
            moduleVersion = 700,
            xposedApiVersion = 102,
            expectedApiVersion = 102,
        )
        assertFalse(inactive.connected)
    }
}
