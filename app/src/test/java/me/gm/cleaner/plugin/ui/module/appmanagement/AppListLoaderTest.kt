package me.gm.cleaner.plugin.ui.module.appmanagement

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppListLoaderTest {

    private fun packageInfo(packageName: String, lastUpdateTime: Long = 0L): PackageInfo =
        PackageInfo().apply {
            this.packageName = packageName
            this.lastUpdateTime = lastUpdateTime
        }

    @Test
    fun loadPassesZeroFlagsAndPopulatesModels() = runBlocking {
        val loader = AppListLoader(Dispatchers.Unconfined)
        val capturedFlags = mutableListOf<Int>()
        val packages = listOf(
            packageInfo("com.example.alpha", lastUpdateTime = 1000L),
            packageInfo("com.example.beta", lastUpdateTime = 2000L),
        )
        val templatesJson = """
            [
                {"template_name":"t1","hook_operation":["query"],"apply_to_app":["com.example.alpha","com.example.beta"]},
                {"template_name":"t2","hook_operation":["insert"],"apply_to_app":["com.example.alpha"]}
            ]
        """.trimIndent()

        val result = loader.load(
            readTemplateSp = { templatesJson },
            getInstalledPackages = { flags ->
                capturedFlags += flags
                packages
            },
            getApplicationLabel = { pi ->
                if (pi.packageName == "com.example.alpha") "Alpha" else pi.packageName
            },
            l = null,
        )

        assertEquals(listOf(0), capturedFlags)
        assertNotEquals(PackageManager.GET_PERMISSIONS, capturedFlags.single())
        assertEquals(2, result.size)
        assertEquals("com.example.alpha", result[0].packageInfo.packageName)
        assertEquals("Alpha", result[0].label)
        assertEquals(2, result[0].ruleCount)
        assertEquals("com.example.beta", result[1].packageInfo.packageName)
        assertEquals("com.example.beta", result[1].label)
        assertEquals(1, result[1].ruleCount)
    }

    @Test
    fun loadEmitsProgressOnlyWhenIntegerPercentageIncreases() = runBlocking {
        val loader = AppListLoader(Dispatchers.Unconfined)
        val packages = (1..300).map { index ->
            packageInfo("com.example.app$index")
        }
        val reportedProgress = mutableListOf<Int>()

        loader.load(
            readTemplateSp = { null },
            getInstalledPackages = { packages },
            getApplicationLabel = { it.packageName },
            l = object : AppListLoader.ProgressListener {
                override fun onProgress(progress: Int) {
                    reportedProgress += progress
                }
            },
        )

        assertEquals((1..100).toList(), reportedProgress)
    }

    @Test
    fun loadWithEmptyPackageListEmitsNoProgress() = runBlocking {
        val loader = AppListLoader(Dispatchers.Unconfined)
        val reportedProgress = mutableListOf<Int>()

        val result = loader.load(
            readTemplateSp = { null },
            getInstalledPackages = { emptyList() },
            getApplicationLabel = { it.packageName },
            l = object : AppListLoader.ProgressListener {
                override fun onProgress(progress: Int) {
                    reportedProgress += progress
                }
            },
        )

        assertTrue(result.isEmpty())
        assertTrue(reportedProgress.isEmpty())
    }
}
