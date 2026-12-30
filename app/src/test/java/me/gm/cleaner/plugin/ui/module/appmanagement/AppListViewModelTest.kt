package me.gm.cleaner.plugin.ui.module.appmanagement

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.gm.cleaner.plugin.dao.RootPreferences.SORT_BY_APP_NAME
import me.gm.cleaner.plugin.dao.RootPreferences.SORT_BY_UPDATE_TIME
import me.gm.cleaner.plugin.util.collatorComparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AppListViewModelTest {

    private fun appModel(
        packageName: String,
        label: String,
        ruleCount: Int = 0,
        lastUpdateTime: Long = 0L,
        isSystem: Boolean = false,
    ): AppListModel {
        val ai = ApplicationInfo().apply {
            flags = if (isSystem) ApplicationInfo.FLAG_SYSTEM else 0
        }
        val pi = PackageInfo().apply {
            this.packageName = packageName
            this.lastUpdateTime = lastUpdateTime
            this.applicationInfo = ai
        }
        return AppListModel(pi, label, ruleCount)
    }

    private fun defaultFilters(
        isSearching: Boolean = false,
        queryText: String = "",
        isHideSystemApp: Boolean = false,
        sortBy: Int = SORT_BY_APP_NAME,
        isConfiguredOnly: Boolean = false,
    ) = AppListFilterState(
        isSearching = isSearching,
        queryText = queryText,
        isHideSystemApp = isHideSystemApp,
        sortBy = sortBy,
        isConfiguredOnly = isConfiguredOnly,
    )

    private fun legacyTwoPassSort(
        list: List<AppListModel>,
        filters: AppListFilterState,
    ): List<AppListModel> {
        var sequence = list.asSequence()
        sequence = when (filters.sortBy) {
            SORT_BY_APP_NAME -> sequence.sortedWith(collatorComparator { it.label })
            SORT_BY_UPDATE_TIME -> sequence.sortedBy { -it.packageInfo.lastUpdateTime }
            else -> throw IllegalArgumentException()
        }
        if (filters.isConfiguredOnly) {
            sequence = sequence.filter { it.ruleCount > 0 }
        }
        return sequence.toList()
    }

    @Test
    fun singlePassComparatorMatchesLegacyTwoPassSortForNameAndUpdateTime() {
        val input = listOf(
            appModel("com.a", "Charlie", ruleCount = 1, lastUpdateTime = 200L),
            appModel("com.b", "Alpha", ruleCount = 3, lastUpdateTime = 100L),
            appModel("com.c", "Bravo", ruleCount = 1, lastUpdateTime = 500L),
            appModel("com.d", "Delta", ruleCount = 3, lastUpdateTime = 400L),
            appModel("com.e", "Bravo", ruleCount = 1, lastUpdateTime = 500L),
            appModel("com.f", "Echo", ruleCount = 0, lastUpdateTime = 900L),
            appModel("com.g", "Alpha", ruleCount = 0, lastUpdateTime = 300L),
        )

        for (sortBy in listOf(SORT_BY_APP_NAME, SORT_BY_UPDATE_TIME)) {
            for (configuredOnly in listOf(true, false)) {
                val filters = defaultFilters(sortBy = sortBy, isConfiguredOnly = configuredOnly)
                assertEquals(
                    "Mismatch for sortBy=$sortBy isConfiguredOnly=$configuredOnly",
                    legacyTwoPassSort(input, filters),
                    transformAppList(input, filters),
                )
            }
        }
    }

    @Test
    fun transformAppListFiltersSystemAppsAndSearchQuery() {
        val input = listOf(
            appModel("com.user.photos", "Photos", isSystem = false),
            appModel("com.android.systemui", "System UI", isSystem = true),
            appModel("com.user.music", "Music Player", isSystem = false),
        )

        val hiddenSystem = transformAppList(input, defaultFilters(isHideSystemApp = true))
        assertEquals(listOf("com.user.music", "com.user.photos"), hiddenSystem.map { it.packageInfo.packageName })

        val searchedByPackage = transformAppList(
            input,
            defaultFilters(isSearching = true, queryText = "photos", isHideSystemApp = true),
        )
        assertEquals(listOf("com.user.photos"), searchedByPackage.map { it.packageInfo.packageName })
    }

    @Test
    fun reloadProgressUpdatesDoNotRetriggerTransformListWhenListIsAlreadyLoaded() = runBlocking {
        val collectorExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "applist-collector-progress-test")
        }
        val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "applist-worker-progress-test")
        }
        val collectorDispatcher = collectorExecutor.asCoroutineDispatcher()
        val workerDispatcher = workerExecutor.asCoroutineDispatcher()
        try {
            val filtersFlow = MutableStateFlow(defaultFilters())
            val transformCount = AtomicInteger(0)
            val pipeline = AppListStatePipeline(
                filtersFlow = filtersFlow,
                defaultDispatcher = workerDispatcher,
                transformer = { list, filters ->
                    transformCount.incrementAndGet()
                    transformAppList(list, filters)
                },
            )

            val initialList = listOf(appModel("com.example.one", "One", ruleCount = 1))
            val updatedList = listOf(
                appModel("com.example.one", "One", ruleCount = 2),
                appModel("com.example.two", "Two", ruleCount = 1),
            )

            val emissions = CopyOnWriteArrayList<AppListState>()
            val initialDoneLatch = CountDownLatch(1)
            val reloadStartedLatch = CountDownLatch(1)
            val reloadDoneLatch = CountDownLatch(1)

            val collectorJob = launch(collectorDispatcher) {
                pipeline.appsFlow.collect { state ->
                    emissions += state
                    when {
                        state is AppListState.Done && state.list.size == 1 -> initialDoneLatch.countDown()
                        state is AppListState.Loading && state.list != null -> reloadStartedLatch.countDown()
                        state is AppListState.Done && state.list.size == 2 -> reloadDoneLatch.countDown()
                    }
                }
            }
            try {
                pipeline.onLoaded(initialList)
                assertTrue("Timed out waiting for initial Done", initialDoneLatch.await(5, TimeUnit.SECONDS))
                val transformsAfterInitialLoad = transformCount.get()
                assertEquals(1, transformsAfterInitialLoad)

                val emissionsBeforeReload = emissions.size
                pipeline.onLoadStarted()
                assertTrue("Timed out waiting for reload Loading state", reloadStartedLatch.await(5, TimeUnit.SECONDS))

                for (progress in 1..100) {
                    pipeline.onProgress(progress)
                }
                // Flush worker and collector queues to verify no errant work or emissions occurred.
                workerExecutor.submit {}.get(5, TimeUnit.SECONDS)
                collectorExecutor.submit {}.get(5, TimeUnit.SECONDS)

                assertEquals(
                    "Progress updates during reload must not invoke transformList",
                    transformsAfterInitialLoad,
                    transformCount.get(),
                )
                assertEquals(
                    "Progress updates during reload with existing list must not emit extra states",
                    emissionsBeforeReload + 1,
                    emissions.size,
                )

                pipeline.onLoaded(updatedList)
                assertTrue("Timed out waiting for reload Done", reloadDoneLatch.await(5, TimeUnit.SECONDS))
                assertEquals(
                    "Completing reload must invoke transformList exactly once",
                    transformsAfterInitialLoad + 1,
                    transformCount.get(),
                )
            } finally {
                collectorJob.cancelAndJoin()
            }
        } finally {
            collectorDispatcher.close()
            workerDispatcher.close()
            collectorExecutor.shutdownNow()
            workerExecutor.shutdownNow()
        }
    }

    @Test
    fun transformListRunsOffCollectorThreadForLoadSearchAndFilterUpdates() = runBlocking {
        val collectorThreadName = "applist-collector-thread"
        val workerThreadName = "applist-bg-worker"
        val collectorExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, collectorThreadName)
        }
        val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, workerThreadName)
        }
        val collectorDispatcher = collectorExecutor.asCoroutineDispatcher()
        val workerDispatcher = workerExecutor.asCoroutineDispatcher()
        try {
            val filtersFlow = MutableStateFlow(defaultFilters())
            val transformThreads = CopyOnWriteArrayList<String>()
            val pipeline = AppListStatePipeline(
                filtersFlow = filtersFlow,
                defaultDispatcher = workerDispatcher,
                transformer = { list, filters ->
                    transformThreads += Thread.currentThread().name
                    transformAppList(list, filters)
                },
            )

            val loadLatch = CountDownLatch(1)
            val searchLatch = CountDownLatch(1)
            val sortLatch = CountDownLatch(1)

            val collectorJob = launch(collectorDispatcher) {
                pipeline.appsFlow.collect { state ->
                    if (state is AppListState.Done) {
                        when (transformThreads.size) {
                            1 -> loadLatch.countDown()
                            2 -> searchLatch.countDown()
                            3 -> sortLatch.countDown()
                        }
                    }
                }
            }
            try {
                pipeline.onLoaded(
                    listOf(
                        appModel("com.example.alpha", "Alpha", lastUpdateTime = 100L),
                        appModel("com.example.beta", "Beta", lastUpdateTime = 200L),
                    ),
                )
                assertTrue(loadLatch.await(5, TimeUnit.SECONDS))

                filtersFlow.value = defaultFilters(isSearching = true, queryText = "alpha")
                assertTrue(searchLatch.await(5, TimeUnit.SECONDS))

                filtersFlow.value = defaultFilters(sortBy = SORT_BY_UPDATE_TIME)
                assertTrue(sortLatch.await(5, TimeUnit.SECONDS))

                assertEquals(3, transformThreads.size)
                transformThreads.forEach { threadName ->
                    assertTrue(
                        "Expected worker thread '$workerThreadName', got '$threadName'",
                        threadName.startsWith(workerThreadName),
                    )
                    assertFalse(
                        "Expected transformList not to run on collector thread '$collectorThreadName'",
                        threadName.startsWith(collectorThreadName),
                    )
                }
            } finally {
                collectorJob.cancelAndJoin()
            }
        } finally {
            collectorDispatcher.close()
            workerDispatcher.close()
            collectorExecutor.shutdownNow()
            workerExecutor.shutdownNow()
        }
    }

    @Test
    fun initialLoadEmitsProgressWhenListIsNullAndDoesNotFlashEmptyDone() = runBlocking {
        val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "applist-initial-load-test")
        }
        val workerDispatcher = workerExecutor.asCoroutineDispatcher()
        try {
            val filtersFlow = MutableStateFlow(defaultFilters())
            val pipeline = AppListStatePipeline(
                filtersFlow = filtersFlow,
                defaultDispatcher = workerDispatcher,
            )

            val states = withTimeout(5_000L) {
                val collected = CopyOnWriteArrayList<AppListState>()
                val job = launch {
                    pipeline.appsFlow.take(3).toList(collected)
                }
                while (collected.isEmpty()) {
                    delay(5)
                }
                pipeline.onProgress(50)
                while (collected.size < 2) {
                    delay(5)
                }
                pipeline.onLoaded(listOf(appModel("com.example.app", "App")))
                job.join()
                collected
            }

            assertEquals(AppListState.Loading(0, null), states[0])
            assertEquals(AppListState.Loading(50, null), states[1])
            assertTrue(states[2] is AppListState.Done)
            assertFalse((states[2] as AppListState.Done).list.isEmpty())
        } finally {
            workerDispatcher.close()
            workerExecutor.shutdownNow()
        }
    }
}
