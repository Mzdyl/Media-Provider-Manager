package me.gm.cleaner.plugin.recording

import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_DELETE
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_INSERT
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_QUERY
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import org.junit.Assert.*
import org.junit.Test

class RecordWriterSchedulingTest {
    private class FakeSchedulerHarness(initiallyEnabled: Boolean = true) {
        val buffer = RecordBuffer(initiallyEnabled, "sched-session")
        val postedDelays = mutableListOf<Long>()
        var cancelCount = 0
        private val task = Runnable { }
        val scheduler = FlushScheduler(
            postDelayed = { _, delay -> postedDelays += delay },
            removeCallbacks = { _ -> cancelCount++ },
            task = task,
        )

        fun offer(record: MediaProviderRecord, ticket: RecordBuffer.Ticket? = null) {
            if (buffer.offer(record, ticket)) {
                scheduler.schedule(buffer.hasPending(), buffer.hasPriorityPending())
            }
        }

        fun simulateFlush(): List<MediaProviderRecord> {
            scheduler.onRunStart()
            val batch = buffer.drain()
            scheduler.schedule(buffer.hasPending(), buffer.hasPriorityPending())
            return batch
        }
    }

    private fun querySample(now: Long = 1_000_000L) = MediaProviderRecord(
        id = 0,
        timeMillis = now,
        packageName = "test.app",
        match = 1,
        operation = OP_QUERY,
        data = listOf("/a.jpg"),
        mimeType = listOf("image/jpeg"),
        intercepted = listOf(true),
        sampleKind = RecordPolicy.SAMPLE_DETAILS,
    )

    private fun queryCounterOnly(now: Long = 1_000_000L) = MediaProviderRecord(
        id = 0,
        timeMillis = now,
        packageName = "test.app",
        match = 1,
        operation = OP_QUERY,
        data = emptyList(),
        mimeType = emptyList(),
        intercepted = emptyList(),
        sampleKind = RecordPolicy.SAMPLE_NONE,
    )

    private fun mutation(operation: Int, now: Long = 1_000_000L) = MediaProviderRecord(
        id = 0,
        timeMillis = now,
        packageName = "test.app",
        match = 1,
        operation = operation,
        data = listOf("/b.jpg"),
        mimeType = listOf("image/jpeg"),
        intercepted = listOf(false),
        sampleKind = RecordPolicy.SAMPLE_DETAILS,
    )

    @Test
    fun counterOnlySampleNoneQueriesScheduleCoalescedDelayInsteadOf100ms() {
        val harness = FakeSchedulerHarness()
        val firstTicket = harness.buffer.query("test.app", 1, true, 1_000_000L)!!
        assertTrue(firstTicket.capture)
        harness.offer(querySample(1_000_000L), firstTicket)
        assertEquals(listOf(RecordWriter.FAST_FLUSH_DELAY_MS), harness.postedDelays)
        assertEquals(1, harness.simulateFlush().size)

        harness.postedDelays.clear()
        harness.cancelCount = 0

        repeat(5) { idx ->
            val ticket = harness.buffer.query("test.app", 1, true, 1_000_000L + idx * 10L)!!
            assertFalse(ticket.capture)
            harness.offer(queryCounterOnly(1_000_000L + idx * 10L), ticket)
        }

        assertEquals(listOf(RecordWriter.COALESCE_FLUSH_DELAY_MS), harness.postedDelays)
        assertTrue(RecordWriter.COALESCE_FLUSH_DELAY_MS in 1_000L..2_000L)
        assertEquals(0, harness.cancelCount)
        assertEquals(RecordWriter.COALESCE_FLUSH_DELAY_MS, harness.scheduler.scheduledDelayMs)
    }

    @Test
    fun nonQueryRecordReschedulesPendingCoalescedFlushBackTo100ms() {
        val harness = FakeSchedulerHarness()
        val first = harness.buffer.query("test.app", 1, true, 1_000_000L)!!
        harness.offer(querySample(), first)
        harness.simulateFlush()
        harness.postedDelays.clear()
        harness.cancelCount = 0

        val repeat = harness.buffer.query("test.app", 1, true, 1_000_100L)!!
        harness.offer(queryCounterOnly(1_000_100L), repeat)
        assertEquals(listOf(RecordWriter.COALESCE_FLUSH_DELAY_MS), harness.postedDelays)

        harness.offer(mutation(OP_INSERT, 1_000_200L))
        assertEquals(1, harness.cancelCount)
        assertEquals(
            listOf(RecordWriter.COALESCE_FLUSH_DELAY_MS, RecordWriter.FAST_FLUSH_DELAY_MS),
            harness.postedDelays,
        )
        assertEquals(RecordWriter.FAST_FLUSH_DELAY_MS, harness.scheduler.scheduledDelayMs)
    }

