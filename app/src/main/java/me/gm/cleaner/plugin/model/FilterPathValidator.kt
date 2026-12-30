package me.gm.cleaner.plugin.model

import me.gm.cleaner.plugin.xposed.util.FileUtils

enum class ManualPathValidation {
    EMPTY,
    NOT_ABSOLUTE,
    ROOT_NOT_ALLOWED,
    VALID,
}

object FilterPathValidator {
    fun validateManualPath(path: String): ManualPathValidation = when {
        path.isEmpty() -> ManualPathValidation.EMPTY
        !path.startsWith("/") -> ManualPathValidation.NOT_ABSOLUTE
        FileUtils.normalizePath(path) == "/" -> ManualPathValidation.ROOT_NOT_ALLOWED
        else -> ManualPathValidation.VALID
    }
}
