package me.gm.cleaner.plugin.ui.screens.settings

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.automirrored.filled.Rule
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.gm.cleaner.plugin.R
import me.gm.cleaner.plugin.ui.components.PreferenceGroup
import me.gm.cleaner.plugin.ui.components.SectionHeader
import me.gm.cleaner.plugin.ui.components.StatusBadge
import me.gm.cleaner.plugin.ui.components.StatusBadgeTone
import me.gm.cleaner.plugin.ui.components.TopLevelTopBar
import org.json.JSONObject

@Composable
fun SettingsScreen(
    rootSpJson: String?,
    isModuleConnected: Boolean,
    onRefreshConnection: suspend () -> Boolean,
    onOpenDrawer: () -> Unit,
    onTemplatesClick: () -> Unit,
    onBackup: suspend () -> BackupResult,
    onRootSettingsChange: suspend (String) -> Result<Unit>,
    onTemplateRestore: suspend (String?) -> RestoreResult,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val isModuleReady = isModuleConnected && rootSpJson != null
    var isRefreshing by remember { mutableStateOf(false) }
    var isSavingRootSettings by remember { mutableStateOf(false) }
    val controlsEnabled = isModuleReady && !isSavingRootSettings

    val prefs =
        remember(rootSpJson) {
            runCatching { JSONObject(rootSpJson ?: "{}") }.getOrDefault(JSONObject())
        }
    var usageRecord by remember(rootSpJson) {
        mutableStateOf(prefs.optBoolean("usage_record", true))
    }
    var queryRateLimit by remember(rootSpJson) {
        mutableStateOf(prefs.optInt(QUERY_RATE_LIMIT_KEY, QUERY_RATE_LIMIT_DEFAULT))
    }
    var rateLimitDialog by remember { mutableStateOf(false) }
    val settingsSaveFailedMessage = stringResource(R.string.settings_save_failed)
    val retryLabel = stringResource(R.string.retry)
    val backupOkMessage = stringResource(R.string.backup_ok)
    val backupFailDisconnectedMessage = stringResource(R.string.backup_fail_disconnected)
    val backupFailEmptyMessage = stringResource(R.string.backup_fail_empty)
    val restoreOkMessage = stringResource(R.string.restore_ok)
    val restoreFailDisconnectedMessage = stringResource(R.string.restore_fail_disconnected)
    val restoreFailInvalidMessage = stringResource(R.string.restore_fail_invalid)
    val restoreFailWriteMessage = stringResource(R.string.restore_fail_write)

    fun persistRootSettings(
        targetUsageRecord: Boolean,
        targetQueryRateLimit: Int,
    ) {
        if (isSavingRootSettings) return
        val previousUsageRecord = usageRecord
        val previousQueryRateLimit = queryRateLimit
        usageRecord = targetUsageRecord
        queryRateLimit = targetQueryRateLimit
        isSavingRootSettings = true
        val updated =
            JSONObject(prefs.toString()).apply {
                put("usage_record", targetUsageRecord)
                put(QUERY_RATE_LIMIT_KEY, targetQueryRateLimit)
            }
        scope.launch {
            val result = onRootSettingsChange(updated.toString())
            isSavingRootSettings = false
            if (result.isFailure) {
                usageRecord = previousUsageRecord
                queryRateLimit = previousQueryRateLimit
                snackbarHostState.currentSnackbarData?.dismiss()
                val action =
                    snackbarHostState.showSnackbar(
                        message = settingsSaveFailedMessage,
                        actionLabel = retryLabel,
                        duration = SnackbarDuration.Short,
                    )
                if (action == SnackbarResult.ActionPerformed) {
                    persistRootSettings(targetUsageRecord, targetQueryRateLimit)
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopLevelTopBar(
                title = stringResource(R.string.settings),
                onOpenDrawer = onOpenDrawer,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { paddingValues ->
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            if (!isModuleReady) {
                item {
                    ModuleDisconnectedBanner(
                        isRefreshing = isRefreshing,
                        onRefresh = {
                            if (isRefreshing) return@ModuleDisconnectedBanner
                            isRefreshing = true
                            scope.launch {
                                try {
                                    onRefreshConnection()
                                } finally {
                                    isRefreshing = false
                                }
                            }
                        },
                    )
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(
                        title = stringResource(R.string.global_header),
                    )
                    PreferenceGroup {
                        SettingsInfoItem(
                            title = stringResource(R.string.reject_nonstandard_dir_title),
                            summary = stringResource(R.string.reject_nonstandard_dir_summary),
                            icon = Icons.Default.Settings,
                            badge = stringResource(R.string.always_on),
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        SettingsSwitchItem(
                            title = stringResource(R.string.usage_record_title),
                            summary = stringResource(R.string.usage_record_summary),
                            checked = usageRecord,
                            enabled = controlsEnabled,
                            icon = Icons.Default.Tune,
                            onCheckedChange = { newValue ->
                                persistRootSettings(newValue, queryRateLimit)
                            },
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        SettingsSwitchItem(
                            title = stringResource(R.string.query_rate_limit_title),
                            summary = stringResource(R.string.query_rate_limit_summary),
                            checked = queryRateLimit > 0,
                            enabled = controlsEnabled,
                            icon = Icons.Default.Tune,
                            onCheckedChange = { enabled ->
                                persistRootSettings(
                                    usageRecord,
                                    if (enabled) QUERY_RATE_LIMIT_DEFAULT else 0,
                                )
                            },
                        )
                        if (queryRateLimit > 0) {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            SettingsValueItem(
                                title = stringResource(R.string.query_rate_limit_value_title),
                                summary = stringResource(R.string.query_rate_limit_value_summary),
                                value = stringResource(R.string.query_rate_limit_value, queryRateLimit),
                                enabled = controlsEnabled,
                                onClick = { rateLimitDialog = true },
                            )
                        }
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(
                        title = stringResource(R.string.scoped_header),
                        supporting = stringResource(R.string.template_management_title),
                    )
                    PreferenceGroup {
                        SettingsNavItem(
                            title = stringResource(R.string.template_management_title),
                            summary = stringResource(R.string.create_template_title),
                            icon = Icons.AutoMirrored.Filled.Rule,
                            onClick = onTemplatesClick,
                        )
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(
                        title = stringResource(R.string.backup_restore_header),
                        supporting = stringResource(R.string.backup_title),
                    )
                    PreferenceGroup {
                        SettingsNavItem(
                            title = stringResource(R.string.backup_title),
                            summary = stringResource(R.string.backup_restore_header),
                            icon = Icons.Default.ContentCopy,
                            enabled = isModuleReady,
                            onClick = {
                                scope.launch {
                                    val message =
                                        when (onBackup()) {
                                            is BackupResult.Success -> backupOkMessage
                                            BackupResult.Disconnected -> backupFailDisconnectedMessage
                                            BackupResult.Empty -> backupFailEmptyMessage
                                        }
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    snackbarHostState.showSnackbar(message)
                                }
                            },
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        SettingsNavItem(
                            title = stringResource(R.string.restore_title),
                            summary = stringResource(R.string.restore_summary),
                            icon = Icons.Default.ContentCopy,
                            enabled = isModuleReady,
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = clipboard.primaryClip
                                val text =
                                    if (clip != null && clip.itemCount > 0) {
                                        clip.getItemAt(0).text?.toString()
                                    } else {
                                        null
                                    }
                                scope.launch {
                                    val message =
                                        when (onTemplateRestore(text)) {
                                            RestoreResult.Success -> restoreOkMessage
                                            RestoreResult.Disconnected -> restoreFailDisconnectedMessage
                                            RestoreResult.InvalidData -> restoreFailInvalidMessage
                                            RestoreResult.WriteFailed -> restoreFailWriteMessage
                                        }
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    snackbarHostState.showSnackbar(message)
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (rateLimitDialog) {
        QueryRateLimitDialog(
            initial = queryRateLimit,
            onDismiss = { rateLimitDialog = false },
            onConfirm = { value ->
                persistRootSettings(usageRecord, value)
                rateLimitDialog = false
            },
        )
    }
}

@Composable
private fun ModuleDisconnectedBanner(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusBadge(
                    text = stringResource(R.string.not_active),
                    icon = Icons.Default.WarningAmber,
                    tone = StatusBadgeTone.Negative,
                )
                TextButton(
                    enabled = !isRefreshing,
                    onClick = onRefresh,
                    colors =
                        ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Text(stringResource(R.string.refresh))
                }
            }
            Text(
                text = stringResource(R.string.settings_module_disconnected_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun QueryRateLimitDialog(
    initial: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var input by remember { mutableStateOf(initial.coerceIn(QUERY_RATE_LIMIT_MIN, QUERY_RATE_LIMIT_MAX).toString()) }
    val value = input.toIntOrNull()
    val valid = value != null && value in QUERY_RATE_LIMIT_MIN..QUERY_RATE_LIMIT_MAX
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.query_rate_limit_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter { character -> character.isDigit() }.take(5) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = !valid,
                    label = { Text(stringResource(R.string.query_rate_limit_dialog_label)) },
                )
                Text(
                    text = stringResource(R.string.query_rate_limit_dialog_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { value?.let(onConfirm) }) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun SettingsInfoItem(
    title: String,
    summary: String,
    icon: ImageVector,
    badge: String,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Surface(
            modifier = Modifier.padding(start = 12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shape = MaterialTheme.shapes.small,
        ) {
            Text(
                text = badge,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun SettingsValueItem(
    title: String,
    summary: String,
    value: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(modifier = Modifier.width(36.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color =
                    if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    },
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color =
                if (enabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                },
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

@Composable
private fun SettingsSwitchItem(
    title: String,
    summary: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled) { onCheckedChange(!checked) }
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(end = 12.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color =
                    if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    },
            )
            if (summary != null) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

@Composable
private fun SettingsNavItem(
    title: String,
    summary: String,
    icon: ImageVector,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(end = 12.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color =
                    if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    },
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline,
        )
    }
}

private const val QUERY_RATE_LIMIT_KEY = "query_rate_limit_per_minute"
private const val QUERY_RATE_LIMIT_DEFAULT = 600
private const val QUERY_RATE_LIMIT_MIN = 30
private const val QUERY_RATE_LIMIT_MAX = 60_000
