package me.gm.cleaner.plugin.ui.module.usagerecord

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_DELETE
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_INSERT
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_QUERY
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class UsageRecordFilterStateTest {

    @Test
    fun buildEnabledOperationsIncludesOperationsWhenHideFlagsAreFalse() {
        assertEquals(
            listOf(OP_QUERY, OP_INSERT, OP_DELETE),
            buildEnabledOperations(isHideQuery = false, isHideInsert = false, isHideDelete = false),
        )
        assertEquals(
            listOf(OP_INSERT, OP_DELETE),
            buildEnabledOperations(isHideQuery = true, isHideInsert = false, isHideDelete = false),
        )
        assertEquals(
            listOf(OP_QUERY, OP_DELETE),
            buildEnabledOperations(isHideQuery = false, isHideInsert = true, isHideDelete = false),
        )
        assertEquals(
            listOf(OP_QUERY, OP_INSERT),
            buildEnabledOperations(isHideQuery = false, isHideInsert = false, isHideDelete = true),
        )
        assertEquals(
            emptyList<Int>(),
            buildEnabledOperations(isHideQuery = true, isHideInsert = true, isHideDelete = true),
        )
    }

    @Test
    fun stepDateMovesBackwardAndClampsToTodayIncludingMidnightRollover() = runBlocking {
        var today = LocalDate.of(2026, 6, 15)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val pipeline = UsageRecordPipeline(
                scope = scope,
                isHideQueryFlow = MutableStateFlow(false),
                isHideInsertFlow = MutableStateFlow(false),
                isHideDeleteFlow = MutableStateFlow(false),
                loadRecords = { emptyList() },
                todayProvider = { today },
                filterDispatcher = Dispatchers.Unconfined,
            )

            assertEquals(LocalDate.of(2026, 6, 15), pipeline.selectedDateFlow.value)

            // Stepping forward on today stays clamped to today
            pipeline.stepDate(1)
            assertEquals(LocalDate.of(2026, 6, 15), pipeline.selectedDateFlow.value)

            // Stepping backward moves to previous days
            pipeline.stepDate(-1)
            assertEquals(LocalDate.of(2026, 6, 14), pipeline.selectedDateFlow.value)
            pipeline.stepDate(-2)
            assertEquals(LocalDate.of(2026, 6, 12), pipeline.selectedDateFlow.value)

            // Stepping forward moves toward today and clamps if overshooting
            pipeline.stepDate(10)
            assertEquals(LocalDate.of(2026, 6, 15), pipeline.selectedDateFlow.value)

            // Midnight rollover allows stepping into the new day
            today = LocalDate.of(2026, 6, 16)
            pipeline.stepDate(1)
            assertEquals(LocalDate.of(2026, 6, 16), pipeline.selectedDateFlow.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun toggleSearchClearsQueryTextWhenClosingAndFiltersRecordsWhenOpen() = runBlocking {
        val sampleRecords = listOf(
            testRecord(id = 1, packageName = "com.example.photos", label = "Gallery", data = listOf("/DCIM/cat.jpg")),
            testRecord(id = 2, packageName = "com.example.music", label = "Player", data = listOf("/Music/song.mp3")),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val pipeline = UsageRecordPipeline(
                scope = scope,
                isHideQueryFlow = MutableStateFlow(false),
                isHideInsertFlow = MutableStateFlow(false),
                isHideDeleteFlow = MutableStateFlow(false),
                loadRecords = { sampleRecords },
                todayProvider = { LocalDate.of(2026, 6, 15) },
                filterDispatcher = Dispatchers.Unconfined,
            )

            val initial = withTimeout(2_000) {
                pipeline.recordsFlow.first { it is UsageRecordState.Done } as UsageRecordState.Done
            }
            assertEquals(2, initial.list.size)
            assertFalse(pipeline.isSearching)

            // Open search and filter by query
            pipeline.toggleSearch()
            assertTrue(pipeline.isSearching)
            pipeline.queryText = "cat.jpg"

            val filtered = withTimeout(2_000) {
                pipeline.recordsFlow.first { it is UsageRecordState.Done && it.list.size == 1 } as UsageRecordState.Done
            }
            assertEquals("com.example.photos", filtered.list.single().packageName)

            // Closing search clears queryText and restores full list
            pipeline.toggleSearch()
            assertFalse(pipeline.isSearching)
            assertEquals("", pipeline.queryText)

            val restored = withTimeout(2_000) {
                pipeline.recordsFlow.first { it is UsageRecordState.Done && it.list.size == 2 } as UsageRecordState.Done
            }
            assertEquals(2, restored.list.size)

            // Reopening search starts empty
            pipeline.toggleSearch()
            assertTrue(pipeline.isSearching)
            assertEquals("", pipeline.queryText)
        } finally {
            scope.cancel()
        }
    }

    private fun testRecord(
        id: Int,
        packageName: String,
        label: String?,
        data: List<String>,
    ): MediaProviderRecord = MediaProviderRecord(
        id = id,
        timeMillis = 1_700_000_000_000L + id,
        packageName = packageName,
        match = 0,
        operation = OP_QUERY,
        data = data,
        mimeType = listOf("image/jpeg"),
        intercepted = listOf(false),
    ).apply {
        this.label = label
    }
}
