package me.gm.cleaner.plugin.ui.screens.createtemplate

import org.junit.Assert.assertEquals
import org.junit.Test

class TargetAppPickerFilterTest {

    private data class FakePickableApp(
        override val packageName: String,
        override val label: String,
        override val isSystemApp: Boolean = false,
    ) : PickableAppItem

    @Test
    fun sortByInitialSelectionOrdersSelectedFirstAndPreservesOrderAcrossDraftToggles() {
        val apps = listOf(
            FakePickableApp("com.example.charlie", "Charlie"),
            FakePickableApp("com.example.alpha", "Alpha"),
            FakePickableApp("com.example.delta", "Delta"),
            FakePickableApp("com.example.bravo", "Bravo"),
        )
        val initialSelection = setOf("com.example.delta", "com.example.bravo")

        val sorted = TargetAppPickerFilter.sortByInitialSelection(apps, initialSelection)
        val beforeToggle = TargetAppPickerFilter.filter(
            sortedApps = sorted,
            searchQuery = "",
            hideSystemApps = true,
            initialSelection = initialSelection,
        )

        // Simulating toggling draftSelection does not change filter inputs or row order.
        val afterToggle = TargetAppPickerFilter.filter(
            sortedApps = sorted,
            searchQuery = "",
            hideSystemApps = true,
            initialSelection = initialSelection,
        )

        val expectedOrder = listOf(
            "com.example.bravo",
            "com.example.delta",
            "com.example.alpha",
            "com.example.charlie",
        )
        assertEquals(expectedOrder, beforeToggle.map { it.packageName })
        assertEquals(expectedOrder, afterToggle.map { it.packageName })
    }

    @Test
    fun searchFiltersByLabelOrPackageNameCaseInsensitively() {
        val apps = TargetAppPickerFilter.sortByInitialSelection(
            listOf(
                FakePickableApp("com.example.gallery", "Photos"),
                FakePickableApp("com.example.music", "Audio Player"),
                FakePickableApp("org.sample.notes", "Notes"),
            ),
            initialSelection = emptySet(),
        )

        val byLabel = TargetAppPickerFilter.filter(
            sortedApps = apps,
            searchQuery = "  audio ",
            hideSystemApps = false,
            initialSelection = emptySet(),
        )
        assertEquals(listOf("com.example.music"), byLabel.map { it.packageName })

        val byPackage = TargetAppPickerFilter.filter(
            sortedApps = apps,
            searchQuery = "GALLERY",
            hideSystemApps = false,
            initialSelection = emptySet(),
        )
        assertEquals(listOf("com.example.gallery"), byPackage.map { it.packageName })
    }

    @Test
    fun hideSystemAppsRetainsInitiallySelectedSystemApps() {
        val initialSelection = setOf("com.android.camera")
        val apps = TargetAppPickerFilter.sortByInitialSelection(
            listOf(
                FakePickableApp("com.android.camera", "Camera", isSystemApp = true),
                FakePickableApp("com.android.settings", "Settings", isSystemApp = true),
                FakePickableApp("com.example.userapp", "User App", isSystemApp = false),
            ),
            initialSelection = initialSelection,
        )

        val hidden = TargetAppPickerFilter.filter(
            sortedApps = apps,
            searchQuery = "",
            hideSystemApps = true,
            initialSelection = initialSelection,
        )
        assertEquals(
            listOf("com.android.camera", "com.example.userapp"),
            hidden.map { it.packageName },
        )

        val shown = TargetAppPickerFilter.filter(
            sortedApps = apps,
            searchQuery = "",
            hideSystemApps = false,
            initialSelection = initialSelection,
        )
        assertEquals(
            listOf("com.android.camera", "com.android.settings", "com.example.userapp"),
            shown.map { it.packageName },
        )
    }
}
