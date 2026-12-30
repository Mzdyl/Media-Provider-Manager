/*
 * Copyright 2021 Green Mushroom
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package me.gm.cleaner.plugin.ui.screens.createtemplate

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.provider.MediaStore.Files.FileColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.R
import me.gm.cleaner.plugin.model.FilterPathDisplay
import me.gm.cleaner.plugin.model.FilterPathValidator
import me.gm.cleaner.plugin.model.ManualPathValidation
import me.gm.cleaner.plugin.model.Template
import me.gm.cleaner.plugin.model.TemplateEditor
import me.gm.cleaner.plugin.ui.components.AppIcon
import me.gm.cleaner.plugin.ui.components.PreferenceGroup
import me.gm.cleaner.plugin.ui.components.SecondaryTopBar
import me.gm.cleaner.plugin.ui.components.SectionHeader
import me.gm.cleaner.plugin.ui.module.BinderViewModel
import me.gm.cleaner.plugin.ui.screens.templating.hookOperationLabel
import me.gm.cleaner.plugin.ui.screens.templating.mediaTypeLabel

private const val MEDIA_TYPE_PLAYLIST = 4

@SuppressLint("InlinedApi")
private val SUPPORTED_MEDIA_TYPES = listOf(
    MEDIA_TYPE_PLAYLIST,
    FileColumns.MEDIA_TYPE_SUBTITLE,
    FileColumns.MEDIA_TYPE_AUDIO,
    FileColumns.MEDIA_TYPE_VIDEO,
    FileColumns.MEDIA_TYPE_IMAGE,
    FileColumns.MEDIA_TYPE_DOCUMENT,
    FileColumns.MEDIA_TYPE_NONE,
)

private data class PickableApp(
    override val packageName: String,
    override val label: String,
    val packageInfo: PackageInfo?,
    override val isSystemApp: Boolean,
) : PickableAppItem

private sealed interface TargetAppPickerState {
    data object Loading : TargetAppPickerState
    data class Loaded(
        val apps: List<PickableApp>,
        val isBinderOffline: Boolean,
    ) : TargetAppPickerState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateTemplateScreen(
    originalTemplateName: String?,
    templateName: String?,
    hookOperation: List<String>?,
    packageNames: List<String>?,
    permittedMediaTypes: List<String>?,
    filterPaths: List<String>?,
    onNavigateBack: () -> Unit,
    binderViewModel: BinderViewModel,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val isEditing = originalTemplateName != null
    val initialOperations = hookOperation ?: listOf("query", "insert")
    val initialPackageNames = packageNames?.distinct().orEmpty()
    val initialMediaTypes = permittedMediaTypes?.mapNotNull { it.toIntOrNull() }.orEmpty()
    val initialPaths = filterPaths?.distinct().orEmpty()
    var name by rememberSaveable { mutableStateOf(templateName.orEmpty()) }
    var selectedOperations by rememberSaveable { mutableStateOf(initialOperations) }
    var selectedPackageNames by rememberSaveable { mutableStateOf(initialPackageNames) }
    var selectedMediaTypes by rememberSaveable { mutableStateOf(initialMediaTypes) }
    var selectedFilterPaths by rememberSaveable { mutableStateOf(initialPaths) }
    var isSaving by remember { mutableStateOf(false) }
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    var showAppPickerDialog by rememberSaveable { mutableStateOf(false) }
    var pathEditorOpen by rememberSaveable { mutableStateOf(false) }
    var editingPath by rememberSaveable { mutableStateOf<String?>(null) }
    var pathInput by rememberSaveable { mutableStateOf("") }
    var errorResource by remember { mutableStateOf<Int?>(null) }
    val errorMessage = errorResource?.let { stringResource(it) }
    val pickerFailureMessage = stringResource(R.string.path_picker_failed)
    LaunchedEffect(errorMessage) {
        errorMessage?.let { snackbarHostState.showSnackbar(it) }
    }
    val appsChanged = selectedPackageNames.toSet() != initialPackageNames.toSet()
    val hasChanges = name != templateName.orEmpty() ||
        selectedOperations.toSet() != initialOperations.toSet() ||
        appsChanged ||
        selectedMediaTypes.toSet() != initialMediaTypes.toSet() ||
        selectedFilterPaths != initialPaths
    val requestBack: () -> Unit = {
        if (!isSaving) {
            if (hasChanges) showDiscardDialog = true else onNavigateBack()
        }
    }
    BackHandler { requestBack() }

    val hookOperations = listOf("query", "insert")
    val openDocumentTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val path = runCatching { treeUriToFile(uri, context)?.path }.getOrNull()
        if (path == null) {
            scope.launch { snackbarHostState.showSnackbar(pickerFailureMessage) }
            return@rememberLauncherForActivityResult
        }
        selectedFilterPaths = (selectedFilterPaths + path).distinct().sorted()
    }

    fun saveTemplate() {
        if (isSaving) return
        if (name.isBlank() || selectedOperations.isEmpty()) {
            errorResource = R.string.template_save_validation
            return
        }
        val normalizedApps = selectedPackageNames.ifEmpty { null }
        val draft = Template(
            templateName = name.trim(),
            hookOperation = selectedOperations,
            applyToApp = normalizedApps,
            permittedMediaTypes = selectedMediaTypes.ifEmpty { null },
            filterPath = selectedFilterPaths.ifEmpty { null },
        )
        isSaving = true
        errorResource = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    binderViewModel.updateTemplates { existing ->
                        val saved = TemplateEditor.save(existing, originalTemplateName, draft)
                        if (originalTemplateName != null && appsChanged) {
                            val targetName = draft.templateName
                            saved.map { template ->
                                if (template.templateName == targetName) {
                                    template.copy(applyToApp = normalizedApps)
                                } else {
                                    template
                                }
                            }
                        } else {
                            saved
                        }
                    }
                }
                onNavigateBack()
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: TemplateEditor.NameConflict) {
                errorResource = R.string.template_name_exists
            } catch (_: TemplateEditor.MissingTemplate) {
                errorResource = R.string.template_missing
            } catch (_: Exception) {
                errorResource = R.string.template_save_failed
            } finally {
                isSaving = false
            }
        }
    }

    Scaffold(
        topBar = {
            SecondaryTopBar(
                title = if (isEditing) {
                    stringResource(R.string.edit_template_title)
                } else {
                    stringResource(R.string.create_template_title)
                },
                onNavigateBack = requestBack,
                actions = {
                    TextButton(onClick = { saveTemplate() }, enabled = !isSaving) {
                        Text(stringResource(if (isSaving) R.string.saving else R.string.save))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            errorResource?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            Text(
                stringResource(R.string.template_scope_hint, selectedPackageNames.size),
                style = MaterialTheme.typography.bodySmall,
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionHeader(title = stringResource(R.string.template_name_title))
                PreferenceGroup(contentPadding = PaddingValues(16.dp)) {
                    OutlinedTextField(
                        enabled = !isSaving,
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.template_name_title)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionHeader(title = stringResource(R.string.apply_to_app_title))
                PreferenceGroup {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isSaving) { showAppPickerDialog = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Apps,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 12.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.select_apps),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = stringResource(R.string.apps_selected_count, selectedPackageNames.size),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionHeader(title = stringResource(R.string.hook_operation_title))
                PreferenceGroup {
                    hookOperations.forEachIndexed { index, operation ->
                        TemplateToggleRow(
                            enabled = !isSaving,
                            checked = operation in selectedOperations,
                            label = hookOperationLabel(context, operation),
                            onClick = {
                                selectedOperations = if (operation in selectedOperations) {
                                    selectedOperations - operation
                                } else {
                                    selectedOperations + operation
                                }
                            },
                        )
                        if (index != hookOperations.lastIndex) {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionHeader(
                    title = stringResource(R.string.filter_path_title),
                    supporting = stringResource(R.string.filter_paths_hint),
                )
                PreferenceGroup {
                    PathPickerRow(
                        title = stringResource(R.string.add_path),
                        icon = Icons.Default.Folder,
                        enabled = !isSaving,
                        onClick = { openDocumentTreeLauncher.launch(null) },
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    PathPickerRow(
                        title = stringResource(R.string.enter_path),
                        icon = Icons.Default.Edit,
                        enabled = !isSaving,
                        onClick = {
                            editingPath = null
                            pathInput = ""
                            pathEditorOpen = true
                        },
                    )
                    if (selectedFilterPaths.isNotEmpty()) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    }
                    selectedFilterPaths.forEachIndexed { index, path ->
                        FilterPathRow(
                            enabled = !isSaving,
                            path = path,
                            onEdit = {
                                editingPath = path
                                pathInput = path
                                pathEditorOpen = true
                            },
                            onRemove = {
                                selectedFilterPaths = selectedFilterPaths.filterNot { it == path }
                            },
                        )
                        if (index != selectedFilterPaths.lastIndex) {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionHeader(
                    title = stringResource(R.string.permitted_media_types_title),
                    supporting = stringResource(R.string.media_types_hint),
                )
                PreferenceGroup {
                    SUPPORTED_MEDIA_TYPES.forEachIndexed { index, value ->
                        TemplateToggleRow(
                            enabled = !isSaving,
                            checked = value in selectedMediaTypes,
                            label = mediaTypeLabel(context, value),
                            onClick = {
                                selectedMediaTypes = if (value in selectedMediaTypes) {
                                    selectedMediaTypes - value
                                } else {
                                    selectedMediaTypes + value
                                }
                            },
                        )
                        if (index != SUPPORTED_MEDIA_TYPES.lastIndex) {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
            }
        }
    }

    if (showAppPickerDialog) {
        TargetAppPickerDialog(
            binderViewModel = binderViewModel,
            initialSelection = selectedPackageNames.toSet(),
            onDismiss = { showAppPickerDialog = false },
            onConfirm = { updated ->
                selectedPackageNames = updated.sorted()
                showAppPickerDialog = false
            },
        )
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(stringResource(R.string.unsaved_changes)) },
            text = { Text(stringResource(R.string.quit_without_save)) },
            confirmButton = {
                TextButton(onClick = { showDiscardDialog = false; onNavigateBack() }) {
                    Text(stringResource(R.string.discard))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (pathEditorOpen) {
        val pathValidation = FilterPathValidator.validateManualPath(pathInput)
        val isPathError = pathValidation == ManualPathValidation.NOT_ABSOLUTE ||
            pathValidation == ManualPathValidation.ROOT_NOT_ALLOWED
        AlertDialog(
            onDismissRequest = { pathEditorOpen = false },
            title = { Text(stringResource(R.string.edit_path)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = pathInput,
                        onValueChange = { pathInput = it },
                        label = { Text(stringResource(R.string.absolute_path)) },
                        singleLine = true,
                        isError = isPathError,
                    )
                    when (pathValidation) {
                        ManualPathValidation.NOT_ABSOLUTE -> {
                            Text(
                                text = stringResource(R.string.path_must_be_absolute),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        ManualPathValidation.ROOT_NOT_ALLOWED -> {
                            Text(
                                text = stringResource(R.string.path_root_not_allowed),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        ManualPathValidation.EMPTY,
                        ManualPathValidation.VALID -> Unit
                    }
                    Text(stringResource(R.string.path_exact_hint), style = MaterialTheme.typography.bodySmall)
                    PathCharacterWarning(pathInput)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = pathValidation == ManualPathValidation.VALID && !isSaving,
                    onClick = {
                        selectedFilterPaths = (selectedFilterPaths.filterNot { it == editingPath } + pathInput)
                            .distinct().sorted()
                        pathEditorOpen = false
                    },
                ) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { pathEditorOpen = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TargetAppPickerDialog(
    binderViewModel: BinderViewModel,
    initialSelection: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf("") }
    var hideSystemApps by remember { mutableStateOf(true) }
    var draftSelection by remember(initialSelection) { mutableStateOf(initialSelection) }
    var reloadTrigger by remember { mutableIntStateOf(0) }
    var isRetrying by remember { mutableStateOf(false) }

    val pickerState by produceState<TargetAppPickerState>(
        initialValue = TargetAppPickerState.Loading,
        key1 = binderViewModel,
        key2 = initialSelection,
        key3 = reloadTrigger,
    ) {
        value = TargetAppPickerState.Loading
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val binderOnline = binderViewModel.pingBinder()
            val installed = if (binderOnline) {
                binderViewModel.getInstalledPackages()
            } else {
                emptyList()
            }
            val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            val installedByPkg = installed.associateBy { it.packageName }
            val result = mutableListOf<PickableApp>()
            installed.forEach { pi ->
                val appInfo = pi.applicationInfo
                val label = appInfo?.let { pm.getApplicationLabel(it).toString() } ?: pi.packageName
                val isSystem = ((appInfo?.flags ?: 0) and systemFlags) != 0
                result += PickableApp(
                    packageName = pi.packageName,
                    label = label,
                    packageInfo = pi,
                    isSystemApp = isSystem,
                )
            }
            initialSelection.forEach { pkg ->
                if (pkg !in installedByPkg) {
                    result += PickableApp(
                        packageName = pkg,
                        label = pkg,
                        packageInfo = null,
                        isSystemApp = false,
                    )
                }
            }
            TargetAppPickerState.Loaded(
                apps = TargetAppPickerFilter.sortByInitialSelection(result, initialSelection),
                isBinderOffline = !binderOnline,
            )
        }
    }

    val loadedState = pickerState as? TargetAppPickerState.Loaded
    val filteredApps = remember(loadedState?.apps, searchQuery, hideSystemApps, draftSelection) {
        val list = loadedState?.apps ?: return@remember emptyList()
        TargetAppPickerFilter.filter(
            sortedApps = list,
            searchQuery = searchQuery,
            hideSystemApps = hideSystemApps,
            initialSelection = draftSelection,
        )
    }

    val onRetry: () -> Unit = {
        if (!isRetrying) {
            scope.launch {
                isRetrying = true
                try {
                    withContext(Dispatchers.IO) {
                        binderViewModel.refreshBinder()
                    }
                    reloadTrigger++
                } finally {
                    isRetrying = false
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.select_apps)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = hideSystemApps,
                            role = Role.Checkbox,
                            onValueChange = { hideSystemApps = it },
                        )
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = hideSystemApps,
                        onCheckedChange = null,
                    )
                    Text(
                        text = stringResource(R.string.hide_system_apps),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 8.dp),
                    )
                    Text(
                        text = stringResource(R.string.apps_selected_count, draftSelection.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                val visiblePackages = remember(filteredApps) {
                    filteredApps.map { it.packageName }.toSet()
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    TextButton(
                        enabled = loadedState != null && visiblePackages.any { it !in draftSelection },
                        onClick = {
                            draftSelection = TargetAppSelection.selectAllVisible(
                                current = draftSelection,
                                visible = visiblePackages,
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(stringResource(R.string.select_all_visible))
                    }
                    TextButton(
                        enabled = loadedState != null && visiblePackages.any { it in draftSelection },
                        onClick = {
                            draftSelection = TargetAppSelection.clearVisible(
                                current = draftSelection,
                                visible = visiblePackages,
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(stringResource(R.string.clear_all))
                    }
                    TextButton(
                        enabled = loadedState != null && visiblePackages.isNotEmpty(),
                        onClick = {
                            draftSelection = TargetAppSelection.invertVisible(
                                current = draftSelection,
                                visible = visiblePackages,
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(stringResource(R.string.invert_selection))
                    }
                }
                when {
                    loadedState == null || isRetrying -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 160.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }

                    loadedState.isBinderOffline && filteredApps.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.module_not_active_desc),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = onRetry) {
                                Text(text = stringResource(R.string.retry))
                            }
                        }
                    }

                    filteredApps.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.no_apps_found),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    else -> {
                        if (loadedState.isBinderOffline) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.module_not_active_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(onClick = onRetry) {
                                    Text(text = stringResource(R.string.retry))
                                }
                            }
                        }
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp),
                        ) {
                            items(filteredApps, key = { it.packageName }) { app ->
                                val selected = app.packageName in draftSelection
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .toggleable(
                                            value = selected,
                                            role = Role.Checkbox,
                                            onValueChange = { checked ->
                                                draftSelection = if (checked) {
                                                    draftSelection + app.packageName
                                                } else {
                                                    draftSelection - app.packageName
                                                }
                                            },
                                        )
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    AppIcon(
                                        packageInfo = app.packageInfo,
                                        modifier = Modifier.size(32.dp),
                                        fallbackIcon = Icons.Outlined.Apps,
                                    )
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 10.dp),
                                    ) {
                                        Text(
                                            text = app.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = app.packageName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Checkbox(
                                        checked = selected,
                                        onCheckedChange = null,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(draftSelection) }) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

internal object TargetAppSelection {
    fun selectAllVisible(current: Set<String>, visible: Set<String>): Set<String> =
        current + visible

    fun clearVisible(current: Set<String>, visible: Set<String>): Set<String> =
        current - visible

    fun invertVisible(current: Set<String>, visible: Set<String>): Set<String> =
        (current - visible) + (visible - current)
}

@Composable
private fun PathPickerRow(
    title: String,
    icon: ImageVector = Icons.Default.Folder,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            },
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

@Composable
private fun FilterPathRow(
    enabled: Boolean,
    path: String,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = path,
                style = MaterialTheme.typography.bodyMedium,
            )
            PathCharacterWarning(path)
        }
        IconButton(onClick = onEdit, enabled = enabled) {
            Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.edit_path))
        }
        IconButton(onClick = onRemove, enabled = enabled) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = stringResource(R.string.delete),
                tint = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun TemplateToggleRow(
    enabled: Boolean,
    checked: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            enabled = enabled,
            checked = checked,
            onCheckedChange = null,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun PathCharacterWarning(path: String) {
    val revealed = remember(path) { FilterPathDisplay.revealed(path) }
    if (revealed != path) {
        Text(
            stringResource(R.string.path_invisible_warning, revealed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}
