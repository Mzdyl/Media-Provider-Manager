package me.gm.cleaner.plugin.model

import org.junit.Assert.assertEquals
import org.junit.Test

class FilterPathValidatorTest {

    @Test
    fun emptyPathReturnsEmpty() {
        assertEquals(ManualPathValidation.EMPTY, FilterPathValidator.validateManualPath(""))
    }

    @Test
    fun relativePathReturnsNotAbsolute() {
        assertEquals(ManualPathValidation.NOT_ABSOLUTE, FilterPathValidator.validateManualPath("Pictures"))
        assertEquals(ManualPathValidation.NOT_ABSOLUTE, FilterPathValidator.validateManualPath("storage/emulated/0"))
        assertEquals(ManualPathValidation.NOT_ABSOLUTE, FilterPathValidator.validateManualPath("./DCIM"))
    }

    @Test
    fun rootAndNormalizedRootPathsReturnRootNotAllowed() {
        val rootVariants = listOf(
            "/",
            "//",
            "///",
            "/.",
            "/./",
            "/a/..",
            "/a/b/../..",
            "/a/./b/../..",
        )
        rootVariants.forEach { variant ->
            assertEquals(
                "Expected ROOT_NOT_ALLOWED for '$variant'",
                ManualPathValidation.ROOT_NOT_ALLOWED,
                FilterPathValidator.validateManualPath(variant),
            )
        }
    }

    @Test
    fun validAbsoluteNonRootPathsReturnValid() {
        val validPaths = listOf(
            "/DCIM",
            "/storage/emulated/0/Pictures",
            "/storage/emulated/0/Pictures/",
            "/a/b/../c",
            "/storage/emulated/0/My Folder",
        )
        validPaths.forEach { path ->
            assertEquals(
                "Expected VALID for '$path'",
                ManualPathValidation.VALID,
                FilterPathValidator.validateManualPath(path),
            )
        }
    }
}
