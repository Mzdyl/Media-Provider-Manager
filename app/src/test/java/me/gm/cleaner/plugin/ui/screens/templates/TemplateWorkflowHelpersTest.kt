package me.gm.cleaner.plugin.ui.screens.templates

import me.gm.cleaner.plugin.model.Template
import me.gm.cleaner.plugin.ui.screens.createtemplate.TargetAppSelection
import org.junit.Assert.assertEquals
import org.junit.Test

class TemplateWorkflowHelpersTest {

    @Test
    fun filterTemplatesMatchesNamePathAndPackageCaseInsensitively() {
        val templates = listOf(
            Template(
                templateName = "Hide Camera",
                hookOperation = listOf("query"),
                applyToApp = listOf("com.social.app"),
                permittedMediaTypes = null,
                filterPath = listOf("/storage/emulated/0/DCIM/Camera"),
            ),
            Template(
                templateName = "Block Downloads",
                hookOperation = listOf("insert"),
                applyToApp = listOf("com.browser.app"),
                permittedMediaTypes = null,
                filterPath = listOf("/storage/emulated/0/Download"),
            ),
        )

        assertEquals(templates, filterTemplates(templates, "   "))
        assertEquals(listOf(templates[0]), filterTemplates(templates, "camera"))
        assertEquals(listOf(templates[1]), filterTemplates(templates, "DOWNLOAD"))
        assertEquals(listOf(templates[0]), filterTemplates(templates, "com.social"))
        assertEquals(emptyList<Template>(), filterTemplates(templates, "nonexistent"))
    }

    @Test
    fun buildDuplicateTemplateNameGeneratesUniqueNonConflictingCopyName() {
        val copyFormat: (String) -> String = { "$it (Copy)" }
        val numberedFormat: (String, Int) -> String = { name, n -> "$name (Copy $n)" }

        assertEquals(
            "Photos (Copy)",
            buildDuplicateTemplateName(
                baseName = "Photos",
                existingNames = setOf("Photos"),
                copyFormat = copyFormat,
                numberedCopyFormat = numberedFormat,
            ),
        )
        assertEquals(
            "Photos (Copy 2)",
            buildDuplicateTemplateName(
                baseName = "Photos",
                existingNames = setOf("Photos", "Photos (Copy)"),
                copyFormat = copyFormat,
                numberedCopyFormat = numberedFormat,
            ),
        )
        assertEquals(
            "Photos (Copy 3)",
            buildDuplicateTemplateName(
                baseName = "Photos",
                existingNames = setOf("Photos", "Photos (Copy)", "Photos (Copy 2)"),
                copyFormat = copyFormat,
                numberedCopyFormat = numberedFormat,
            ),
        )
    }

    @Test
    fun targetAppSelectionBulkOperationsRespectVisibleScope() {
        val current = setOf("com.hidden.selected", "com.visible.one")
        val visible = setOf("com.visible.one", "com.visible.two", "com.visible.three")

        assertEquals(
            setOf("com.hidden.selected", "com.visible.one", "com.visible.two", "com.visible.three"),
            TargetAppSelection.selectAllVisible(current, visible),
        )
        assertEquals(
            setOf("com.hidden.selected"),
            TargetAppSelection.clearVisible(current, visible),
        )
        assertEquals(
            setOf("com.hidden.selected", "com.visible.two", "com.visible.three"),
            TargetAppSelection.invertVisible(current, visible),
        )
    }
}
