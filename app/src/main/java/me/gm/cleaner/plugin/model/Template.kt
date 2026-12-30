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

package me.gm.cleaner.plugin.model

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.gm.cleaner.plugin.xposed.util.FileUtils
import me.gm.cleaner.plugin.xposed.util.MimeUtils
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class Template(
    @SerialName("template_name") val templateName: String,
    @SerialName("hook_operation") val hookOperation: List<String>,
    @SerialName("apply_to_app") val applyToApp: List<String>? = null,
    @SerialName("permitted_media_types") val permittedMediaTypes: List<Int>? = null,
    @SerialName("filter_path") val filterPath: List<String>? = null,
) {
    companion object {
        @OptIn(ExperimentalSerializationApi::class)
        internal val JSON: Json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        fun toJson(templates: List<Template>): String = JSON.encodeToString(templates)
    }
}

class Templates(json: String?) {
    private val _values = mutableListOf<Template>()
    val values: List<Template>
        get() = _values

    // Thread-safe cache for filtered templates by (operation, packageName). Every MediaProvider
    // query reads this, so a hit must stay a single map lookup: no access-order bookkeeping here.
    private val filteredCache = ConcurrentHashMap<String, List<Template>>()

    companion object {
        private const val MAX_CACHE_SIZE = 200
        private val ALL_MEDIA_TYPES = (0..6).toSet()

        internal fun restrictedPermittedMediaTypes(templates: List<Template>): Set<Int> =
            templates.asSequence()
                .map { it.permittedMediaTypes.orEmpty().toSet() }
                .filter { it.isNotEmpty() && it != ALL_MEDIA_TYPES }
                .flatten()
                .toSortedSet()
    }

    init {
        if (!json.isNullOrEmpty()) {
            val parsed = Template.JSON.decodeFromString<List<Template>?>(json)
                ?: throw IllegalArgumentException("Template document must be a JSON array")
            parsed.forEach { template ->
                require(template.templateName.isNotBlank()) { "Template name must not be blank" }
                require(template.hookOperation.isNotEmpty()) { "Template operation must not be empty" }
                require(template.hookOperation.all { it == "query" || it == "insert" }) {
                    "Unsupported template operation"
                }
                require(template.applyToApp?.none { it.isBlank() } != false) {
                    "Application package name must not be blank"
                }
                require(template.permittedMediaTypes?.all { it in ALL_MEDIA_TYPES } != false) {
                    "Unsupported media type"
                }
                require(template.filterPath?.none { it.isBlank() } != false) {
                    "Filter path must not be blank"
                }
            }
            require(parsed.map { it.templateName }.distinct().size == parsed.size) {
                "Template names must be unique"
            }
            _values.addAll(parsed)
        }
    }
    
    /**
     * Clear the cache. Should be called when templates are updated.
     */
    fun clearCache() = filteredCache.clear()

    fun getFilteredTemplates(operation: String, packageName: String): List<Template> {
        require(operation == "query" || operation == "insert") { "Unsupported operation: $operation" }
        val cacheKey = "$operation:$packageName"
        filteredCache[cacheKey]?.let { return it }
        val computed = _values.filter { template ->
            template.hookOperation.contains(operation) &&
                template.applyToApp?.contains(packageName) == true
        }
        // A bounded cache is enough: the key set is (operation x installed package), and dropping all
        // entries at the limit costs one extra filter pass per package instead of an O(n) queue walk
        // on every query.
        if (filteredCache.size >= MAX_CACHE_SIZE) filteredCache.clear()
        filteredCache[cacheKey] = computed
        return computed
    }

    fun shouldIntercept(
        templates: List<Template>,
        data: String?,
        mimeType: String?,
    ): Boolean {
        val permittedTypes = restrictedPermittedMediaTypes(templates)
        val mediaTypeRejected = mimeType != null && permittedTypes.isNotEmpty() &&
            MimeUtils.resolveMediaType(mimeType) !in permittedTypes
        val pathRejected = data != null && templates.asSequence()
            .flatMap { it.filterPath.orEmpty().asSequence() }
            .any { FileUtils.contains(it, data) }
        return mediaTypeRejected || pathRejected
    }
}
