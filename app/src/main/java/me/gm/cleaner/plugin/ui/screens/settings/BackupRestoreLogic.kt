package me.gm.cleaner.plugin.ui.screens.settings

import me.gm.cleaner.plugin.model.Templates

sealed interface BackupResult {
    data class Success(val json: String) : BackupResult
    data object Disconnected : BackupResult
    data object Empty : BackupResult
}

sealed interface RestoreResult {
    data object Success : RestoreResult
    data object Disconnected : RestoreResult
    data object InvalidData : RestoreResult
    data object WriteFailed : RestoreResult
}

internal fun evaluateBackup(
    isConnected: Boolean,
    readTemplates: () -> String?,
): BackupResult {
    if (!isConnected) {
        return BackupResult.Disconnected
    }
    val freshJson = readTemplates() ?: return BackupResult.Disconnected
    val hasValidRules = freshJson.isNotEmpty() &&
        runCatching { Templates(freshJson).values.isNotEmpty() }.getOrDefault(false)
    return if (hasValidRules) {
        BackupResult.Success(freshJson)
    } else {
        BackupResult.Empty
    }
}

internal fun evaluateRestore(
    isConnected: Boolean,
    clipboardText: String?,
    writeTemplates: (String) -> Result<Unit>,
): RestoreResult {
    if (!isConnected) {
        return RestoreResult.Disconnected
    }
    if (clipboardText.isNullOrEmpty() || runCatching { Templates(clipboardText) }.isFailure) {
        return RestoreResult.InvalidData
    }
    val result = writeTemplates(clipboardText)
    return if (result.isSuccess) {
        RestoreResult.Success
    } else {
        RestoreResult.WriteFailed
    }
}
