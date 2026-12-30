package me.gm.cleaner.plugin.ui.screens.createtemplate

import me.gm.cleaner.plugin.util.collatorComparator

internal interface PickableAppItem {
    val packageName: String
    val label: String
    val isSystemApp: Boolean
}

internal object TargetAppPickerFilter {
    fun <T : PickableAppItem> sortByInitialSelection(
        apps: List<T>,
        initialSelection: Set<String>,
    ): List<T> = apps.sortedWith(
        compareByDescending<T> { it.packageName in initialSelection }
            .then(collatorComparator { it.label })
    )

    fun <T : PickableAppItem> filter(
        sortedApps: List<T>,
        searchQuery: String,
        hideSystemApps: Boolean,
        initialSelection: Set<String>,
    ): List<T> {
        val query = searchQuery.trim()
        return sortedApps.filter { app ->
            val keepBySystem = !hideSystemApps || !app.isSystemApp || app.packageName in initialSelection
            val keepByQuery = query.isEmpty() ||
                app.label.contains(query, ignoreCase = true) ||
                app.packageName.contains(query, ignoreCase = true)
            keepBySystem && keepByQuery
        }
    }
}
