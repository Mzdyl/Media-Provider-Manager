package me.gm.cleaner.plugin.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class BackupRestoreLogicTest {

    private val validTemplatesJson =
        """[{"template_name":"Photos","hook_operation":["query"],"apply_to_app":["com.example.app"]}]"""

    @Test
    fun backupReturnsDisconnectedWhenNotConnectedAndDoesNotReadTemplates() {
        var readCalled = false
        val result = evaluateBackup(
            isConnected = false,
            readTemplates = {
                readCalled = true
                validTemplatesJson
            },
        )
        assertEquals(BackupResult.Disconnected, result)
        assertFalse(readCalled)
    }

    @Test
    fun backupReturnsDisconnectedWhenReadFailsWithNull() {
        val result = evaluateBackup(
            isConnected = true,
            readTemplates = { null },
        )
        assertEquals(BackupResult.Disconnected, result)
    }

    @Test
    fun backupReturnsEmptyWhenConnectedButNoRulesExist() {
        assertEquals(
            BackupResult.Empty,
            evaluateBackup(isConnected = true, readTemplates = { "" }),
        )
        assertEquals(
            BackupResult.Empty,
            evaluateBackup(isConnected = true, readTemplates = { "[]" }),
        )
    }

    @Test
    fun backupReturnsSuccessWhenConnectedAndRulesExist() {
        val result = evaluateBackup(
            isConnected = true,
            readTemplates = { validTemplatesJson },
        )
        assertEquals(BackupResult.Success(validTemplatesJson), result)
    }

    @Test
    fun restoreReturnsDisconnectedBeforeValidatingClipboardData() {
        var writeCalled = false
        val result = evaluateRestore(
            isConnected = false,
            clipboardText = "not valid json",
            writeTemplates = {
                writeCalled = true
                Result.success(Unit)
            },
        )
        assertEquals(RestoreResult.Disconnected, result)
        assertFalse(writeCalled)
    }

    @Test
    fun restoreReturnsInvalidDataForEmptyOrMalformedClipboardWhenConnected() {
        var writeCalled = false
        assertEquals(
            RestoreResult.InvalidData,
            evaluateRestore(
                isConnected = true,
                clipboardText = null,
                writeTemplates = {
                    writeCalled = true
                    Result.success(Unit)
                },
            ),
        )
        assertEquals(
            RestoreResult.InvalidData,
            evaluateRestore(
                isConnected = true,
                clipboardText = "{not-a-template-list",
                writeTemplates = {
                    writeCalled = true
                    Result.success(Unit)
                },
            ),
        )
        assertFalse(writeCalled)
    }

    @Test
    fun restoreReturnsWriteFailedNotInvalidDataWhenWriteFailsOnValidJson() {
        val result = evaluateRestore(
            isConnected = true,
            clipboardText = validTemplatesJson,
            writeTemplates = { Result.failure(IllegalStateException("Binder write failed")) },
        )
        assertEquals(RestoreResult.WriteFailed, result)
    }

    @Test
    fun restoreReturnsSuccessWhenValidJsonWritesSuccessfully() {
        val result = evaluateRestore(
            isConnected = true,
            clipboardText = validTemplatesJson,
            writeTemplates = { Result.success(Unit) },
        )
        assertEquals(RestoreResult.Success, result)
    }
}
