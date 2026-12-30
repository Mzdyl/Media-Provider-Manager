package me.gm.cleaner.plugin.ui.screens.settings

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.automirrored.filled.Rule
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.R
import me.gm.cleaner.plugin.model.ModuleActivationState
import me.gm.cleaner.plugin.model.ModuleDiagnosticsUiState
import me.gm.cleaner.plugin.model.Templates
import me.gm.cleaner.plugin.ui.components.PreferenceGroup
import me.gm.cleaner.plugin.ui.components.SectionHeader
import me.gm.cleaner.plugin.ui.components.StatusBadge
import me.gm.cleaner.plugin.ui.components.StatusBadgeTone
import me.gm.cleaner.plugin.ui.components.TopLevelTopBar
import org.json.JSONObject

@Composable
fun SettingsScreen(
    rootSpJson: String?,
    diagnosticsState: ModuleDiagnosticsUiState,
    onOpenDrawer: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onTemplatesClick: () -> Unit,
    onBackup: () -> Unit,
    onRootSettingsChange: (String) -> Unit,
    onTemplateRestore: (String) -> Result<Unit>,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isBinderConnected = diagnosticsState.mediaProviderConnected
    val prefs = remember(rootSpJson) {
        runCatching { JSONObject(rootSpJson ?: "{}") }.getOrDefault(JSONObject())
    }
    var usageRecord by remember(rootSpJson) {
        mutableStateOf(prefs.optBoolean("usage_record", true))
    }
    var queryRateLimit by remember(rootSpJson) {
        mutableStateOf(prefs.optInt(QUERY_RATE_LIMIT_KEY, QUERY_RATE_LIMIT_DEFAULT))
    }
    var rateLimitDialog by remember { mutableStateOf(false) }
    val persistQueryRateLimit: (Int) -> Unit = { value ->
        queryRateLimit = value
        val updated = JSONObject(prefs.toString())
        updated.put("usage_record", usageRecord)
        updated.put(QUERY_RATE_LIMIT_KEY, value)
        onRootSettingsChange(updated.toString())
    }

    Scaffold(
        topBar = {
            TopLevelTopBar(
                title = stringResource(R.string.settings),
                onOpenDrawer = onOpenDrawer,
            )
        },
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(
                        title = stringResource(R.string.global_header),
                    )
                    PreferenceGroup {
                        DownloadProviderStatusItem(
                            title = stringResource(R.string.reject_nonstandard_dir_title),
                            summary = stringResource(R.string.reject_nonstandard_dir_summary),
                            state = diagnosticsState.downloadProviderState,
                            moduleVersion = diagnosticsState.downloadProviderVersion,
                            onClick = onOpenDiagnostics,
                        )
                        if (!isBinderConnected) {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            SettingsNavItem(
                                title = stringResource(R.string.scope_diagnostics),
                                summary = stringResource(R.string.settings_disconnected_notice),
                                icon = Icons.Default.WarningAmber,
                                onClick = onOpenDiagnostics,
                            )
                        }
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        SettingsSwitchItem(
                            title = stringResource(R.string.usage_record_title),
                            summary = stringResource(R.string.usage_record_summary),
                            checked = usageRecord,
                            enabled = isBinderConnected,
                            icon = Icons.Default.Tune,
                            onCheckedChange = { newValue ->
                                usageRecord = newValue
                                val updated = JSONObject(prefs.toString())
                                updated.put("usage_record", newValue)
                                updated.put(QUERY_RATE_LIMIT_KEY, queryRateLimit)
                                onRootSettingsChange(updated.toString())
                            },
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        SettingsSwitchItem(
                            title = stringResource(R.string.query_rate_limit_title),
                            summary = stringResource(R.string.query_rate_limit_summary),
                            checked = queryRateLimit > 0,
                            enabled = isBinderConnected,
                            icon = Icons.Default.Tune,
                            onCheckedChange = { enabled ->
                                persistQueryRateLimit(if (enabled) QUERY_RATE_LIMIT_DEFAULT else 0)
                            },
                        )
                        if (queryRateLimit > 0) {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            SettingsValueItem(
                                title = stringResource(R.string.query_rate_limit_value_title),
                                summary = stringResource(R.string.query_rate_limit_value_summary),
                                value = stringResource(R.string.query_rate_limit_value, queryRateLimit),
                                enabled = isBinderConnected,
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
                            onClick = onBackup,
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        SettingsNavItem(
                            title = stringResource(R.string.restore_title),
                            summary = stringResource(R.string.restore_summary),
                            icon = Icons.Default.ContentCopy,
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = clipboard.primaryClip
                                val text = if (clip != null && clip.itemCount > 0) {
                                    clip.getItemAt(0).text?.toString()
                                } else {
                                    null
                                }
                                if (text.isNullOrEmpty() || runCatching { Templates(text) }.isFailure) {
                                    Toast.makeText(context, R.string.restore_fail_invalid, Toast.LENGTH_SHORT).show()
                                } else {
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            onTemplateRestore(text)
                                        }
                                        Toast.makeText(
                                            context,
                                            if (result.isSuccess) R.string.restore_ok else R.string.restore_fail_invalid,
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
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
                persistQueryRateLimit(value)
                rateLimitDialog = false
            },
        )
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
private fun DownloadProviderStatusItem(
    title: String,
    summary: String,
    state: ModuleActivationState,
    moduleVersion: Int,
    onClick: () -> Unit,
) {
    val badgeText = when (state) {
        ModuleActivationState.Active -> stringResource(R.string.settings_download_hook_active, moduleVersion)
        ModuleActivationState.ScopeRestartRequired -> stringResource(R.string.settings_download_hook_restart)
        ModuleActivationState.NotActive -> stringResource(R.string.settings_download_hook_inactive)
    }
    val badgeIcon = when (state) {
        ModuleActivationState.Active -> Icons.Default.CheckCircle
        ModuleActivationState.ScopeRestartRequired -> Icons.Default.Info
        ModuleActivationState.NotActive -> Icons.Default.WarningAmber
    }
    val badgeTone = when (state) {
        ModuleActivationState.Active -> StatusBadgeTone.Positive
        ModuleActivationState.ScopeRestartRequired -> StatusBadgeTone.Warning
        ModuleActivationState.NotActive -> StatusBadgeTone.Negative
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.Settings,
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
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        StatusBadge(
            text = badgeText,
            icon = badgeIcon,
            tone = badgeTone,
        )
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
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) {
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
            color = if (enabled) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            },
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
        modifier = Modifier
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
                color = if (enabled) {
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
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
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
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private const val QUERY_RATE_LIMIT_KEY = "query_rate_limit_per_minute"
private const val QUERY_RATE_LIMIT_DEFAULT = 600
private const val QUERY_RATE_LIMIT_MIN = 30
private const val QUERY_RATE_LIMIT_MAX = 60_000
