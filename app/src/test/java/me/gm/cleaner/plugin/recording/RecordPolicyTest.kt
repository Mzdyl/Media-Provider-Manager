package me.gm.cleaner.plugin.recording

import me.gm.cleaner.plugin.dao.MediaProviderRecord
import org.junit.Assert.*
import org.junit.Test

class RecordPolicyTest {
    private fun event(now: Long = 1_000_000, data: List<String> = listOf("/one.png")) = MediaProviderRecord(
        0, now, "test.app", 1, 0, data, data.map { "image/png" }, data.map { true })

    @Test fun hugeDetailsAndEscapedCharactersStayWithinSerializedBudget() {
        val source = event(data = List(1000) { "\u0001\"\\😀".repeat(20_000) })
        val result = RecordPolicy.bound(source)!!
        assertTrue(result.detailsTruncated)
        assertTrue(result.data.size <= RecordPolicy.MAX_DETAILS)
        assertTrue(RecordPolicy.detailBytes(result) <= RecordPolicy.MAX_DETAIL_BYTES)
        assertEquals(result.data.size, result.intercepted.size)
        assertTrue(result.intercepted.all { it })
        assertEquals(1000, source.data.size)
    }

    @Test fun clippingDoesNotSplitUnicodeOrWalkTheWholeHugeString() {
        assertEquals("汉😀", RecordPolicy.clip("汉😀字", 7))
        assertEquals("汉", RecordPolicy.clip("汉😀字", 6))
        assertEquals("abc", RecordPolicy.clip("abcdef", 3))
    }

    @Test fun malformedAlignedDataAndOversizedPackageAreRejected() {
        assertNull(RecordPolicy.bound(event().copy(intercepted = emptyList())))
        assertNull(RecordPolicy.bound(event().copy(packageName = "x".repeat(10_000))))
    }

    @Test fun auxiliaryLimitPreservesOffsetAndNeverExpandsCallerLimit() {
        assertEquals("17", RecordPolicy.capSqlLimit(null, 17))
        assertEquals("5 OFFSET 12", RecordPolicy.capSqlLimit("5 OFFSET 12", 17))
        assertEquals("17 OFFSET 12", RecordPolicy.capSqlLimit("12,1000", 17))
        assertEquals("0", RecordPolicy.capSqlLimit("0", 17))
        assertEquals("17", RecordPolicy.capSqlLimit("-1", 17))
        assertNull(RecordPolicy.capSqlLimit("10; DELETE FROM x", 17))
        assertNull(RecordPolicy.capSqlLimit("999999999999999999999999999999", 17))
    }

    @Test fun repeatQueriesKeepCountsAndOnlyOneClearlyIdentifiedSample() {
        val buffer = RecordBuffer(true, "session")
        repeat(20_000) {
            val ticket = buffer.query("test.app", 1, true, 1_000_000)!!
            assertEquals(it == 0, ticket.capture)
            val record = if (ticket.capture) event() else event().copy(data = emptyList(), mimeType = emptyList(),
                intercepted = emptyList(), sampleKind = RecordPolicy.SAMPLE_NONE)
            assertTrue(buffer.offer(record, ticket))
        }
        val row = buffer.drain().single()
        assertEquals(20_000, row.eventCount)
        assertEquals(listOf("/one.png"), row.data)
        assertEquals(listOf(true), row.intercepted)
    }

    @Test fun concurrentFirstSampleArrivingLateReplacesOnlyMissingDetails() {
        val buffer = RecordBuffer(true)
        val first = buffer.query("test.app", 1, true, 1_000_000)!!
        val second = buffer.query("test.app", 1, true, 1_000_001)!!
        buffer.offer(event(1_000_001).copy(data = emptyList(), mimeType = emptyList(), intercepted = emptyList(), sampleKind = 0), second)
        buffer.offer(event(), first)
        val row = buffer.drain().single()
        assertEquals(2, row.eventCount)
        assertEquals(1_000_000, row.sampleTimeMillis)
        assertEquals(1_000_001, row.lastTimeMillis)
        assertEquals(listOf(true), row.intercepted)
    }

    @Test fun windowAndFilterChangesCannotMergeDifferentGroups() {
        val buffer = RecordBuffer(true)
        val a = buffer.query("test.app", 1, true, 59_999)!!
        val b = buffer.query("test.app", 1, true, 60_000)!!
        val c = buffer.query("test.app", 1, false, 60_000)!!
        val d = buffer.query("other.app", 1, true, 60_000)!!
        assertEquals(4, setOf(a.key,b.key,c.key,d.key).size)
        assertTrue(listOf(a,b,c,d).all { it.capture })
    }

    @Test fun clearAndDisableInvalidateInflightSamplesAndQueuedWork() {
        val buffer = RecordBuffer(true)
        val old = buffer.query("test.app", 1, true, 1_000_000)!!
        buffer.offer(event(),old)
        buffer.reset()
        assertFalse(buffer.offer(event(), old))
        assertTrue(buffer.drain().isEmpty())
        val current = buffer.query("test.app",1,true,1_000_000)!!
        assertNotEquals(old.key,current.key)
        buffer.setEnabled(false)
        assertFalse(buffer.offer(event(),current))
        assertNull(buffer.query("test.app",1,true,1_000_000))
        buffer.setEnabled(true)
        assertTrue(buffer.query("test.app",1,true,1_000_000)!!.capture)
    }

