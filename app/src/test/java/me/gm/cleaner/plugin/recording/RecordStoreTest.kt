package me.gm.cleaner.plugin.recording

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import me.gm.cleaner.plugin.dao.ListConverter
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_QUERY
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

class RecordStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private data class StoredRow(
        val id: Long,
        var timeMillis: Long,
        var lastTimeMillis: Long,
        var eventCount: Int,
        var data: String,
        var mimeType: String,
        var intercepted: String,
        var sampleKind: Int,
        var sampleTimeMillis: Long,
        var detailsTruncated: Int,
        val aggregateKey: String?,
    )

    private data class SqlCall(val sql: String, val args: List<Any?>)

    private class FakeUsageDb {
        val queries = mutableListOf<SqlCall>()
        val execs = mutableListOf<SqlCall>()
        val rowsByKey = linkedMapOf<String, StoredRow>()
        val rowsById = linkedMapOf<Long, StoredRow>()
        private var nextId = 1L

        val db: SupportSQLiteDatabase = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, rawArgs ->
            val args = rawArgs ?: emptyArray()
            when (method.name) {
                "beginTransactionNonExclusive", "setTransactionSuccessful", "endTransaction" -> null
                "query" -> handleQuery(args)
                "execSQL" -> {
                    val sql = args[0] as String
                    val bindArgs = if (args.size > 1 && args[1] is Array<*>) {
                        (args[1] as Array<*>).toList()
                    } else {
                        emptyList()
                    }
                    handleExecSql(sql, bindArgs)
                    null
                }
                else -> throw UnsupportedOperationException("Unexpected SupportSQLiteDatabase call: ${method.name}")
            }
        } as SupportSQLiteDatabase

        fun resetLog() {
            queries.clear()
            execs.clear()
        }

        private fun handleQuery(args: Array<Any?>): Cursor {
            val sql = args[0] as String
            val bindArgs = if (args.size > 1 && args[1] is Array<*>) {
                (args[1] as Array<*>).toList()
            } else {
                emptyList()
            }
            queries += SqlCall(sql, bindArgs)

            return when {
                sql.startsWith("PRAGMA page_size") -> singleLongCursor(4096L)
                sql.startsWith("PRAGMA auto_vacuum") -> singleLongCursor(2L)
                sql.startsWith("PRAGMA page_count") -> singleLongCursor(10L)
                sql.startsWith("PRAGMA ") -> emptyCursor()
                sql.startsWith("SELECT EXISTS(") -> singleLongCursor(0L)
                sql.contains("FROM UsageRecord WHERE aggregate_key=?") -> {
                    assertFalse("Must not run SELECT * on UsageRecord", sql.contains("SELECT *"))
                    val key = bindArgs[0] as String
                    val row = rowsByKey[key]
                    if (row == null) emptyCursor() else scalarMetaCursor(row)
                }
                else -> emptyCursor()
            }
        }

        private fun handleExecSql(sql: String, bindArgs: List<Any?>) {
            execs += SqlCall(sql, bindArgs)
            val normalized = sql.replace(Regex("\\s+"), " ").trim()
            when {
                normalized.startsWith("INSERT INTO UsageRecord") -> {
                    val id = nextId++
                    val row = StoredRow(
                        id = id,
                        timeMillis = (bindArgs[0] as Number).toLong(),
                        data = bindArgs[4] as String,
                        mimeType = bindArgs[5] as String,
                        intercepted = bindArgs[6] as String,
                        eventCount = (bindArgs[7] as Number).toInt(),
                        lastTimeMillis = (bindArgs[8] as Number).toLong(),
                        sampleTimeMillis = (bindArgs[9] as Number).toLong(),
                        sampleKind = (bindArgs[10] as Number).toInt(),
                        detailsTruncated = (bindArgs[11] as Number).toInt(),
                        aggregateKey = bindArgs[13] as String?,
                    )
                    rowsById[id] = row
                    row.aggregateKey?.let { rowsByKey[it] = row }
                }
                normalized.startsWith("UPDATE UsageRecord SET ") -> {
                    val setClause = normalized.substringAfter("UPDATE UsageRecord SET ").substringBefore(" WHERE id=?")
                    val columns = setClause.split(",").map { it.substringBefore("=").trim() }
                    val id = (bindArgs.last() as Number).toLong()
                    val row = rowsById.getValue(id)
                    columns.forEachIndexed { index, column ->
                        val value = bindArgs[index]
                        when (column) {
                            "time_millis" -> row.timeMillis = (value as Number).toLong()
                            "last_time_millis" -> row.lastTimeMillis = (value as Number).toLong()
                            "event_count" -> row.eventCount = (value as Number).toInt()
                            "data" -> row.data = value as String
                            "mime_type" -> row.mimeType = value as String
                            "intercepted" -> row.intercepted = value as String
                            "sample_kind" -> row.sampleKind = (value as Number).toInt()
                            "sample_time_millis" -> row.sampleTimeMillis = (value as Number).toLong()
                            "details_truncated" -> row.detailsTruncated = (value as Number).toInt()
                            else -> fail("Unexpected column in UPDATE: $column")
                        }
                    }
                }
            }
        }

        private fun emptyCursor(): Cursor = cursorFromRows(emptyList())
        private fun singleLongCursor(value: Long): Cursor = cursorFromRows(listOf(listOf(value)))
        private fun scalarMetaCursor(row: StoredRow): Cursor = cursorFromRows(
            listOf(listOf(row.id, row.timeMillis, row.lastTimeMillis, row.eventCount, row.sampleKind)),
        )

        private fun cursorFromRows(rows: List<List<Any?>>): Cursor {
            var pos = -1
            return Proxy.newProxyInstance(
                Cursor::class.java.classLoader,
                arrayOf(Cursor::class.java),
            ) { _, method, rawArgs ->
                val args = rawArgs ?: emptyArray()
                when (method.name) {
                    "moveToFirst" -> {
                        if (rows.isEmpty()) false else { pos = 0; true }
                    }
                    "moveToNext" -> {
                        if (pos + 1 < rows.size) { pos++; true } else false
                    }
                    "getCount" -> rows.size
                    "getLong" -> (rows[pos][args[0] as Int] as Number).toLong()
                    "getInt" -> (rows[pos][args[0] as Int] as Number).toInt()
                    "close" -> null
                    "getColumnIndex", "getColumnIndexOrThrow" ->
                        throw AssertionError("RecordStore.put must not call MediaProviderRecord.convert() / ${method.name}")
                    else -> throw UnsupportedOperationException("Unexpected Cursor call: ${method.name}")
                }
            } as Cursor
        }
    }

    private fun newStore(fake: FakeUsageDb): RecordStore {
        val dbFile = File(tempFolder.root, "records.db")
        val store = RecordStore(fake.db, dbFile)
        fake.resetLog()
        return store
    }

    private fun queryRecord(
        time: Long,
        lastTime: Long = time,
        key: String = "session:0:key",
        eventCount: Int = 1,
        sampleKind: Int = RecordPolicy.SAMPLE_DETAILS,
        data: List<String> = if (sampleKind == RecordPolicy.SAMPLE_NONE) emptyList() else listOf("/sample.jpg"),
        mimeType: List<String> = data.map { "image/jpeg" },
        intercepted: List<Boolean> = data.map { true },
        detailsTruncated: Boolean = false,
    ) = MediaProviderRecord(
        id = 0,
        timeMillis = time,
        packageName = "test.app",
        match = 1,
        operation = OP_QUERY,
        data = data,
        mimeType = mimeType,
        intercepted = intercepted,
        eventCount = eventCount,
        lastTimeMillis = lastTime,
        sampleTimeMillis = time,
        sampleKind = sampleKind,
        detailsTruncated = detailsTruncated,
        filterApplied = true,
        aggregateKey = key,
    )

    @Test
    fun followUpSampleNoneFlushUsesScalarSelectAndOmitsDetailBlobsAndUnchangedTimeMillis() {
        val fake = FakeUsageDb()
        val store = newStore(fake)
        val now = 1_800_000_000_000L

        assertTrue(store.append(listOf(queryRecord(time = now, key = "k1")), now))
        fake.resetLog()

        val followUp = queryRecord(
            time = now + 500,
            lastTime = now + 1_500,
            key = "k1",
            eventCount = 7,
            sampleKind = RecordPolicy.SAMPLE_NONE,
        )
        assertTrue(store.append(listOf(followUp), now + 1_500))

        val select = fake.queries.single().sql
        assertEquals(
            "SELECT id,time_millis,last_time_millis,event_count,sample_kind FROM UsageRecord WHERE aggregate_key=? AND id>(SELECT clear_before_id FROM RecordMaintenance WHERE id=1)",
            select,
        )

        val update = fake.execs.single()
        assertEquals("UPDATE UsageRecord SET last_time_millis=?,event_count=? WHERE id=?", update.sql)
        assertEquals(listOf<Any?>(now + 1_500, 8, 1L), update.args)

        val stored = fake.rowsByKey.getValue("k1")
        assertEquals(now, stored.timeMillis)
        assertEquals(now + 1_500, stored.lastTimeMillis)
        assertEquals(8, stored.eventCount)
        assertEquals(RecordPolicy.SAMPLE_DETAILS, stored.sampleKind)
        assertEquals(ListConverter.listToString(listOf("/sample.jpg")), stored.data)
    }

    @Test
    fun followUpFlushWithEarlierTimeMillisUpdatesTimeMillisWithoutRewritingBlobs() {
        val fake = FakeUsageDb()
        val store = newStore(fake)
        val now = 1_800_000_000_000L

        assertTrue(store.append(listOf(queryRecord(time = now, lastTime = now + 500, key = "k1", eventCount = 2)), now + 500))
        fake.resetLog()

        val earlier = queryRecord(
            time = now - 250,
            lastTime = now + 200,
            key = "k1",
            eventCount = 3,
            sampleKind = RecordPolicy.SAMPLE_NONE,
        )
        assertTrue(store.append(listOf(earlier), now + 500))

        val update = fake.execs.single()
        assertEquals("UPDATE UsageRecord SET time_millis=?,last_time_millis=?,event_count=? WHERE id=?", update.sql)
        assertEquals(listOf<Any?>(now - 250, now + 500, 5, 1L), update.args)
        assertFalse(update.sql.contains("data="))
        assertFalse(update.sql.contains("mime_type="))
        assertFalse(update.sql.contains("intercepted="))
    }

    @Test
    fun lateArrivingSamplePopulatesDetailsWhenExistingSampleKindIsNone() {
        val fake = FakeUsageDb()
        val store = newStore(fake)
        val now = 1_800_000_000_000L

        // Initial row has SAMPLE_NONE (e.g., concurrent counter flushed before first sample).
        assertTrue(
            store.append(
                listOf(queryRecord(time = now, lastTime = now + 200, key = "k2", eventCount = 3, sampleKind = RecordPolicy.SAMPLE_NONE)),
                now + 200,
            ),
        )
        fake.resetLog()

        // Late-arriving sample with later timeMillis: omits time_millis, writes detail columns.
        val lateSameTime = queryRecord(
            time = now + 100,
            lastTime = now + 400,
            key = "k2",
            eventCount = 1,
            sampleKind = RecordPolicy.SAMPLE_DETAILS,
            data = listOf("/late.jpg"),
            detailsTruncated = true,
        )
        assertTrue(store.append(listOf(lateSameTime), now + 400))

        val update = fake.execs.single()
        assertFalse(update.sql.contains("SET time_millis="))
        assertTrue(update.sql.contains("data=?,mime_type=?,intercepted=?"))
        val stored = fake.rowsByKey.getValue("k2")
        assertEquals(now, stored.timeMillis)
        assertEquals(now + 400, stored.lastTimeMillis)
        assertEquals(4, stored.eventCount)
        assertEquals(RecordPolicy.SAMPLE_DETAILS, stored.sampleKind)
        assertEquals(now + 100, stored.sampleTimeMillis)
        assertEquals(1, stored.detailsTruncated)
        assertEquals(ListConverter.listToString(listOf("/late.jpg")), stored.data)
        assertEquals(ListConverter.listToString(listOf("image/jpeg")), stored.mimeType)
        assertEquals(ListConverter.booleanListToString(listOf(true)), stored.intercepted)

        // Late-arriving sample with earlier timeMillis also updates time_millis.
        assertTrue(
            store.append(
                listOf(queryRecord(time = now + 500, lastTime = now + 600, key = "k3", eventCount = 2, sampleKind = RecordPolicy.SAMPLE_NONE)),
                now + 600,
            ),
        )
        fake.resetLog()

        val lateEarlier = queryRecord(
            time = now + 100,
            lastTime = now + 100,
            key = "k3",
            eventCount = 1,
            sampleKind = RecordPolicy.SAMPLE_DETAILS,
            data = listOf("/earlier.jpg"),
        )
        assertTrue(store.append(listOf(lateEarlier), now + 600))

        val earlierUpdate = fake.execs.single()
        assertTrue(earlierUpdate.sql.contains("SET time_millis=?,last_time_millis=?,event_count=?,data=?"))
        val storedEarlier = fake.rowsByKey.getValue("k3")
        assertEquals(now + 100, storedEarlier.timeMillis)
        assertEquals(now + 600, storedEarlier.lastTimeMillis)
        assertEquals(3, storedEarlier.eventCount)
        assertEquals(RecordPolicy.SAMPLE_DETAILS, storedEarlier.sampleKind)
        assertEquals(ListConverter.listToString(listOf("/earlier.jpg")), storedEarlier.data)
    }

    @Test
    fun existingSampleIsNotOverwrittenAndEventCountSaturatesAtIntMaxValue() {
        val fake = FakeUsageDb()
        val store = newStore(fake)
        val now = 1_800_000_000_000L

        assertTrue(
            store.append(
                listOf(
                    queryRecord(
                        time = now,
                        key = "k4",
                        eventCount = Int.MAX_VALUE - 2,
                        sampleKind = RecordPolicy.SAMPLE_DETAILS,
                        data = listOf("/first.jpg"),
                    ),
                ),
                now,
            ),
        )
        fake.resetLog()

        assertTrue(
            store.append(
                listOf(
                    queryRecord(
                        time = now + 100,
                        key = "k4",
                        eventCount = 10,
                        sampleKind = RecordPolicy.SAMPLE_DETAILS,
                        data = listOf("/second.jpg"),
                    ),
                ),
                now + 100,
            ),
        )

        val update = fake.execs.single()
        assertEquals("UPDATE UsageRecord SET last_time_millis=?,event_count=? WHERE id=?", update.sql)
        val stored = fake.rowsByKey.getValue("k4")
        assertEquals(Int.MAX_VALUE, stored.eventCount)
        assertEquals(ListConverter.listToString(listOf("/first.jpg")), stored.data)
    }
}
