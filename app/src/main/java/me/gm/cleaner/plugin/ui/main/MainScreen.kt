package me.gm.cleaner.plugin.ui.main

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Rule
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Web
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.BuildConfig
import me.gm.cleaner.plugin.R
import me.gm.cleaner.plugin.dao.RootPreferences
import me.gm.cleaner.plugin.model.ModuleActivationState
import me.gm.cleaner.plugin.ui.components.StatusBadge
import me.gm.cleaner.plugin.ui.components.StatusBadgeTone
import me.gm.cleaner.plugin.ui.module.BinderViewModel
import me.gm.cleaner.plugin.ui.navigation.AppNavHost
import me.gm.cleaner.plugin.ui.navigation.AppRoute
import me.gm.cleaner.plugin.ui.navigation.topLevelDestinations
import me.gm.cleaner.plugin.util.ModuleActivationStore

private fun mapOldDestinationIdToRoute(id: Int): Any? =
    when (id) {
        R.id.applist_fragment -> AppRoute.AppList
        R.id.templates_fragment -> AppRoute.Templates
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

val drawerItems =
    listOf(
        DrawerItem(AppRoute.AppList, R.string.app_management, Icons.Outlined.Web, section = R.string.module),
        DrawerItem(AppRoute.Templates, R.string.template_management_title, Icons.AutoMirrored.Filled.Rule, section = R.string.module),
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
    val binderViewModel: BinderViewModel =
        androidx.hilt.navigation.compose
            .hiltViewModel()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    val isTopLevel =
        currentDestination?.hierarchy?.any { dest ->
            topLevelDestinations.any { route ->
                dest.hasRoute(route::class)
            }
        } == true

    val startDestination =
        remember {
            mapOldDestinationIdToRoute(RootPreferences.startDestination) ?: AppRoute.AppList
        }

    ModalNavigationDrawer(
        gesturesEnabled = isTopLevel,
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.widthIn(max = 280.dp),
            ) {
                DrawerHeader(binderViewModel = binderViewModel)
                var lastSection: Int? = null
                drawerItems.forEach { item ->
                    if (item.section != null && item.section != lastSection) {
                        lastSection = item.section
                        Text(
                            text = stringResource(item.section),
                            modifier =
                                Modifier.padding(
                                    start = 24.dp,
                                    end = 24.dp,
                                    top = 8.dp,
                                    bottom = 4.dp,
                                ),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    val selected =
                        currentDestination?.hierarchy?.any {
                            it.hasRoute(item.route::class)
                        } == true
                    NavigationDrawerItem(
                        icon = {
                            androidx.compose.material3.Icon(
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
                            RootPreferences.startDestination =
                                when (item.route) {
                                    AppRoute.AppList -> R.id.applist_fragment
                                    AppRoute.Templates -> R.id.templates_fragment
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
        AppNavHost(
            navController = navController,
            modifier = Modifier.fillMaxSize(),
            startDestination = startDestination,
            binderViewModel = binderViewModel,
            onOpenDrawer = { scope.launch { drawerState.open() } },
        )
    }
}

@Composable
private fun DrawerHeader(
    binderViewModel: BinderViewModel =
        androidx.hilt.navigation.compose
            .hiltViewModel(),
) {
    var activationState by remember { mutableStateOf(ModuleActivationState.NotActive) }
    var moduleVersion by remember { mutableStateOf(0) }
    var isRefreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val moduleActivatedMessage = stringResource(R.string.module_activated)
    var pollingJob by remember { mutableStateOf<Job?>(null) }
    val frameworkConnected by ModuleActivationStore.frameworkConnected.collectAsStateWithLifecycle()

    suspend fun refreshActivationState() {
        isRefreshing = true
        val (frameworkActive, scopeActive, remoteVersion) =
            withContext(Dispatchers.IO) {
                val frameworkActive = ModuleActivationStore.frameworkConnected.value
                binderViewModel.refreshBinder()
                val scopeActive = binderViewModel.pingBinder()
                Triple(
                    frameworkActive,
                    scopeActive,
                    if (scopeActive) binderViewModel.moduleVersion else 0,
                )
            }
        activationState =
            ModuleActivationState.resolve(
                frameworkActive,
                scopeActive,
                remoteVersion,
                BuildConfig.VERSION_CODE,
            )
        moduleVersion = remoteVersion
        isRefreshing = false
    }

    fun startPolling() {
        if (activationState != ModuleActivationState.ScopeRestartRequired || pollingJob?.isActive == true) {
            return
        }
        pollingJob =
            scope.launch {
                while (activationState == ModuleActivationState.ScopeRestartRequired) {
                    val remoteVersion =
                        withContext(Dispatchers.IO) {
                            binderViewModel.refreshBinder()
                            if (binderViewModel.pingBinder()) binderViewModel.moduleVersion else 0
                        }
                    if (remoteVersion == BuildConfig.VERSION_CODE) {
                        activationState = ModuleActivationState.Active
                        moduleVersion = remoteVersion
                        Toast
                            .makeText(
                                context,
                                moduleActivatedMessage,
                                Toast.LENGTH_SHORT,
                            ).show()
                        break
                    }
                    delay(500)
                }
                pollingJob = null
            }
    }

    androidx.compose.runtime.LaunchedEffect(binderViewModel, frameworkConnected) {
        refreshActivationState()
        if (activationState == ModuleActivationState.ScopeRestartRequired) {
            startPolling()
        }
    }

    DisposableEffect(binderViewModel) {
        onDispose {
            pollingJob?.cancel()
            pollingJob = null
        }
    }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 20.dp),
    ) {
        Image(
            painter =
                rememberDrawablePainter(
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
        val statusText =
            when (activationState) {
                ModuleActivationState.NotActive -> stringResource(R.string.not_active)
                ModuleActivationState.ScopeRestartRequired -> stringResource(R.string.active_pending_scope_restart)
                ModuleActivationState.Active -> stringResource(R.string.active)
            }
        val statusIcon =
            when (activationState) {
                ModuleActivationState.NotActive -> Icons.Default.WarningAmber
                ModuleActivationState.ScopeRestartRequired -> Icons.Default.Info
                ModuleActivationState.Active -> Icons.Default.CheckCircle
            }
        val statusTone =
            when (activationState) {
                ModuleActivationState.NotActive -> StatusBadgeTone.Negative
                ModuleActivationState.ScopeRestartRequired -> StatusBadgeTone.Warning
                ModuleActivationState.Active -> StatusBadgeTone.Positive
            }
        StatusBadge(
            text = statusText,
            icon = statusIcon,
            tone = statusTone,
            onClick = {
                if (!isRefreshing) {
                    scope.launch { refreshActivationState() }
                }
                if (activationState == ModuleActivationState.ScopeRestartRequired &&
                    pollingJob?.isActive != true
                ) {
                    startPolling()
                }
            },
        )
        val hintText =
            when (activationState) {
                ModuleActivationState.NotActive -> stringResource(R.string.guide_active)
                ModuleActivationState.ScopeRestartRequired -> stringResource(R.string.restart_scope_hint)
                ModuleActivationState.Active -> null
            }
        if (hintText != null) {
            val hintContainerColor =
                when (activationState) {
                    ModuleActivationState.NotActive -> MaterialTheme.colorScheme.errorContainer
                    ModuleActivationState.ScopeRestartRequired -> MaterialTheme.colorScheme.tertiaryContainer
                    ModuleActivationState.Active -> MaterialTheme.colorScheme.surface
                }
            val hintContentColor =
                when (activationState) {
                    ModuleActivationState.NotActive -> MaterialTheme.colorScheme.onErrorContainer
                    ModuleActivationState.ScopeRestartRequired -> MaterialTheme.colorScheme.onTertiaryContainer
                    ModuleActivationState.Active -> MaterialTheme.colorScheme.onSurface
                }
            Spacer(modifier = Modifier.size(10.dp))
            Card(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (activationState == ModuleActivationState.ScopeRestartRequired &&
                                pollingJob?.isActive != true
                            ) {
                                startPolling()
                            }
                        },
                colors =
                    CardDefaults.cardColors(
                        containerColor = hintContainerColor,
                        contentColor = hintContentColor,
                    ),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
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
        if (moduleVersion > 0) {
            Spacer(modifier = Modifier.size(10.dp))
            Text(
                text = stringResource(R.string.module_version, moduleVersion),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp))
}