    @Test fun pendingQueueHasAHardBoundUnderDistinctFloods() {
        val buffer=RecordBuffer(true)
        repeat(10_000) { buffer.offer(event().copy(operation=1)) }
        var rows=0
        while(buffer.hasPending()) rows+=buffer.drain().size
        assertEquals(RecordPolicy.MAX_PENDING,rows)
        assertEquals((10_000-RecordPolicy.MAX_PENDING).toLong(),buffer.dropped)
    }

    @Test fun concurrentProducersDoNotLoseAcceptedAggregateCounts() {
        val buffer=RecordBuffer(true)
        val threads=List(8) { Thread {
            repeat(500) {
                val ticket=buffer.query("test.app",1,true,1_000_000)!!
                buffer.offer(event(),ticket)
            }
        } }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertEquals(4_000,buffer.drain().single().eventCount)
    }

    @Test fun disabledBufferStartsEmptyRejectsOffersAndResetsOnDisable() {
        val buffer = RecordBuffer(false, "idle-session")
        assertFalse(buffer.enabled)
        assertFalse(buffer.hasPending())
        assertNull(buffer.query("test.app", 1, true, 1_000_000))
        assertFalse(buffer.offer(event()))
        assertEquals(0L, buffer.dropped)

        buffer.setEnabled(true)
        assertTrue(buffer.enabled)
        val prior = buffer.query("test.app", 1, true, 1_000_000)!!
        assertTrue(prior.capture)
        assertTrue(buffer.offer(event(), prior))
        assertTrue(buffer.hasPending())

        buffer.setEnabled(false)
        assertFalse(buffer.enabled)
        assertFalse(buffer.hasPending())
        assertTrue(buffer.drain().isEmpty())

        buffer.setEnabled(true)
        assertFalse(buffer.offer(event(), prior))
        val fresh = buffer.query("test.app", 1, true, 1_000_000)!!
        assertTrue(fresh.capture)
        assertTrue(fresh.generation > prior.generation)
        assertNotEquals(prior.key, fresh.key)
        assertTrue(buffer.offer(event(), fresh))
        assertEquals(1, buffer.drain().single().eventCount)
    }

    @Test fun resetAndNoteDroppedPreserveGenerationIsolationAndSaturateCount() {
        val buffer = RecordBuffer(true, "gen-session")
        val t0 = buffer.query("test.app", 1, true, 1_000_000)!!
        buffer.reset()
        val t1 = buffer.query("test.app", 1, true, 1_000_000)!!
        buffer.reset()
        val t2 = buffer.query("test.app", 1, true, 1_000_000)!!

        assertEquals(3, setOf(t0.generation, t1.generation, t2.generation).size)
        assertEquals(3, setOf(t0.key, t1.key, t2.key).size)
        assertFalse(buffer.offer(event(), t0))
        assertFalse(buffer.offer(event(), t1))
        assertTrue(buffer.offer(event(), t2))
        assertEquals(1, buffer.drain().size)

        buffer.noteDropped(5)
        assertEquals(5L, buffer.dropped)
        buffer.noteDropped(Long.MAX_VALUE)
        assertEquals(Long.MAX_VALUE, buffer.dropped)
    }

    @Test fun retentionAndDetailBoundsEnforceLimitsAndSanitizeInvalidInputs() {
        assertEquals(7L * 24 * 60 * 60 * 1000, RecordPolicy.RETENTION_MS)
        assertNull(RecordPolicy.bound(event().copy(packageName = "   ")))
        assertNull(RecordPolicy.bound(event().copy(packageName = "汉".repeat(86))))
        assertNull(RecordPolicy.bound(event().copy(operation = -1)))
        assertNull(RecordPolicy.bound(event().copy(operation = 3)))
        assertNull(RecordPolicy.bound(event().copy(mimeType = emptyList())))

        val sanitized = RecordPolicy.bound(event(now = 5_000).copy(eventCount = 0, lastTimeMillis = 1_000))!!
        assertFalse(sanitized.detailsTruncated)
        assertEquals(1, sanitized.eventCount)
        assertEquals(5_000, sanitized.lastTimeMillis)

        val longPath = "/" + "a".repeat(RecordPolicy.MAX_PATH_BYTES + 50)
        val longMime = "image/" + "x".repeat(RecordPolicy.MAX_MIME_BYTES + 20)
        val clipped = RecordPolicy.bound(event(data = listOf(longPath)).copy(mimeType = listOf(longMime)))!!
        assertTrue(clipped.detailsTruncated)
        assertEquals(RecordPolicy.MAX_PATH_BYTES, clipped.data.single().toByteArray(Charsets.UTF_8).size)
        assertEquals(RecordPolicy.MAX_MIME_BYTES, clipped.mimeType.single().toByteArray(Charsets.UTF_8).size)
        assertTrue(RecordPolicy.detailBytes(clipped) <= RecordPolicy.MAX_DETAIL_BYTES)

        val first = event(now = 2_000).copy(aggregateKey = "k", eventCount = Int.MAX_VALUE - 1, lastTimeMillis = 2_500)
        val second = event(now = 1_500).copy(aggregateKey = "k", eventCount = 10, lastTimeMillis = 3_000)
        val merged = RecordPolicy.merge(first, second)
        assertEquals(Int.MAX_VALUE, merged.eventCount)
        assertEquals(1_500, merged.timeMillis)
        assertEquals(3_000, merged.lastTimeMillis)
    }
}
