package me.gm.cleaner.plugin.ui.module.appmanagement

import me.gm.cleaner.plugin.dao.RootPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class AppListFilterSortTest {

    private data class FakeApp(
        val label: String,
        val packageName: String,
        val isSystemApp: Boolean = false,
        val lastUpdateTime: Long = 0L,
        val ruleCount: Int = 0,
    )

    private val apps = listOf(
        FakeApp("Camera", "com.android.camera", isSystemApp = true, lastUpdateTime = 100L, ruleCount = 2),
        FakeApp("Beta", "com.example.beta", isSystemApp = false, lastUpdateTime = 300L, ruleCount = 0),
        FakeApp("Alpha", "com.example.alpha", isSystemApp = false, lastUpdateTime = 200L, ruleCount = 1),
        FakeApp("Delta", "com.example.delta", isSystemApp = false, lastUpdateTime = 400L, ruleCount = 3),
        FakeApp("Gamma", "com.example.gamma", isSystemApp = false, lastUpdateTime = 150L, ruleCount = 1),
    )

    private fun runTransform(filters: AppListFilterState): List<String> = filterAndSortApps(
        list = apps,
        filters = filters,
        label = { it.label },
        packageName = { it.packageName },
        isSystemApp = { it.isSystemApp },
        lastUpdateTime = { it.lastUpdateTime },
        ruleCount = { it.ruleCount },
    ).map { it.label }

    @Test
    fun sortByAppNamePreservesAlphabeticalOrderEvenWithRuleCounts() {
        val result = runTransform(
            AppListFilterState(
                isSearching = false,
                queryText = "",
                isHideSystemApp = true,
                isConfiguredOnly = false,
                sortBy = RootPreferences.SORT_BY_APP_NAME,
            )
        )
        assertEquals(listOf("Alpha", "Beta", "Delta", "Gamma"), result)
    }

    @Test
    fun sortByUpdateTimeOrdersDescendingByLastUpdateTime() {
        val result = runTransform(
            AppListFilterState(
                isSearching = false,
                queryText = "",
                isHideSystemApp = true,
                isConfiguredOnly = false,
                sortBy = RootPreferences.SORT_BY_UPDATE_TIME,
            )
        )
        assertEquals(listOf("Delta", "Beta", "Alpha", "Gamma"), result)
    }

    @Test
    fun sortByRuleCountOrdersDescendingWithAlphabeticalTieBreaker() {
        val result = runTransform(
            AppListFilterState(
                isSearching = false,
                queryText = "",
                isHideSystemApp = true,
                isConfiguredOnly = false,
                sortBy = RootPreferences.SORT_BY_RULE_COUNT,
            )
        )
        assertEquals(listOf("Delta", "Alpha", "Gamma", "Beta"), result)
    }

    @Test
    fun configuredOnlyFiltersOutAppsWithZeroRulesUnderAnySortOrder() {
        val result = runTransform(
            AppListFilterState(
                isSearching = false,
                queryText = "",
                isHideSystemApp = false,
                isConfiguredOnly = true,
                sortBy = RootPreferences.SORT_BY_APP_NAME,
            )
        )
        assertEquals(listOf("Alpha", "Camera", "Delta", "Gamma"), result)
    }
}