    @Test
    fun lateArrivingSampleReschedulesPendingCoalescedFlushBackTo100ms() {
        val harness = FakeSchedulerHarness()
        val first = harness.buffer.query("test.app", 1, true, 1_000_000L)!!
        val second = harness.buffer.query("test.app", 1, true, 1_000_010L)!!

        // Concurrent SAMPLE_NONE arrives first.
        harness.offer(queryCounterOnly(1_000_010L), second)
        assertEquals(listOf(RecordWriter.COALESCE_FLUSH_DELAY_MS), harness.postedDelays)

        // Captured sample arrives late and must pull the flush back to 100ms.
        harness.offer(querySample(1_000_000L), first)
        assertEquals(1, harness.cancelCount)
        assertEquals(
            listOf(RecordWriter.COALESCE_FLUSH_DELAY_MS, RecordWriter.FAST_FLUSH_DELAY_MS),
            harness.postedDelays,
        )
        assertEquals(RecordWriter.FAST_FLUSH_DELAY_MS, harness.scheduler.scheduledDelayMs)
    }

    @Test
    fun newQueryBucketWithSampleReschedulesCoalescedFlushAndCounterOnlyDoesNotSlowFastFlush() {
        val harness = FakeSchedulerHarness()
        val bucketA1 = harness.buffer.query("test.app", 1, true, 1_000_000L)!!
        harness.offer(querySample(1_000_000L), bucketA1)
        harness.simulateFlush()
        harness.postedDelays.clear()
        harness.cancelCount = 0

        val bucketA2 = harness.buffer.query("test.app", 1, true, 1_000_050L)!!
        harness.offer(queryCounterOnly(1_000_050L), bucketA2)
        assertEquals(listOf(RecordWriter.COALESCE_FLUSH_DELAY_MS), harness.postedDelays)

        val bucketB1 = harness.buffer.query("other.app", 1, true, 1_000_060L)!!
        harness.offer(querySample(1_000_060L).copy(packageName = "other.app"), bucketB1)
        assertEquals(1, harness.cancelCount)
        assertEquals(
            listOf(RecordWriter.COALESCE_FLUSH_DELAY_MS, RecordWriter.FAST_FLUSH_DELAY_MS),
            harness.postedDelays,
        )

        // Another counter-only update must not cancel or slow the pending 100ms flush.
        val bucketA3 = harness.buffer.query("test.app", 1, true, 1_000_070L)!!
        harness.offer(queryCounterOnly(1_000_070L), bucketA3)
        assertEquals(1, harness.cancelCount)
        assertEquals(2, harness.postedDelays.size)
        assertEquals(RecordWriter.FAST_FLUSH_DELAY_MS, harness.scheduler.scheduledDelayMs)
    }

    @Test
    fun postFlushReschedulingAndCancelRespectRemainingPendingPriority() {
        val harness = FakeSchedulerHarness()
        val first = harness.buffer.query("test.app", 1, true, 1_000_000L)!!
        harness.offer(querySample(1_000_000L), first)
        harness.simulateFlush()
        harness.postedDelays.clear()
        harness.cancelCount = 0

        // Queue WRITE_BATCH priority deletes plus 1 counter-only query after them.
        repeat(RecordPolicy.WRITE_BATCH) { i ->
            harness.offer(mutation(OP_DELETE, 1_000_100L + i))
        }
        val counterTicket = harness.buffer.query("test.app", 1, true, 1_000_500L)!!
        harness.offer(queryCounterOnly(1_000_500L), counterTicket)
        assertEquals(listOf(RecordWriter.FAST_FLUSH_DELAY_MS), harness.postedDelays)

        // Draining the first WRITE_BATCH leaves only the counter-only query, so next delay is coalesced.
        val batch = harness.simulateFlush()
        assertEquals(RecordPolicy.WRITE_BATCH, batch.size)
        assertEquals(
            listOf(RecordWriter.FAST_FLUSH_DELAY_MS, RecordWriter.COALESCE_FLUSH_DELAY_MS),
            harness.postedDelays,
        )

        // Cancel clears scheduled delay cleanly.
        harness.scheduler.cancel()
        assertNull(harness.scheduler.scheduledDelayMs)
        assertEquals(1, harness.cancelCount)
    }

    @Test
    fun counterOnlyBacklogSwitchesToFastFlushDelay() {
        val harness = FakeSchedulerHarness()
        val offerAll = {
            repeat(RecordPolicy.WRITE_BATCH) { i ->
                val ticket = harness.buffer.query("pkg.$i", 1, true, 1_000_000L + i)
                harness.offer(queryCounterOnly(1_000_000L + i).copy(packageName = "pkg.$i"), ticket)
            }
        }
        offerAll()
        assertTrue(harness.buffer.hasBacklog())
        assertEquals(RecordWriter.FAST_FLUSH_DELAY_MS, harness.scheduler.scheduledDelayMs)
    }
}
