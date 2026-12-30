package me.gm.cleaner.plugin.ui.main

import android.app.Application
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Web
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import kotlinx.coroutines.launch
import me.gm.cleaner.plugin.R
import me.gm.cleaner.plugin.dao.RootPreferences
import me.gm.cleaner.plugin.model.ModuleActivationState
import me.gm.cleaner.plugin.model.ModuleDiagnosticsUiState
import me.gm.cleaner.plugin.ui.components.StatusBadge
import me.gm.cleaner.plugin.ui.components.StatusBadgeTone
import me.gm.cleaner.plugin.ui.module.BinderViewModel
import me.gm.cleaner.plugin.ui.module.ModuleDiagnosticsViewModel
import me.gm.cleaner.plugin.ui.navigation.AppNavHost
import me.gm.cleaner.plugin.ui.navigation.AppRoute
import me.gm.cleaner.plugin.ui.navigation.topLevelDestinations

private fun mapOldDestinationIdToRoute(id: Int): Any? = when (id) {
    R.id.applist_fragment -> AppRoute.AppList
    R.id.usage_record_fragment -> AppRoute.UsageRecord
    R.id.settings_fragment -> AppRoute.Settings
    R.id.about_fragment -> AppRoute.About
    else -> null
}

data class DrawerItem(
    val route: Any,
    val label: Int,
    val icon: ImageVector,
    val section: Int? = null,
)

