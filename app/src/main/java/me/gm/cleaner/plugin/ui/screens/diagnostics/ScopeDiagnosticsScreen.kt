package me.gm.cleaner.plugin.ui.screens.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.gm.cleaner.plugin.R
import me.gm.cleaner.plugin.model.ModuleActivationState
import me.gm.cleaner.plugin.model.ModuleDiagnosticsUiState
import me.gm.cleaner.plugin.model.ProviderHookDiagnostic
import me.gm.cleaner.plugin.model.ProviderRole
import me.gm.cleaner.plugin.ui.components.SecondaryTopBar
import me.gm.cleaner.plugin.ui.components.SectionHeader
import me.gm.cleaner.plugin.ui.components.StatusBadge
import me.gm.cleaner.plugin.ui.components.StatusBadgeTone

@Composable
fun ScopeDiagnosticsScreen(
    state: ModuleDiagnosticsUiState,
    onNavigateBack: () -> Unit,
    onRefresh: () -> Unit,
    onRequestScope: (packages: List<String>, onResult: (approved: List<String>?, error: String?) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val copiedTemplate = stringResource(R.string.copied)
    val approvedTemplate = stringResource(R.string.diagnostics_scope_request_approved)
    val failedTemplate = stringResource(R.string.diagnostics_scope_request_failed)

    val copyPackage: (String) -> Unit = { pkg ->
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("PackageName", pkg))
        scope.launch {
            snackbarHostState.showSnackbar(copiedTemplate.format(pkg))
        }
    }

    val handleRequestScope: (List<String>) -> Unit = { packages ->
        onRequestScope(packages) { approved, error ->
            scope.launch {
                val message = if (error != null) {
                    failedTemplate.format(error)
                } else {
                    val approvedText = approved.orEmpty().ifEmpty { packages }.joinToString(", ")
                    approvedTemplate.format(approvedText)
                }
                snackbarHostState.showSnackbar(message)
            }
        }
    }

    Scaffold(
        topBar = {
            SecondaryTopBar(
                title = stringResource(R.string.scope_diagnostics),
                onNavigateBack = onNavigateBack,
                actions = {
                    if (state.isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(end = 16.dp)
                                .size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        IconButton(onClick = onRefresh) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.refresh),
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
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
                    SectionHeader(title = stringResource(R.string.diagnostics_framework_section))
                    FrameworkSummaryCard(
                        state = state,
                        onRequestAllMissingScope = { handleRequestScope(state.missingScopePackages) },
                    )
                }
            }

            item {
                SectionHeader(
                    title = stringResource(R.string.diagnostics_providers_section),
                    supporting = stringResource(R.string.diagnostics_providers_supporting),
                )
            }

            items(
                items = state.providers,
                key = { "${it.role}:${it.packageName}" },
            ) { provider ->
                ProviderDiagnosticCard(
                    provider = provider,
                    installedVersion = state.installedVersion,
                    canRequestScope = state.canRequestScope,
                    onCopyPackage = copyPackage,
                    onRequestScope = { handleRequestScope(listOf(provider.packageName)) },
                )
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(title = stringResource(R.string.diagnostics_steps_section))
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.diagnostics_steps_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FrameworkSummaryCard(
    state: ModuleDiagnosticsUiState,
    onRequestAllMissingScope: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusBadge(
                text = stringResource(
                    if (state.frameworkConnected) {
                        R.string.diagnostics_framework_connected
                    } else {
                        R.string.diagnostics_framework_disconnected
                    }
                ),
                icon = if (state.frameworkConnected) {
                    Icons.Default.CheckCircle
                } else {
                    Icons.Default.WarningAmber
                },
                tone = if (state.frameworkConnected) {
                    StatusBadgeTone.Positive
                } else {
                    StatusBadgeTone.Negative
                },
            )
            Text(
                text = stringResource(R.string.diagnostics_installed_version, state.installedVersion),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.isPolling) {
                Text(
                    text = stringResource(R.string.diagnostics_polling_active),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (state.canRequestScope && state.missingScopePackages.isNotEmpty()) {
                Button(onClick = onRequestAllMissingScope) {
                    Text(text = stringResource(R.string.diagnostics_request_scope))
                }
            }
        }
    }
}

@Composable
private fun ProviderDiagnosticCard(
    provider: ProviderHookDiagnostic,
    installedVersion: Int,
    canRequestScope: Boolean,
    onCopyPackage: (String) -> Unit,
    onRequestScope: () -> Unit,
) {
    val roleLabel = when (provider.role) {
        ProviderRole.MEDIA_PROVIDER -> stringResource(R.string.diagnostics_media_provider_label)
        ProviderRole.DOWNLOAD_PROVIDER -> stringResource(R.string.diagnostics_download_provider_label)
    }
    val statusText = when (provider.state) {
        ModuleActivationState.Active -> stringResource(R.string.active)
        ModuleActivationState.ScopeRestartRequired -> stringResource(R.string.active_pending_scope_restart)
        ModuleActivationState.NotActive -> stringResource(R.string.not_active)
    }
    val statusIcon = when (provider.state) {
        ModuleActivationState.Active -> Icons.Default.CheckCircle
        ModuleActivationState.ScopeRestartRequired -> Icons.Default.Info
        ModuleActivationState.NotActive -> Icons.Default.WarningAmber
    }
    val statusTone = when (provider.state) {
        ModuleActivationState.Active -> StatusBadgeTone.Positive
        ModuleActivationState.ScopeRestartRequired -> StatusBadgeTone.Warning
        ModuleActivationState.NotActive -> StatusBadgeTone.Negative
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = roleLabel,
                style = MaterialTheme.typography.titleMedium,
            )
            StatusBadge(
                text = statusText,
                icon = statusIcon,
                tone = statusTone,
            )
            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = provider.packageName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { onCopyPackage(provider.packageName) }) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = stringResource(R.string.diagnostics_copy_package),
                    )
                }
            }
            if (!provider.installed) {
                Text(
                    text = stringResource(R.string.diagnostics_provider_not_installed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (provider.inFrameworkScope != null) {
                Text(
                    text = stringResource(
                        if (provider.inFrameworkScope) {
                            R.string.diagnostics_scope_selected
                        } else {
                            R.string.diagnostics_scope_not_selected
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (provider.moduleVersion > 0) {
                val versionText = if (provider.moduleVersion != installedVersion) {
                    stringResource(
                        R.string.diagnostics_version_mismatch,
                        provider.moduleVersion,
                        installedVersion,
                    )
                } else {
                    stringResource(R.string.diagnostics_hook_version, provider.moduleVersion)
                }
                Text(
                    text = versionText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (provider.moduleVersion != installedVersion) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (provider.additionalInstalledPackages.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.diagnostics_additional_variants,
                        provider.additionalInstalledPackages.joinToString(", "),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (provider.role == ProviderRole.DOWNLOAD_PROVIDER) {
                Text(
                    text = stringResource(R.string.diagnostics_download_independent_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (canRequestScope && provider.installed && provider.state != ModuleActivationState.Active) {
                Spacer(modifier = Modifier.size(2.dp))
                OutlinedButton(onClick = onRequestScope) {
                    Text(text = stringResource(R.string.diagnostics_request_scope_single))
                }
            }
        }
    }
}
