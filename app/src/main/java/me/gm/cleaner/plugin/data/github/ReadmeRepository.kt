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

package me.gm.cleaner.plugin.data.github

import me.gm.cleaner.plugin.util.L
import java.io.IOException
import javax.inject.Inject

fun interface ReadmeFallbackProvider {
    fun read(assetName: String): String
}

class ReadmeRepository @Inject constructor(
    private val service: ReadmeService,
    private val fallbackProvider: ReadmeFallbackProvider,
) {

    fun getRawReadme(languageTag: String): Result<String> {
        val isZh = languageTag.startsWith("zh", ignoreCase = true)
        val remoteResult = runCatching {
            val call = if (isZh) {
                service.zh
            } else {
                service.en
            }
            val response = call.execute()
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code()}")
            }
            response.body()?.takeIf { it.isNotBlank() }
                ?: throw IOException("Empty response body (HTTP ${response.code()})")
        }
        if (remoteResult.isSuccess) {
            return remoteResult
        }
        remoteResult.exceptionOrNull()?.let { remoteError ->
            L.w(
                "ReadmeRepository",
                "Remote README fetch failed (${remoteError.javaClass.simpleName}: ${remoteError.message}); falling back to bundled asset",
            )
        }
        val assetName = if (isZh) ASSET_ZH else ASSET_EN
        return runCatching {
            fallbackProvider.read(assetName)
        }.recoverCatching { fallbackError ->
            val remoteError = remoteResult.exceptionOrNull()
            if (remoteError != null) {
                remoteError.addSuppressed(fallbackError)
                throw remoteError
            }
            throw fallbackError
        }
    }

    companion object {
        internal const val ASSET_EN = "README.md"
        internal const val ASSET_ZH = "README_zh-CN.md"
    }
}
