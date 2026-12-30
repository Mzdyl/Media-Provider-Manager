package me.gm.cleaner.plugin.ui.screens.templates

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.automirrored.filled.Rule
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.R
import me.gm.cleaner.plugin.model.Template
import me.gm.cleaner.plugin.ui.components.EmptyStateCard
import me.gm.cleaner.plugin.ui.components.SectionHeader
import me.gm.cleaner.plugin.ui.components.TemplateSummaryCard
import me.gm.cleaner.plugin.ui.components.TopLevelTopBar
import me.gm.cleaner.plugin.ui.module.BinderViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TemplatesScreen(
    templates: List<Template> = emptyList(),
    binderViewModel: BinderViewModel,
    onOpenDrawer: () -> Unit,
    onCreateTemplate: () -> Unit,
    onDeleteTemplate: suspend (Template) -> Result<Unit>,
    onEditTemplate: (Template) -> Unit,
    onDuplicateTemplate: (Template) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var templatePendingDelete by remember { mutableStateOf<Template?>(null) }
    var isCleaning by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val cleanFailedMessage = stringResource(R.string.clean_uninstalled_apps_failed)
    val cleanedMessage = stringResource(R.string.uninstalled_apps_cleaned)
    val deleteFailedMessage = stringResource(R.string.template_delete_failed)
    var isSearching by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val filteredTemplates = remember(templates, isSearching, searchQuery) {
        if (isSearching) filterTemplates(templates, searchQuery) else templates
    }

    val hasAssignedApps = remember(templates) {
        templates.any { !it.applyToApp.isNullOrEmpty() }
    }
    val installedPackageNames by produceState<Set<String>?>(
        initialValue = null,
        key1 = hasAssignedApps,
        key2 = binderViewModel,
    ) {
        value = if (!hasAssignedApps) {
            null
        } else {
            withContext(Dispatchers.IO) {
                if (!binderViewModel.pingBinder()) {
                    null
                } else {
                    binderViewModel.getInstalledPackages(0)
                        .map { it.packageName }
                        .toSet()
                        .takeIf { it.isNotEmpty() }
                }
            }
        }
    }

    val uninstalledPackages = remember(templates, installedPackageNames) {
        val installed = installedPackageNames ?: return@remember emptySet<String>()
        templates.asSequence()
            .flatMap { it.applyToApp.orEmpty().asSequence() }
            .filter { it !in installed }
            .toSet()
    }

    Scaffold(
        topBar = {
            Column {
                TopLevelTopBar(
                    title = stringResource(R.string.template_management_title),
                    onOpenDrawer = onOpenDrawer,
                    actions = {
                        if (templates.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    val nextValue = !isSearching
                                    isSearching = nextValue
                                    if (!nextValue) {
                                        searchQuery = ""
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = stringResource(R.string.search),
                                )
                            }
                        }
                    },
                )
                AnimatedVisibility(
                    visible = isSearching && templates.isNotEmpty(),
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Surface {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            placeholder = { Text(stringResource(R.string.search)) },
                            singleLine = true,
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onCreateTemplate,
                containerColor = MaterialTheme.colorScheme.primary,
            ) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.create_template_title))
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { paddingValues ->
        if (templates.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(16.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                EmptyStateCard(
                    title = stringResource(R.string.no_templates),
                    subtitle = stringResource(R.string.create_template_title),
                    icon = Icons.AutoMirrored.Filled.Rule,
                )
            }
        } else if (filteredTemplates.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(16.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                EmptyStateCard(
                    title = stringResource(R.string.no_templates_found),
                    subtitle = stringResource(R.string.empty_search_hint),
                    icon = Icons.AutoMirrored.Filled.Rule,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            SectionHeader(
                                title = stringResource(R.string.template_management_title),
                                supporting = stringResource(R.string.template_count, filteredTemplates.size),
                            )
                            if (uninstalledPackages.isNotEmpty()) {
                                AssistChip(
                                    enabled = !isCleaning,
                                    onClick = {
                                        if (isCleaning) return@AssistChip
                                        isCleaning = true
                                        val orphans = uninstalledPackages
                                        scope.launch {
                                            val result = withContext(Dispatchers.IO) {
                                                binderViewModel.updateTemplatesResult { current ->
                                                    current.map { template ->
                                                        val filtered = template.applyToApp
                                                            ?.filterNot { it in orphans }
                                                        template.copy(
                                                            applyToApp = filtered?.ifEmpty { null },
                                                        )
                                                    }
                                                }
                                            }
                                            isCleaning = false
                                            snackbarHostState.currentSnackbarData?.dismiss()
                                            snackbarHostState.showSnackbar(
                                                if (result.isSuccess) cleanedMessage else cleanFailedMessage,
                                            )
                                        }
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.ClearAll,
                                            contentDescription = null,
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = stringResource(
                                                R.string.clean_uninstalled_apps,
                                                uninstalledPackages.size,
                                            ),
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                items(filteredTemplates, key = { it.templateName }) { template ->
                    TemplateSummaryCard(
                        template = template,
                        subtitle = stringResource(
                            R.string.applied_app_count,
                            template.applyToApp.orEmpty().size,
                        ),
                        showDetails = true,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                        onClick = { onEditTemplate(template) },
                        trailingContent = {
                            IconButton(onClick = { onDuplicateTemplate(template) }) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = stringResource(R.string.duplicate_template),
                                )
                            }
                            IconButton(onClick = { templatePendingDelete = template }) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.delete),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
            }
        }
    }

    templatePendingDelete?.let { template ->
        val appliedAppCount = template.applyToApp.orEmpty().size
        AlertDialog(
            onDismissRequest = { templatePendingDelete = null },
            title = { Text(stringResource(R.string.delete_template_title)) },
            text = {
                Text(
                    if (appliedAppCount > 0) {
                        stringResource(
                            R.string.delete_template_message_with_apps,
                            template.templateName,
                            appliedAppCount,
                        )
                    } else {
                        stringResource(R.string.delete_template_message, template.templateName)
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = template
                    templatePendingDelete = null
                    scope.launch {
                        val result = onDeleteTemplate(target)
                        if (result.isFailure) {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(deleteFailedMessage)
                        }
                    }
                }) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { templatePendingDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

internal fun filterTemplates(
    templates: List<Template>,
    query: String,
): List<Template> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return templates
    return templates.filter { template ->
        template.templateName.contains(trimmed, ignoreCase = true) ||
            template.filterPath.orEmpty().any { it.contains(trimmed, ignoreCase = true) } ||
            template.applyToApp.orEmpty().any { it.contains(trimmed, ignoreCase = true) }
    }
}

internal fun buildDuplicateTemplateName(
    baseName: String,
    existingNames: Set<String>,
    copyFormat: (String) -> String,
    numberedCopyFormat: (String, Int) -> String,
): String {
    val firstCandidate = copyFormat(baseName)
    if (firstCandidate !in existingNames) return firstCandidate
    var suffix = 2
    while (true) {
        val candidate = numberedCopyFormat(baseName, suffix)
        if (candidate !in existingNames) return candidate
        suffix++
    }
}
