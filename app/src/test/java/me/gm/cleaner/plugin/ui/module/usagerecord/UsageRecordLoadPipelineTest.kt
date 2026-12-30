package me.gm.cleaner.plugin.ui.module.usagerecord

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_QUERY
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class UsageRecordLoadPipelineTest {

    @Test
    fun startupExecutesSingleLoadWithoutConcurrentOverlap() = runBlocking {
        val activeLoads = AtomicInteger(0)
        val maxConcurrentLoads = AtomicInteger(0)
        val loadCount = AtomicInteger(0)
        val firstLoadStarted = CompletableDeferred<Unit>()
        val releaseFirstLoad = CompletableDeferred<Unit>()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val pipeline = UsageRecordPipeline(
                scope = scope,
                isHideQueryFlow = MutableStateFlow(false),
                isHideInsertFlow = MutableStateFlow(false),
                isHideDeleteFlow = MutableStateFlow(false),
                loadRecords = {
                    val active = activeLoads.incrementAndGet()
                    maxConcurrentLoads.accumulateAndGet(active, ::maxOf)
                    loadCount.incrementAndGet()
                    firstLoadStarted.complete(Unit)
                    try {
                        releaseFirstLoad.await()
                        listOf(record(1))
                    } finally {
                        activeLoads.decrementAndGet()
                    }
                },
                todayProvider = { LocalDate.of(2026, 6, 15) },
                filterDispatcher = Dispatchers.Unconfined,
            )

            withTimeout(2_000) { firstLoadStarted.await() }
            assertEquals(1, loadCount.get())
            assertEquals(1, maxConcurrentLoads.get())

            releaseFirstLoad.complete(Unit)
            val state = withTimeout(2_000) {
                pipeline.recordsFlow.first { it is UsageRecordState.Done } as UsageRecordState.Done
            }
            assertEquals(listOf(1), state.list.map { it.id })
            assertEquals(1, loadCount.get())
            assertEquals(1, maxConcurrentLoads.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun observerRefreshOnTodayUpdatesInPlaceWithoutResettingToLoading() = runBlocking {
        val loadCount = AtomicInteger(0)
        val secondLoadStarted = CompletableDeferred<Unit>()
        val releaseSecondLoad = CompletableDeferred<Unit>()
        val observedStates = CopyOnWriteArrayList<UsageRecordState>()
        val today = LocalDate.of(2026, 6, 15)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val pipeline = UsageRecordPipeline(
                scope = scope,
                isHideQueryFlow = MutableStateFlow(false),
                isHideInsertFlow = MutableStateFlow(false),
                isHideDeleteFlow = MutableStateFlow(false),
                loadRecords = {
                    when (loadCount.incrementAndGet()) {
                        1 -> listOf(record(1))
                        else -> {
                            secondLoadStarted.complete(Unit)
                            releaseSecondLoad.await()
                            listOf(record(1), record(2))
                        }
                    }
                },
                todayProvider = { today },
                filterDispatcher = Dispatchers.Unconfined,
            )

            val firstDone = withTimeout(2_000) {
                pipeline.recordsFlow.first { it is UsageRecordState.Done } as UsageRecordState.Done
            }
            assertEquals(listOf(1), firstDone.list.map { it.id })
            assertFalse(firstDone.isRefreshing)

            val collector = scope.launch {
                pipeline.recordsFlow.collect { state ->
                    observedStates += state
                }
            }

            // Trigger observer update for today
            pipeline.onMediaChanged()
            withTimeout(2_000) { secondLoadStarted.await() }

            // While refreshing, loaded list must remain mounted (never reset to Loading)
            val refreshingState = withTimeout(2_000) {
                pipeline.recordsFlow.first { it is UsageRecordState.Done && it.isRefreshing } as UsageRecordState.Done
            }
            assertEquals(listOf(1), refreshingState.list.map { it.id })
            assertTrue(observedStates.none { it is UsageRecordState.Loading })

            releaseSecondLoad.complete(Unit)
            val updatedState = withTimeout(2_000) {
                pipeline.recordsFlow.first {
                    it is UsageRecordState.Done && !it.isRefreshing && it.list.size == 2
                } as UsageRecordState.Done
            }
            assertEquals(listOf(1, 2), updatedState.list.map { it.id })
            assertTrue(observedStates.none { it is UsageRecordState.Loading })
            collector.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun observerRefreshSkipsPastDatesWhileExplicitReloadStillRuns() = runBlocking {
        val loadCount = AtomicInteger(0)
        val loadedDates = CopyOnWriteArrayList<LocalDate>()
        val today = LocalDate.of(2026, 6, 15)
        val yesterday = LocalDate.of(2026, 6, 14)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val pipeline = UsageRecordPipeline(
                scope = scope,
                isHideQueryFlow = MutableStateFlow(false),
                isHideInsertFlow = MutableStateFlow(false),
                isHideDeleteFlow = MutableStateFlow(false),
                loadRecords = { params ->
                    loadCount.incrementAndGet()
                    loadedDates += params.date
                    listOf(record(loadCount.get()))
                },
                todayProvider = { today },
                filterDispatcher = Dispatchers.Unconfined,
            )

            assertEquals(1, loadCount.get())
            assertEquals(listOf(today), loadedDates)

            // Switch to yesterday -> triggers 1 load for yesterday
            pipeline.selectDate(yesterday)
            assertEquals(2, loadCount.get())
            assertEquals(listOf(today, yesterday), loadedDates)

            // Observer notification while viewing yesterday must NOT trigger a reload
            pipeline.onMediaChanged()
            assertEquals(2, loadCount.get())

            // Explicit reload (e.g. clear records or binder reconnect) MUST still reload yesterday
            pipeline.reload()
            assertEquals(3, loadCount.get())
            assertEquals(listOf(today, yesterday, yesterday), loadedDates)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rapidFilterAndDateChangesCancelPriorInFlightLoads() = runBlocking {
        val isHideQuery = MutableStateFlow(false)
        val firstLoadStarted = CompletableDeferred<Unit>()
        val firstLoadCancelled = CompletableDeferred<Unit>()
        val secondLoadCompleted = CompletableDeferred<Unit>()
        val loadCount = AtomicInteger(0)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val pipeline = UsageRecordPipeline(
                scope = scope,
                isHideQueryFlow = isHideQuery,
                isHideInsertFlow = MutableStateFlow(false),
                isHideDeleteFlow = MutableStateFlow(false),
                loadRecords = { params ->
                    val callIndex = loadCount.incrementAndGet()
                    if (callIndex == 1) {
                        firstLoadStarted.complete(Unit)
                        try {
                            CompletableDeferred<Unit>().await()
                        } catch (e: CancellationException) {
                            firstLoadCancelled.complete(Unit)
                            throw e
                        }
                    }
                    secondLoadCompleted.complete(Unit)
                    if (params.isHideQuery) listOf(record(2)) else listOf(record(1))
                },
                todayProvider = { LocalDate.of(2026, 6, 15) },
                filterDispatcher = Dispatchers.Unconfined,
            )

            withTimeout(2_000) { firstLoadStarted.await() }

            // Toggle filter while first load is in flight -> cancels first load
            isHideQuery.value = true

            withTimeout(2_000) { firstLoadCancelled.await() }
            withTimeout(2_000) { secondLoadCompleted.await() }

            val finalState = withTimeout(2_000) {
                pipeline.recordsFlow.first { it is UsageRecordState.Done && !it.isRefreshing } as UsageRecordState.Done
            }
            assertEquals(listOf(2), finalState.list.map { it.id })
        } finally {
            scope.cancel()
        }
    }

    private fun record(id: Int): MediaProviderRecord = MediaProviderRecord(
        id = id,
        timeMillis = 1_700_000_000_000L + id,
        packageName = "com.example.app$id",
        match = 0,
        operation = OP_QUERY,
        data = listOf("/DCIM/file$id.jpg"),
        mimeType = listOf("image/jpeg"),
        intercepted = listOf(false),
    )
}
