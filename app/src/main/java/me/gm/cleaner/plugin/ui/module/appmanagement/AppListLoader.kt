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

package me.gm.cleaner.plugin.ui.module.appmanagement

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.gm.cleaner.plugin.model.Templates
import me.gm.cleaner.plugin.ui.module.BinderViewModel

class AppListLoader(private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default) {

    private fun fetchRuleCount(templates: Templates): Map<String, Int> {
        val map = mutableMapOf<String, Int>()
        templates.values.forEach { templateName ->
            templateName.applyToApp?.forEach { packageName ->
                map[packageName] = map.getOrDefault(packageName, 0) + 1
            }
        }
        return map
    }

    suspend fun load(
        binderViewModel: BinderViewModel, pm: PackageManager, l: ProgressListener?
    ): List<AppListModel> = load(
        readTemplateSp = binderViewModel::readTemplateSp,
        getInstalledPackages = { flags -> binderViewModel.getInstalledPackages(flags) },
        getApplicationLabel = { pi ->
            pi.applicationInfo?.let { pm.getApplicationLabel(it).toString() } ?: pi.packageName
        },
        l = l,
    )

    internal suspend fun load(
        readTemplateSp: () -> String?,
        getInstalledPackages: (flags: Int) -> List<PackageInfo>,
        getApplicationLabel: (PackageInfo) -> String,
        l: ProgressListener?,
    ): List<AppListModel> = withContext(defaultDispatcher) {
        val packageNameToRuleCount =
            fetchRuleCount(Templates(readTemplateSp()))
        val installedPackages = getInstalledPackages(0)
        val size = installedPackages.size
        var count = 0
        var lastProgress = 0
        installedPackages.map { pi ->
            ensureActive()
            val progress = 100 * (++count) / size
            if (progress > lastProgress) {
                lastProgress = progress
                l?.onProgress(progress)
            }
            AppListModel(
                pi,
                getApplicationLabel(pi),
                packageNameToRuleCount.getOrDefault(pi.packageName, 0),
            )
        }
    }

    suspend fun update(old: List<AppListModel>, binderViewModel: BinderViewModel) =
        withContext(defaultDispatcher) {
            val packageNameToRuleCount =
                fetchRuleCount(Templates(binderViewModel.readTemplateSp()))
            old.map {
                it.copy(
                    ruleCount = packageNameToRuleCount.getOrDefault(it.packageInfo.packageName, 0)
                )
            }
        }

    interface ProgressListener {
        fun onProgress(progress: Int)
    }
}