val drawerItems = listOf(
    DrawerItem(AppRoute.AppList, R.string.app_management, Icons.Outlined.Web, section = R.string.module),
    DrawerItem(AppRoute.UsageRecord, R.string.usage_record, Icons.Outlined.History, section = R.string.module),
    DrawerItem(AppRoute.Settings, R.string.settings, Icons.Default.Settings, section = R.string.module),
    DrawerItem(AppRoute.About, R.string.about, Icons.Default.Info),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen() {
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val binderViewModel: BinderViewModel = androidx.hilt.navigation.compose.hiltViewModel()
    val diagnosticsViewModel: ModuleDiagnosticsViewModel = viewModel(
        factory = ModuleDiagnosticsViewModel.provideFactory(
            context.applicationContext as Application,
            binderViewModel,
        ),
    )
    val diagnosticsState by diagnosticsViewModel.uiState.collectAsStateWithLifecycle()
    val moduleActivatedMessage = stringResource(R.string.module_activated)

    LaunchedEffect(lifecycleOwner, diagnosticsViewModel) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            diagnosticsViewModel.monitorWhileForeground()
        }
    }

    LaunchedEffect(diagnosticsViewModel, context, moduleActivatedMessage) {
        diagnosticsViewModel.activationEvents.collect {
            Toast.makeText(context, moduleActivatedMessage, Toast.LENGTH_SHORT).show()
        }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    val isTopLevel = currentDestination?.hierarchy?.any { dest ->
        topLevelDestinations.any { route ->
            dest.hasRoute(route::class)
        }
    } == true

    val isOnDiagnostics = currentDestination?.hasRoute(AppRoute.Diagnostics::class) == true
    val showTopBanner = diagnosticsState.needsAttention && !isOnDiagnostics

    val openDiagnostics: () -> Unit = {
        scope.launch { drawerState.close() }
        navController.navigate(AppRoute.Diagnostics) {
            launchSingleTop = true
        }
    }

    val startDestination = remember {
        mapOldDestinationIdToRoute(RootPreferences.startDestination) ?: AppRoute.AppList
    }

    ModalNavigationDrawer(
        gesturesEnabled = isTopLevel,
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.widthIn(max = 280.dp),
            ) {
                DrawerHeader(
                    state = diagnosticsState,
                    onRefresh = { diagnosticsViewModel.refresh() },
                    onOpenDiagnostics = openDiagnostics,
                )
                var lastSection: Int? = null
                drawerItems.forEach { item ->
                    if (item.section != null && item.section != lastSection) {
                        lastSection = item.section
                        Text(
                            text = stringResource(item.section),
                            modifier = Modifier.padding(
                                start = 24.dp,
                                end = 24.dp,
                                top = 8.dp,
                                bottom = 4.dp,
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    val selected = currentDestination?.hierarchy?.any {
                        it.hasRoute(item.route::class)
                    } == true
                    NavigationDrawerItem(
                        icon = {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                            )
                        },
                        label = { Text(stringResource(item.label)) },
                        selected = selected,
                        onClick = {
                            scope.launch { drawerState.close() }
                            navController.navigate(item.route) {
                                popUpTo(navController.graph.startDestinationId) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                            RootPreferences.startDestination = when (item.route) {
                                AppRoute.AppList -> R.id.applist_fragment
                                AppRoute.UsageRecord -> R.id.usage_record_fragment
                                AppRoute.Settings -> R.id.settings_fragment
                                AppRoute.About -> R.id.about_fragment
                                else -> R.id.applist_fragment
                            }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (showTopBanner) {
                ActivationStatusBanner(
                    state = diagnosticsState,
                    onOpenDiagnostics = openDiagnostics,
                    onRefresh = { diagnosticsViewModel.refresh() },
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(
                        if (showTopBanner) {
                            Modifier.consumeWindowInsets(WindowInsets.statusBars)
                        } else {
                            Modifier
                        }
                    ),
            ) {
                AppNavHost(
                    navController = navController,
                    modifier = Modifier.fillMaxSize(),
                    startDestination = startDestination,
                    diagnosticsState = diagnosticsState,
                    onRefreshDiagnostics = { diagnosticsViewModel.refresh() },
                    onRequestScope = { packages, onResult ->
                        diagnosticsViewModel.requestScope(packages, onResult)
                    },
                    binderViewModel = binderViewModel,
                    onOpenDrawer = { scope.launch { drawerState.open() } },
                )
            }
        }
    }
}

@Composable
private fun ActivationStatusBanner(
    state: ModuleDiagnosticsUiState,
    onOpenDiagnostics: () -> Unit,
    onRefresh: () -> Unit,
) {
    val isMediaNotActive = state.mediaProviderState == ModuleActivationState.NotActive
    val isMediaRestartRequired = state.mediaProviderState == ModuleActivationState.ScopeRestartRequired
    val isDownloadRestartRequired =
        state.downloadProviderInstalled && state.downloadProviderState == ModuleActivationState.ScopeRestartRequired

    val containerColor = if (isMediaNotActive) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.tertiaryContainer
    }
    val contentColor = if (isMediaNotActive) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onTertiaryContainer
    }
    val icon = if (isMediaNotActive) Icons.Default.WarningAmber else Icons.Default.Info
    val title = when {
        isMediaNotActive -> stringResource(R.string.diagnostics_banner_not_active_title)
        isMediaRestartRequired -> stringResource(R.string.diagnostics_banner_restart_title)
        isDownloadRestartRequired -> stringResource(R.string.diagnostics_banner_download_restart_title)
        else -> stringResource(R.string.diagnostics_banner_download_inactive_title)
    }
    val subtitle = when {
        isMediaNotActive -> stringResource(R.string.diagnostics_banner_not_active_desc)
        isMediaRestartRequired -> stringResource(
            R.string.diagnostics_banner_restart_desc,
            state.detectedMediaProviderPackage,
            state.installedVersion,
        )
        else -> stringResource(R.string.diagnostics_banner_download_desc)
    }

    Surface(
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDiagnostics),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onOpenDiagnostics) {
                Text(
                    text = stringResource(R.string.open_diagnostics),
                    color = contentColor,
                )
            }
            if (state.isRefreshing) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .size(18.dp),
                    strokeWidth = 2.dp,
                    color = contentColor,
                )
            } else {
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.refresh),
                        tint = contentColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerHeader(
    state: ModuleDiagnosticsUiState,
    onRefresh: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val activationState = state.mediaProviderState
    val moduleVersion = state.mediaProviderVersion

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 20.dp),
    ) {
        Image(
            painter = rememberDrawablePainter(
                remember(resources, configuration, context) {
                    ResourcesCompat.getDrawable(resources, R.mipmap.ic_launcher, context.theme)
                },
            ),
            contentDescription = null,
            modifier = Modifier.size(48.dp),
        )
        Spacer(modifier = Modifier.size(12.dp))
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(modifier = Modifier.size(6.dp))
        val statusText = when (activationState) {
            ModuleActivationState.NotActive -> stringResource(R.string.not_active)
            ModuleActivationState.ScopeRestartRequired -> stringResource(R.string.active_pending_scope_restart)
            ModuleActivationState.Active -> stringResource(R.string.active)
        }
        val statusIcon = when (activationState) {
            ModuleActivationState.NotActive -> Icons.Default.WarningAmber
            ModuleActivationState.ScopeRestartRequired -> Icons.Default.Info
            ModuleActivationState.Active -> Icons.Default.CheckCircle
        }
        val statusTone = when (activationState) {
            ModuleActivationState.NotActive -> StatusBadgeTone.Negative
            ModuleActivationState.ScopeRestartRequired -> StatusBadgeTone.Warning
            ModuleActivationState.Active -> StatusBadgeTone.Positive
        }
        StatusBadge(
            text = statusText,
            icon = statusIcon,
            tone = statusTone,
            onClick = {
                if (!state.isRefreshing) {
                    onRefresh()
                }
            },
        )
        val hintText = when (activationState) {
            ModuleActivationState.NotActive -> stringResource(R.string.guide_active)
            ModuleActivationState.ScopeRestartRequired -> stringResource(R.string.restart_scope_hint)
            ModuleActivationState.Active -> null
        }
        if (hintText != null) {
            val hintContainerColor = when (activationState) {
                ModuleActivationState.NotActive -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                ModuleActivationState.ScopeRestartRequired -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
                ModuleActivationState.Active -> MaterialTheme.colorScheme.surface
            }
            val hintContentColor = when (activationState) {
                ModuleActivationState.NotActive -> MaterialTheme.colorScheme.onErrorContainer
                ModuleActivationState.ScopeRestartRequired -> MaterialTheme.colorScheme.onTertiaryContainer
                ModuleActivationState.Active -> MaterialTheme.colorScheme.onSurface
            }
            Spacer(modifier = Modifier.size(10.dp))
            ElevatedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenDiagnostics),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = hintContainerColor,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = hintContentColor,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = hintText,
                        style = MaterialTheme.typography.bodySmall,
                        color = hintContentColor,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.size(6.dp))
        TextButton(onClick = onOpenDiagnostics) {
            Text(text = stringResource(R.string.scope_diagnostics))
        }
        if (moduleVersion > 0) {
            Spacer(modifier = Modifier.size(4.dp))
            Text(
                text = stringResource(R.string.module_version, moduleVersion),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp))
}
