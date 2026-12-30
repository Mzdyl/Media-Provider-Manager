package me.gm.cleaner.plugin.ui.screens.appdetail

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.R
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_DELETE
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_INSERT
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_QUERY
import me.gm.cleaner.plugin.dao.OperationUsageCount
import me.gm.cleaner.plugin.ui.module.fetchPackageUsageTimesBatch
import me.gm.cleaner.plugin.xposed.mapOperationUsageCounts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class AppDetailOverviewLoaderTest {

    @Test
    fun localPackageLookupHitSkipsRemoteFallback() = runBlocking {
        val localInfo = PackageInfo()
        val remotePackageInfoCalls = AtomicInteger(0)
        val batchUsageCalls = AtomicInteger(0)
        var capturedOps: IntArray? = null
        var capturedPackages: List<String>? = null

        val overview = loadAppDetailOverview(
            packageName = "com.example.photos",
            loadLocalPackageInfo = { localInfo },
            loadRemotePackageInfo = {
                remotePackageInfoCalls.incrementAndGet()
                PackageInfo()
            },
            loadUsageTimesBatch = { ops, pkgs ->
                batchUsageCalls.incrementAndGet()
                capturedOps = ops
                capturedPackages = pkgs
                intArrayOf(7, 2, 1)
            },
        )

        assertSame(localInfo, overview.packageInfo)
        assertEquals(0, remotePackageInfoCalls.get())
        assertEquals(1, batchUsageCalls.get())
        assertArrayEquals(intArrayOf(OP_QUERY, OP_INSERT, OP_DELETE), capturedOps)
        assertEquals(listOf("com.example.photos"), capturedPackages)
        assertEquals(
            listOf(
                UsageCount(R.string.query_times, 7),
                UsageCount(R.string.insert_times, 2),
                UsageCount(R.string.delete_times, 1),
            ),
            overview.usageCounts,
        )
    }

    @Test
    fun localPackageLookupFailureFallsBackToRemote() = runBlocking {
        val remoteInfo = PackageInfo()
        val remotePackageInfoCalls = AtomicInteger(0)

        val overview = loadAppDetailOverview(
            packageName = "com.example.hidden",
            loadLocalPackageInfo = { throw PackageManager.NameNotFoundException("hidden") },
            loadRemotePackageInfo = {
                remotePackageInfoCalls.incrementAndGet()
                remoteInfo
            },
            loadUsageTimesBatch = { _, _ -> intArrayOf(3, 0, 0) },
        )

        assertSame(remoteInfo, overview.packageInfo)
        assertEquals(1, remotePackageInfoCalls.get())
        assertEquals(listOf(UsageCount(R.string.query_times, 3)), overview.usageCounts)
    }

    @Test
    fun remoteFallbackReturnsNullWhenBothLookupsFail() = runBlocking {
        val overview = loadAppDetailOverview(
            packageName = "com.example.missing",
            loadLocalPackageInfo = { throw PackageManager.NameNotFoundException("missing") },
            loadRemotePackageInfo = { null },
            loadUsageTimesBatch = { _, _ -> intArrayOf(0, 0, 0) },
        )

        assertNull(overview.packageInfo)
        assertTrue(overview.usageCounts.isEmpty())
    }

    @Test
    fun zeroCountOperationsAreFilteredAndOrderPreserved() = runBlocking {
        val overview = loadAppDetailOverview(
            packageName = "com.example.gallery",
            loadLocalPackageInfo = { null },
            loadRemotePackageInfo = { null },
            loadUsageTimesBatch = { _, _ -> intArrayOf(15, 0, 4) },
        )

        assertEquals(
            listOf(
                UsageCount(R.string.query_times, 15),
                UsageCount(R.string.delete_times, 4),
            ),
            overview.usageCounts,
        )
    }

    @Test
    fun preRebootFallbackRunsLegacySingleCallsWhenBatchReturnsNull() = runBlocking {
        val batchCalls = AtomicInteger(0)
        val singleCalls = AtomicInteger(0)
        val countsByOp = mapOf(OP_QUERY to 11, OP_INSERT to 0, OP_DELETE to 6)

        val result = fetchPackageUsageTimesBatch(
            operations = intArrayOf(OP_QUERY, OP_INSERT, OP_DELETE),
            packageNames = listOf("com.example.app"),
            batchCall = {
                batchCalls.incrementAndGet()
                null
            },
            singleCall = { op, _ ->
                singleCalls.incrementAndGet()
                countsByOp[op] ?: 0
            },
        )

        assertEquals(1, batchCalls.get())
        assertEquals(3, singleCalls.get())
        assertArrayEquals(intArrayOf(11, 0, 6), result)
    }

    @Test
    fun preRebootFallbackHandlesEmptyReplyArrayFromOldService() = runBlocking {
        val singleCalls = AtomicInteger(0)
        val countsByOp = mapOf(OP_QUERY to 4, OP_INSERT to 2, OP_DELETE to 9)

        val result = fetchPackageUsageTimesBatch(
            operations = intArrayOf(OP_QUERY, OP_INSERT, OP_DELETE),
            packageNames = listOf("com.example.app"),
            batchCall = { IntArray(0) },
            singleCall = { op, _ ->
                singleCalls.incrementAndGet()
                countsByOp[op] ?: 0
            },
        )

        assertEquals(3, singleCalls.get())
        assertArrayEquals(intArrayOf(4, 2, 9), result)
    }

    @Test
    fun mapOperationUsageCountsPreservesOrderAndDefaultsMissingToZero() {
        val mapped = mapOperationUsageCounts(
            operations = intArrayOf(OP_QUERY, OP_INSERT, OP_DELETE),
            rows = listOf(
                OperationUsageCount(OP_DELETE, 8),
                OperationUsageCount(OP_QUERY, 21),
            ),
        )
        assertArrayEquals(intArrayOf(21, 0, 8), mapped)
        assertArrayEquals(IntArray(0), mapOperationUsageCounts(IntArray(0), emptyList()))
    }

    @Test
    fun batchedOverviewRunsSingleUsageCallInsteadOfThreeSequentialCalls() = runBlocking {
        val ipcLatencyMs = 40L
        val localInfo = PackageInfo()
        val legacyIpcCalls = AtomicInteger(0)
        val legacyUsageCalls = AtomicInteger(0)
        val countsByOp = mapOf(OP_QUERY to 9, OP_INSERT to 3, OP_DELETE to 5)

        // Baseline: 4 sequential Binder IPC calls (1 getPackageInfo + 3 packageUsageTimes)
        val legacyStartNs = System.nanoTime()
        val legacyOverview = withContext(Dispatchers.IO) {
            Thread.sleep(ipcLatencyMs)
            legacyIpcCalls.incrementAndGet()
            val pkgInfo = localInfo
            val counts = APP_DETAIL_USAGE_OPERATIONS.mapNotNull { (op, resId) ->
                Thread.sleep(ipcLatencyMs)
                legacyIpcCalls.incrementAndGet()
                legacyUsageCalls.incrementAndGet()
                val count = countsByOp[op] ?: 0
                if (count == 0) null else UsageCount(resId, count)
            }
            AppDetailOverview(pkgInfo, counts)
        }
        val legacyElapsedMs = (System.nanoTime() - legacyStartNs) / 1_000_000L

        // Optimized: local PackageManager lookup + 1 batched usage IPC call
        val newIpcCalls = AtomicInteger(0)
        val newUsageBatchCalls = AtomicInteger(0)
        val newStartNs = System.nanoTime()
        val newOverview = loadAppDetailOverview(
            packageName = "com.example.app",
            loadLocalPackageInfo = { localInfo },
            loadRemotePackageInfo = {
                Thread.sleep(ipcLatencyMs)
                newIpcCalls.incrementAndGet()
                localInfo
            },
            loadUsageTimesBatch = { ops, _ ->
                Thread.sleep(ipcLatencyMs)
                newIpcCalls.incrementAndGet()
                newUsageBatchCalls.incrementAndGet()
                IntArray(ops.size) { index -> countsByOp[ops[index]] ?: 0 }
            },
        )
        val newElapsedMs = (System.nanoTime() - newStartNs) / 1_000_000L

        println(
            "AppDetailOverview benchmark: " +
                "before=${legacyIpcCalls.get()} IPC calls (${legacyUsageCalls.get()} usage calls) in ${legacyElapsedMs}ms, " +
                "after=${newIpcCalls.get()} IPC call (${newUsageBatchCalls.get()} batched usage call) in ${newElapsedMs}ms"
        )

        assertEquals(legacyOverview, newOverview)
        assertEquals(4, legacyIpcCalls.get())
        assertEquals(3, legacyUsageCalls.get())
        assertEquals(1, newIpcCalls.get())
        assertEquals(1, newUsageBatchCalls.get())
        assertTrue(
            "Expected batched+local path (${newElapsedMs}ms) to be significantly faster than legacy sequential path (${legacyElapsedMs}ms)",
            newElapsedMs < legacyElapsedMs / 2,
        )
    }
}
