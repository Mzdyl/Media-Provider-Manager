package me.gm.cleaner.plugin.ui.navigation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.SparseArray
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.model.SpIdentifiers
import me.gm.cleaner.plugin.model.Template
import me.gm.cleaner.plugin.R
import me.gm.cleaner.plugin.model.Templates
import me.gm.cleaner.plugin.ui.module.BinderViewModel
import me.gm.cleaner.plugin.ui.screens.about.AboutScreen
import me.gm.cleaner.plugin.ui.screens.appdetail.AppDetailScreen
import me.gm.cleaner.plugin.ui.screens.applist.AppListScreen
import me.gm.cleaner.plugin.ui.screens.createtemplate.CreateTemplateScreen
import me.gm.cleaner.plugin.ui.screens.settings.BackupResult
import me.gm.cleaner.plugin.ui.screens.settings.SettingsScreen
import me.gm.cleaner.plugin.ui.screens.settings.evaluateBackup
import me.gm.cleaner.plugin.ui.screens.settings.evaluateRestore
import me.gm.cleaner.plugin.ui.screens.templates.TemplatesScreen
import me.gm.cleaner.plugin.ui.screens.templates.buildDuplicateTemplateName
import me.gm.cleaner.plugin.ui.screens.usagerecord.UsageRecordScreen
import me.gm.cleaner.plugin.util.collatorComparator

