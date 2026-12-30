package me.gm.cleaner.plugin.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplatesTest {
    @Test
    fun selectsTemplatesWithoutLoadingHookClassesInTheStandaloneApp() {
        val templates = Templates("""[
            {"template_name":"photos","hook_operation":["query"],"apply_to_app":["test.photos"]},
            {"template_name":"downloads","hook_operation":["insert"],"apply_to_app":["test.downloads"]}
        ]""")
        assertEquals(listOf("photos"), templates.getFilteredTemplates("query", "test.photos").map { it.templateName })
        assertEquals(listOf("downloads"), templates.getFilteredTemplates("insert", "test.downloads").map { it.templateName })
        assertTrue(templates.getFilteredTemplates("insert", "test.photos").isEmpty())
        assertTrue(templates.getFilteredTemplates("query", "test.downloads").isEmpty())
    }


    @Test
    fun parsesAndAppliesPathRules() {
        val templates = Templates(
            """[
                {
                  "template_name": "private pictures",
                  "hook_operation": ["query"],
                  "apply_to_app": ["com.example.reader"],
                  "permitted_media_types": null,
                  "filter_path": ["/storage/emulated/0/Pictures/Private"]
                }
            ]""".trimIndent(),
        )

        assertTrue(
            templates.shouldIntercept(
                templates.values,
                "/storage/emulated/0/Pictures/Private/photo.jpg",
                "image/jpeg",
            ),
        )
        assertFalse(
            templates.shouldIntercept(
                templates.values,
                "/storage/emulated/0/Pictures/Public/photo.jpg",
                "image/jpeg",
            ),
        )
    }

    @Test
    fun mediaTypeRulesFailOpenWhenMimeTypeIsUnavailable() {
        val template = Template(
            templateName = "images only",
            hookOperation = listOf("query"),
            applyToApp = listOf("com.example.reader"),
            permittedMediaTypes = listOf(1),
            filterPath = null,
        )
        val templates = Templates(null)

        assertFalse(templates.shouldIntercept(listOf(template), null, "image/jpeg"))
        assertTrue(templates.shouldIntercept(listOf(template), null, "video/mp4"))
        assertFalse(templates.shouldIntercept(listOf(template), null, null))
    }

    @Test
    fun combinesPermittedTypesAcrossTemplatesAsAUnion() {
        val images = Template(
            templateName = "images",
            hookOperation = listOf("query"),
            applyToApp = listOf("com.example.reader"),
            permittedMediaTypes = listOf(1),
            filterPath = null,
        )
        val videos = images.copy(
            templateName = "videos",
            permittedMediaTypes = listOf(3),
        )
        val templates = Templates(null)

        assertFalse(templates.shouldIntercept(listOf(images, videos), null, "image/jpeg"))
        assertFalse(templates.shouldIntercept(listOf(images, videos), null, "video/mp4"))
        assertTrue(templates.shouldIntercept(listOf(images, videos), null, "audio/mpeg"))
    }

    @Test
    fun allPermittedTypesAreNeutralWhenCombinedWithARestriction() {
        val unrestricted = Template(
            templateName = "path policy",
            hookOperation = listOf("query"),
            applyToApp = listOf("com.example.reader"),
            permittedMediaTypes = (0..6).toList(),
            filterPath = listOf("/storage/emulated/0/Private"),
        )
        val images = unrestricted.copy(
            templateName = "images",
            permittedMediaTypes = listOf(1),
            filterPath = null,
        )
        val templates = Templates(null)

        assertFalse(templates.shouldIntercept(listOf(unrestricted, images), null, "image/jpeg"))
        assertTrue(templates.shouldIntercept(listOf(unrestricted, images), null, "video/mp4"))
    }

    @Test
    fun restrictedPermittedMediaTypesReturnsSortedUnionAndIgnoresUnrestrictedTemplates() {
        assertTrue(Templates.restrictedPermittedMediaTypes(emptyList()).isEmpty())

        val unrestrictedNull = Template(
            templateName = "null types",
            hookOperation = listOf("query"),
            applyToApp = listOf("com.example.reader"),
            permittedMediaTypes = null,
            filterPath = null,
        )
        val unrestrictedEmpty = unrestrictedNull.copy(
            templateName = "empty types",
            permittedMediaTypes = emptyList(),
        )
        val unrestrictedAll = unrestrictedNull.copy(
            templateName = "all types",
            permittedMediaTypes = (0..6).toList(),
        )
        assertTrue(
            Templates.restrictedPermittedMediaTypes(
                listOf(unrestrictedNull, unrestrictedEmpty, unrestrictedAll),
            ).isEmpty(),
        )

        val highTypes = unrestrictedNull.copy(
            templateName = "high types",
            permittedMediaTypes = listOf(5, 3),
        )
        val lowTypes = unrestrictedNull.copy(
            templateName = "low types",
            permittedMediaTypes = listOf(3, 1),
        )
        val result = Templates.restrictedPermittedMediaTypes(
            listOf(unrestrictedNull, unrestrictedAll, highTypes, lowTypes, unrestrictedEmpty),
        )
        assertEquals(listOf(1, 3, 5), result.toList())
    }

    @Test
    fun rejectsDuplicateNamesAndUnsupportedOperations() {
        assertThrows(IllegalArgumentException::class.java) {
            Templates(
                """[
                    {"template_name":"same","hook_operation":["query"]},
                    {"template_name":"same","hook_operation":["insert"]}
                ]""".trimIndent(),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            Templates(
                """[
                    {"template_name":"delete rule","hook_operation":["delete"]}
                ]""".trimIndent(),
            )
        }
    }

    @Test
    fun rejectsMalformedDocuments() {
        assertThrows(RuntimeException::class.java) { Templates("not json") }
        assertThrows(IllegalArgumentException::class.java) { Templates("null") }
    }

    @Test
    fun decodesOmittedOptionalFieldsAndIgnoresUnknownKeys() {
        val templates = Templates(
            """[
                {
                  "template_name": "legacy rule",
                  "hook_operation": ["query", "insert"],
                  "unknown_flag": true,
                  "extra_metadata": {"version": 1}
                }
            ]""".trimIndent(),
        )

        assertEquals(1, templates.values.size)
        val template = templates.values.single()
        assertEquals("legacy rule", template.templateName)
        assertEquals(listOf("query", "insert"), template.hookOperation)
        assertNull(template.applyToApp)
        assertNull(template.permittedMediaTypes)
        assertNull(template.filterPath)
    }

    @Test
    fun encodesSnakeCaseKeysAndOmitsNullOptionalFieldsLikeGson() {
        val sparse = Template(
            templateName = "sparse",
            hookOperation = listOf("query"),
            applyToApp = null,
            permittedMediaTypes = null,
            filterPath = null,
        )
        val full = Template(
            templateName = "full",
            hookOperation = listOf("query", "insert"),
            applyToApp = listOf("com.example.app"),
            permittedMediaTypes = listOf(1, 3),
            filterPath = listOf("/storage/emulated/0/Pictures/Private"),
        )

        val encoded = Template.toJson(listOf(sparse, full))
        assertEquals(
            """[{"template_name":"sparse","hook_operation":["query"]},{"template_name":"full","hook_operation":["query","insert"],"apply_to_app":["com.example.app"],"permitted_media_types":[1,3],"filter_path":["/storage/emulated/0/Pictures/Private"]}]""",
            encoded,
        )
        assertEquals(listOf(sparse, full), Templates(encoded).values)
    }

    @Test
    fun decodesGsonFormattedJsonDocuments() {
        val gsonJson =
            """[{"template_name":"photos","hook_operation":["query"],"apply_to_app":["com.example.photos"],"permitted_media_types":[1],"filter_path":["/storage/emulated/0/DCIM/Private"]},{"template_name":"minimal","hook_operation":["insert"]}]"""
        val templates = Templates(gsonJson)

        assertEquals(
            listOf(
                Template(
                    templateName = "photos",
                    hookOperation = listOf("query"),
                    applyToApp = listOf("com.example.photos"),
                    permittedMediaTypes = listOf(1),
                    filterPath = listOf("/storage/emulated/0/DCIM/Private"),
                ),
                Template(
                    templateName = "minimal",
                    hookOperation = listOf("insert"),
                    applyToApp = null,
                    permittedMediaTypes = null,
                    filterPath = null,
                ),
            ),
            templates.values,
        )
        assertEquals(gsonJson, Template.toJson(templates.values))
    }
}
