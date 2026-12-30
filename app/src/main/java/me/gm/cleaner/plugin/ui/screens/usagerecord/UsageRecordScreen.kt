package me.gm.cleaner.plugin.ui.screens.usagerecord

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.IMediaChangeObserver
import me.gm.cleaner.plugin.R
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_DELETE
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_INSERT
import me.gm.cleaner.plugin.dao.MediaProviderOperation.Companion.OP_QUERY
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import me.gm.cleaner.plugin.dao.RootPreferences
import me.gm.cleaner.plugin.ui.components.AppIcon
import me.gm.cleaner.plugin.ui.components.EmptyStateCard
import me.gm.cleaner.plugin.ui.components.TopLevelTopBar
import me.gm.cleaner.plugin.ui.module.BinderViewModel
import me.gm.cleaner.plugin.ui.module.usagerecord.UsageRecordState
import me.gm.cleaner.plugin.ui.module.usagerecord.UsageRecordViewModel
import me.gm.cleaner.plugin.ui.theme.LocalSemanticColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun UsageRecordScreen(
    binderViewModel: BinderViewModel,
    onOpenDrawer: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val viewModel: UsageRecordViewModel = viewModel(
        factory = UsageRecordViewModel.provideFactory(
            context.applicationContext as Application,
            binderViewModel,
        ),
    )
    val recordsState by viewModel.recordsFlow.collectAsStateWithLifecycle(initialValue = null)
    val isSearching by viewModel.isSearchingFlow.collectAsStateWithLifecycle()
    val searchQuery by viewModel.queryTextFlow.collectAsStateWithLifecycle()
    val selectedDate by viewModel.selectedDateFlow.collectAsStateWithLifecycle()
    val storageState by viewModel.storageState.collectAsStateWithLifecycle()
    val droppedCount by viewModel.droppedCount.collectAsStateWithLifecycle()
    val connectionGeneration by binderViewModel.connectionGeneration.collectAsStateWithLifecycle()
    var showClearConfirmation by remember { mutableStateOf(false) }
    val clearError = stringResource(R.string.record_clear_error)
    var showFilterMenu by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var detailRecord by remember { mutableStateOf<MediaProviderRecord?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val copiedMessage = stringResource(R.string.copied)
    val observer = remember(viewModel) {
        object : IMediaChangeObserver.Stub() {
            override fun onChange() {
                viewModel.onMediaChanged()
            }
        }
    }
    var hasStarted by remember { mutableStateOf(false) }

    LaunchedEffect(binderViewModel, observer, connectionGeneration) {
        val isReconnect = hasStarted
        hasStarted = true
        val connected = withContext(Dispatchers.IO) { binderViewModel.pingBinder() }
        if (!connected) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            binderViewModel.registerMediaChangeObserver(observer)
        }
        if (isReconnect) {
            viewModel.reload()
        }
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                binderViewModel.unregisterMediaChangeObserver(observer)
            }
        }
    }

    if (showClearConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearConfirmation = false },
            title = { Text(stringResource(R.string.menu_clear)) },
            text = { Text(stringResource(R.string.record_clear_explanation)) },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirmation = false
                    scope.launch {
                        val result = runCatching { withContext(Dispatchers.IO) { binderViewModel.clearAllTables() } }
                        if (result.isFailure) snackbarHostState.showSnackbar(clearError)
                        viewModel.reload()
                    }
                }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmation = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = selectedDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            val pickedDate = Instant.ofEpochMilli(millis)
                                .atZone(ZoneOffset.UTC)
                                .toLocalDate()
                            viewModel.selectDate(pickedDate)
                        }
                        showDatePicker = false
                    },
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    val hideQuery by RootPreferences.isHideQueryFlowable.asFlow().collectAsStateWithLifecycle(
        initialValue = RootPreferences.isHideQueryFlowable.value
    )
    val hideInsert by RootPreferences.isHideInsertFlowable.asFlow().collectAsStateWithLifecycle(
        initialValue = RootPreferences.isHideInsertFlowable.value
    )
    val hideDelete by RootPreferences.isHideDeleteFlowable.asFlow().collectAsStateWithLifecycle(
        initialValue = RootPreferences.isHideDeleteFlowable.value
    )

    val hasHiddenOperationFilter = hideQuery || hideInsert || hideDelete
    val hasActiveFilters = hasHiddenOperationFilter || searchQuery.isNotBlank()
    val isToday = !selectedDate.isBefore(LocalDate.now())

    val selectedDateStr = remember(selectedDate) {
        selectedDate.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    }

    Scaffold(
        topBar = {
            Column {
                TopLevelTopBar(
                    title = stringResource(R.string.usage_record),
                    onOpenDrawer = onOpenDrawer,
                    actions = {
                        IconButton(onClick = { showDatePicker = true }) {
                            Icon(
                                imageVector = Icons.Default.DateRange,
                                contentDescription = stringResource(R.string.pick_date_title),
                            )
                        }
                        IconButton(onClick = { viewModel.toggleSearch() }) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = stringResource(R.string.search),
                            )
                        }
                        IconButton(onClick = { showFilterMenu = true }) {
                            BadgedBox(
                                badge = {
                                    if (hasHiddenOperationFilter) {
                                        Badge()
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Tune,
                                    contentDescription = stringResource(R.string.filter),
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = showFilterMenu,
                            onDismissRequest = { showFilterMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_hide_query_title)) },
                                onClick = {
                                    RootPreferences.isHideQueryFlowable.value = !hideQuery
                                },
                                trailingIcon = { Checkbox(checked = !hideQuery, onCheckedChange = null) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_hide_insert_title)) },
                                onClick = {
                                    RootPreferences.isHideInsertFlowable.value = !hideInsert
                                },
                                trailingIcon = { Checkbox(checked = !hideInsert, onCheckedChange = null) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_hide_delete_title)) },
                                onClick = {
                                    RootPreferences.isHideDeleteFlowable.value = !hideDelete
                                },
                                trailingIcon = { Checkbox(checked = !hideDelete, onCheckedChange = null) },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_clear)) },
                                onClick = {
                                    showClearConfirmation = true
                                    showFilterMenu = false
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.ClearAll,
                                        contentDescription = null,
                                    )
                                },
                            )
                        }
                    },
                )
                Surface {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            IconButton(onClick = { viewModel.stepDate(-1) }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                    contentDescription = stringResource(R.string.previous_day),
                                )
                            }
                            TextButton(onClick = { showDatePicker = true }) {
                                Text(
                                    text = selectedDateStr,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                            IconButton(
                                onClick = { viewModel.stepDate(1) },
                                enabled = !isToday,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = stringResource(R.string.next_day),
                                )
                            }
                        }
                        Text(stringResource(R.string.record_policy_summary), style = MaterialTheme.typography.bodySmall)
                        val statusMessage = when (storageState) {
                            "starting" -> R.string.record_storage_starting
                            "maintenance" -> R.string.record_storage_maintenance
                            "low_space" -> R.string.record_storage_low_space
                            "reader_busy" -> R.string.record_storage_busy
                            "reusable_space" -> R.string.record_storage_reusable
                            "error" -> R.string.record_storage_error
                            else -> null
                        }
                        statusMessage?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
                        if (droppedCount > 0L) {
                            Text(
                                text = stringResource(R.string.record_storage_dropped, droppedCount),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        AnimatedVisibility(visible = isSearching) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { viewModel.queryText = it },
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = { Text(stringResource(R.string.search)) },
                                singleLine = true,
                                trailingIcon = if (searchQuery.isNotEmpty()) {
                                    {
                                        IconButton(onClick = { viewModel.queryText = "" }) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = stringResource(R.string.clear_search),
                                            )
                                        }
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { paddingValues ->
        when (val state = recordsState) {
            null, UsageRecordState.Loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            is UsageRecordState.Done -> {
                if (state.list.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(paddingValues)
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmptyStateCard(
                            title = stringResource(R.string.no_usage_records_found),
                            subtitle = if (hasActiveFilters) {
                                stringResource(R.string.no_usage_records_filtered_subtitle, selectedDateStr)
                            } else {
                                selectedDateStr
                            },
                            icon = Icons.Default.DateRange,
                            action = if (hasActiveFilters) {
                                {
                                    TextButton(
                                        onClick = {
                                            RootPreferences.isHideQueryFlowable.value = false
                                            RootPreferences.isHideInsertFlowable.value = false
                                            RootPreferences.isHideDeleteFlowable.value = false
                                            viewModel.queryText = ""
                                        },
                                    ) {
                                        Text(stringResource(R.string.reset_filters))
                                    }
                                }
                            } else {
                                null
                            },
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(paddingValues),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(
                            items = state.list,
                            key = { record ->
                                if (record.id != 0) {
                                    record.id
                                } else {
                                    "${record.timeMillis}:${record.packageName}:${record.operation}:${record.match}:${record.data.firstOrNull().orEmpty()}"
                                }
                            },
                        ) { record ->
                            UsageRecordItem(
                                record = record,
                                onClick = { detailRecord = record },
                            )
                        }
                    }
                }
            }
        }
    }

    detailRecord?.let { record ->
        UsageRecordDetailDialog(
            record = record,
            onDismiss = { detailRecord = null },
            onCopy = { data ->
                val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboardManager.setPrimaryClip(ClipData.newPlainText(null, data))
                detailRecord = null
                scope.launch {
                    snackbarHostState.showSnackbar(copiedMessage.format(data))
                }
            },
        )
    }
}

@Composable
private fun UsageRecordItem(
    record: MediaProviderRecord,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val operationLabel = when (record.operation) {
        OP_QUERY -> stringResource(R.string.queried_at)
        OP_INSERT -> stringResource(R.string.inserted_at)
        OP_DELETE -> stringResource(R.string.deleted_at)
        else -> ""
    }
    val timeStr = DateUtils.formatDateTime(
        context,
        record.timeMillis,
        DateUtils.FORMAT_NO_NOON or DateUtils.FORMAT_NO_MIDNIGHT or
            DateUtils.FORMAT_ABBREV_ALL or DateUtils.FORMAT_SHOW_TIME,
    )
    val isIntercepted = record.intercepted.any { it }
    val semanticColors = LocalSemanticColors.current
    val operationColor = when (record.operation) {
        OP_QUERY -> MaterialTheme.colorScheme.primary
        OP_INSERT -> semanticColors.insertOperation
        OP_DELETE -> semanticColors.deleteOperation
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val operationText = if (isIntercepted && record.operation == OP_INSERT) {
        buildAnnotatedString {
            pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
            append("$operationLabel$timeStr")
            pop()
        }
    } else {
        buildAnnotatedString { append("$operationLabel$timeStr") }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(
                    packageInfo = record.packageInfo,
                    modifier = Modifier.size(32.dp),
                    fallbackIcon = Icons.Outlined.Apps,
                )
                Column(
                    modifier = Modifier
                        .padding(start = 12.dp)
                        .weight(1f),
                ) {
                    Text(
                        text = record.label ?: record.packageName,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = operationText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = operationColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                recordExplanation(record),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 44.dp),
            )
            record.data.firstOrNull()?.let { firstData ->
                Text(
                    text = firstData,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 44.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (record.data.size > 1) {
                Text(
                    text = stringResource(R.string.and_more, record.data.size - 1),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 44.dp),
                )
            }
        }
    }
}

@Composable
private fun UsageRecordDetailDialog(
    record: MediaProviderRecord,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = record.label ?: record.packageName)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(recordExplanation(record), style = MaterialTheme.typography.bodySmall)
                record.data.forEachIndexed { index, data ->
                    val itemText = if (record.intercepted.getOrNull(index) == true) {
                        buildAnnotatedString {
                            pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                            append(data)
                            pop()
                        }
                    } else {
                        buildAnnotatedString { append(data) }
                    }
                    Text(
                        text = itemText,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !record.detailsTruncated) { onCopy(data) }
                            .padding(vertical = 12.dp),
                    )
                    if (index != record.data.lastIndex) {
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun recordExplanation(record: MediaProviderRecord): String {
    when (record.sampleKind) {
        me.gm.cleaner.plugin.recording.RecordPolicy.SAMPLE_LEGACY ->
            return stringResource(R.string.record_legacy_summary)

        me.gm.cleaner.plugin.recording.RecordPolicy.SAMPLE_CIRCUIT_TRIPPED ->
            return stringResource(R.string.record_circuit_tripped)

        me.gm.cleaner.plugin.recording.RecordPolicy.SAMPLE_CIRCUIT_RECOVERED ->
            return stringResource(R.string.record_circuit_recovered, record.eventCount)
    }
    val parts = mutableListOf(stringResource(R.string.record_event_count, record.eventCount))
    if (record.operation == OP_QUERY) {
        parts += stringResource(R.string.record_query_sample)
        if (record.filterApplied) parts += stringResource(R.string.record_filter_applied)
    }
    if (record.sampleKind == me.gm.cleaner.plugin.recording.RecordPolicy.SAMPLE_NONE) parts += stringResource(R.string.record_no_details)
    else {
        val time = DateUtils.formatDateTime(LocalContext.current, record.sampleTimeMillis, DateUtils.FORMAT_SHOW_TIME)
        parts += stringResource(R.string.record_sample_time, time)
    }
    if (record.detailsTruncated) parts += stringResource(R.string.record_details_truncated)
    return parts.joinToString(" · ")
}