@Composable
fun AppNavHost(
    navController: NavHostController,
    modifier: Modifier = Modifier,
    startDestination: Any = AppRoute.AppList,
    onOpenDrawer: () -> Unit,
    binderViewModel: BinderViewModel = hiltViewModel(),
) {
    val connectionGeneration by binderViewModel.connectionGeneration.collectAsStateWithLifecycle()
    val isModuleConnected by binderViewModel.isConnected.collectAsStateWithLifecycle()

    // Non-blocking initialization & reload on binder reconnect
    LaunchedEffect(binderViewModel, connectionGeneration) {
        withContext(Dispatchers.IO) {
            if (binderViewModel.pingBinder()) {
                binderViewModel.readTemplateSp()
                binderViewModel.readRootSp()
            }
        }
    }

    val sparseArray by binderViewModel.remoteSpCacheLiveData.observeAsState(SparseArray())
    val templateJson = sparseArray.get(SpIdentifiers.TEMPLATE_PREFERENCES)
    val rootSpJson = sparseArray.get(SpIdentifiers.ROOT_PREFERENCES)
    val templateList: List<Template> = remember(templateJson) {
        runCatching {
            Templates(templateJson).values.sortedWith(collatorComparator { it.templateName })
        }.getOrDefault(emptyList())
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
    ) {
        composable<AppRoute.AppList> {
            AppListScreen(
                binderViewModel = binderViewModel,
                onOpenDrawer = onOpenDrawer,
                onAppClick = { pkg, label ->
                    navController.navigate(AppRoute.AppDetail(packageName = pkg, label = label))
                },
            )
        }
        composable<AppRoute.AppDetail> { backStackEntry ->
            val route = backStackEntry.toRoute<AppRoute.AppDetail>()
            AppDetailScreen(
                packageName = route.packageName,
                label = route.label,
                templates = templateList,
                onNavigateBack = { navController.popBackStack() },
                onCreateTemplate = {
                    navController.navigate(
                        AppRoute.CreateTemplate(
                            templateName = route.label ?: route.packageName,
                            packageNames = listOf(route.packageName),
                        )
                    )
                },
                onEditTemplate = { template ->
                    navController.navigate(
                        AppRoute.CreateTemplate(
                            originalTemplateName = template.templateName,
                            templateName = template.templateName,
                            hookOperation = template.hookOperation,
                            packageNames = template.applyToApp,
                            permittedMediaTypes = template.permittedMediaTypes?.map { it.toString() },
                            filterPaths = template.filterPath,
                        )
                    )
                },
                binderViewModel = binderViewModel,
            )
        }
        composable<AppRoute.UsageRecord> {
            UsageRecordScreen(
                binderViewModel = binderViewModel,
                onOpenDrawer = onOpenDrawer,
            )
        }
        composable<AppRoute.Settings> {
            val context = LocalContext.current
            SettingsScreen(
                rootSpJson = rootSpJson,
                isModuleConnected = isModuleConnected,
                onRefreshConnection = {
                    withContext(Dispatchers.IO) {
                        binderViewModel.refreshAndReload()
                    }
                },
                onOpenDrawer = onOpenDrawer,
                onTemplatesClick = {
                    navController.navigate(AppRoute.Templates) {
                        launchSingleTop = true
                    }
                },
                onBackup = {
                    val result = withContext(Dispatchers.IO) {
                        evaluateBackup(
                            isConnected = binderViewModel.pingBinder(),
                            readTemplates = { binderViewModel.readTemplateSp() },
                        )
                    }
                    if (result is BackupResult.Success) {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("MediaProviderManagerRules", result.json)
                        clipboard.setPrimaryClip(clip)
                    }
                    result
                },
                onRootSettingsChange = { newJson ->
                    withContext(Dispatchers.IO) {
                        binderViewModel.writeRootSp(newJson)
                    }
                },
                onTemplateRestore = { clipboardText ->
                    withContext(Dispatchers.IO) {
                        evaluateRestore(
                            isConnected = binderViewModel.pingBinder(),
                            clipboardText = clipboardText,
                            writeTemplates = { validJson ->
                                binderViewModel.writeSpResult(
                                    SpIdentifiers.TEMPLATE_PREFERENCES,
                                    validJson,
                                    force = true,
                                )
                            },
                        )
                    }
                },
            )
        }
        composable<AppRoute.Templates> {
            val resources = LocalResources.current
            TemplatesScreen(
                templates = templateList,
                binderViewModel = binderViewModel,
                onOpenDrawer = onOpenDrawer,
                onCreateTemplate = { navController.navigate(AppRoute.CreateTemplate()) },
                onDeleteTemplate = { template ->
                    withContext(Dispatchers.IO) {
                        binderViewModel.updateTemplatesResult { current ->
                            current.filterNot { it.templateName == template.templateName }
                        }
                    }
                },
                onEditTemplate = { template ->
                    navController.navigate(
                        AppRoute.CreateTemplate(
                            originalTemplateName = template.templateName,
                            templateName = template.templateName,
                            hookOperation = template.hookOperation,
                            packageNames = template.applyToApp,
                            permittedMediaTypes = template.permittedMediaTypes?.map { it.toString() },
                            filterPaths = template.filterPath,
                        )
                    )
                },
                onDuplicateTemplate = { template ->
                    val duplicateName = buildDuplicateTemplateName(
                        baseName = template.templateName,
                        existingNames = templateList.map { it.templateName }.toSet(),
                        copyFormat = { name -> resources.getString(R.string.duplicate_template_name, name) },
                        numberedCopyFormat = { name, index ->
                            resources.getString(R.string.duplicate_template_name_numbered, name, index)
                        },
                    )
                    navController.navigate(
                        AppRoute.CreateTemplate(
                            originalTemplateName = null,
                            templateName = duplicateName,
                            hookOperation = template.hookOperation,
                            packageNames = template.applyToApp,
                            permittedMediaTypes = template.permittedMediaTypes?.map { it.toString() },
                            filterPaths = template.filterPath,
                        )
                    )
                },
            )
        }
        composable<AppRoute.CreateTemplate> { backStackEntry ->
            val route = backStackEntry.toRoute<AppRoute.CreateTemplate>()
            CreateTemplateScreen(
                originalTemplateName = route.originalTemplateName,
                templateName = route.templateName,
                hookOperation = route.hookOperation,
                packageNames = route.packageNames,
                permittedMediaTypes = route.permittedMediaTypes,
                filterPaths = route.filterPaths,
                onNavigateBack = { navController.popBackStack() },
                binderViewModel = binderViewModel,
            )
        }
        composable<AppRoute.About> {
            AboutScreen(onOpenDrawer = onOpenDrawer)
        }
    }
}
