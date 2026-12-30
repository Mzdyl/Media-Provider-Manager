package me.gm.cleaner.plugin.data.github

import okhttp3.MediaType
import okhttp3.Request
import okhttp3.ResponseBody
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.io.IOException

class ReadmeRepositoryTest {

    @Test
    fun getRawReadmeReturnsRemoteEnglishAndSkipsFallback() {
        var fallbackAsset: String? = null
        val repository = ReadmeRepository(
            service = FakeReadmeService(
                enCall = FakeCall { Response.success("# Remote EN") },
                zhCall = FakeCall { error("zh should not be called") },
            ),
            fallbackProvider = ReadmeFallbackProvider { assetName ->
                fallbackAsset = assetName
                "# Fallback EN"
            },
        )

        val result = repository.getRawReadme("en-US")

        assertTrue(result.isSuccess)
        assertEquals("# Remote EN", result.getOrNull())
        assertNull(fallbackAsset)
    }

    @Test
    fun getRawReadmeReturnsRemoteChineseAndSkipsFallback() {
        var fallbackAsset: String? = null
        val repository = ReadmeRepository(
            service = FakeReadmeService(
                enCall = FakeCall { error("en should not be called") },
                zhCall = FakeCall { Response.success("# Remote ZH") },
            ),
            fallbackProvider = ReadmeFallbackProvider { assetName ->
                fallbackAsset = assetName
                "# Fallback ZH"
            },
        )

        val result = repository.getRawReadme("zh-CN")

        assertTrue(result.isSuccess)
        assertEquals("# Remote ZH", result.getOrNull())
        assertNull(fallbackAsset)
    }

    @Test
    fun getRawReadmeFallsBackToEnglishAssetOnIoException() {
        var fallbackAsset: String? = null
        val repository = ReadmeRepository(
            service = FakeReadmeService(
                enCall = FakeCall { throw IOException("network unreachable") },
                zhCall = FakeCall { error("zh should not be called") },
            ),
            fallbackProvider = ReadmeFallbackProvider { assetName ->
                fallbackAsset = assetName
                "# Bundled EN"
            },
        )

        val result = repository.getRawReadme("en")

        assertTrue(result.isSuccess)
        assertEquals("# Bundled EN", result.getOrNull())
        assertEquals("README.md", fallbackAsset)
    }

    @Test
    fun getRawReadmeFallsBackToChineseAssetOnIoExceptionForZhLocales() {
        listOf("zh-CN", "zh-TW", "ZH-HK").forEach { tag ->
            var fallbackAsset: String? = null
            val repository = ReadmeRepository(
                service = FakeReadmeService(
                    enCall = FakeCall { error("en should not be called") },
                    zhCall = FakeCall { throw IOException("offline") },
                ),
                fallbackProvider = ReadmeFallbackProvider { assetName ->
                    fallbackAsset = assetName
                    "# Bundled ZH"
                },
            )

            val result = repository.getRawReadme(tag)

            assertTrue("Expected success for $tag", result.isSuccess)
            assertEquals("# Bundled ZH", result.getOrNull())
            assertEquals("README_zh-CN.md", fallbackAsset)
        }
    }

    @Test
    fun getRawReadmeFallsBackOnNon2xxHttpResponse() {
        var fallbackAsset: String? = null
        val errorBody = ResponseBody.create(MediaType.parse("text/plain"), "Gateway Timeout")
        val repository = ReadmeRepository(
            service = FakeReadmeService(
                enCall = FakeCall { Response.error(504, errorBody) },
                zhCall = FakeCall { error("zh should not be called") },
            ),
            fallbackProvider = ReadmeFallbackProvider { assetName ->
                fallbackAsset = assetName
                "# Bundled EN"
            },
        )

        val result = repository.getRawReadme("en-GB")

        assertTrue(result.isSuccess)
        assertEquals("# Bundled EN", result.getOrNull())
        assertEquals("README.md", fallbackAsset)
    }

    @Test
    fun getRawReadmeFallsBackOnNullBodyResponse() {
        var fallbackAsset: String? = null
        val repository = ReadmeRepository(
            service = FakeReadmeService(
                enCall = FakeCall { error("en should not be called") },
                zhCall = FakeCall { Response.success(null) },
            ),
            fallbackProvider = ReadmeFallbackProvider { assetName ->
                fallbackAsset = assetName
                "# Bundled ZH"
            },
        )

        val result = repository.getRawReadme("zh-CN")

        assertTrue(result.isSuccess)
        assertEquals("# Bundled ZH", result.getOrNull())
        assertEquals("README_zh-CN.md", fallbackAsset)
    }

    @Test
    fun getRawReadmePropagatesFailureWhenBothNetworkAndFallbackFail() {
        val networkError = IOException("no internet")
        val assetError = IOException("missing asset")
        val repository = ReadmeRepository(
            service = FakeReadmeService(
                enCall = FakeCall { throw networkError },
                zhCall = FakeCall { error("zh should not be called") },
            ),
            fallbackProvider = ReadmeFallbackProvider { throw assetError },
        )

        val result = repository.getRawReadme("en")

        assertTrue(result.isFailure)
        assertSame(networkError, result.exceptionOrNull())
        assertEquals(listOf(assetError), result.exceptionOrNull()?.suppressed?.toList())
    }

    @Test
    fun blankRemoteBodyFallsBackToBundledAsset() {
        val repository = ReadmeRepository(
            service = FakeReadmeService(
                enCall = FakeCall { Response.success("   ") },
                zhCall = FakeCall { Response.success("") },
            ),
            fallbackProvider = ReadmeFallbackProvider { assetName -> "fallback:$assetName" },
        )

        val enResult = repository.getRawReadme("en-US")
        val zhResult = repository.getRawReadme("zh-CN")

        assertTrue(enResult.isSuccess)
        assertEquals("fallback:README.md", enResult.getOrNull())
        assertTrue(zhResult.isSuccess)
        assertEquals("fallback:README_zh-CN.md", zhResult.getOrNull())
    }

    private class FakeReadmeService(
        private val enCall: Call<String>,
        private val zhCall: Call<String>,
    ) : ReadmeService {
        override val en: Call<String>
            get() = enCall

        override val zh: Call<String>
            get() = zhCall
    }

    private class FakeCall(
        private val executeBlock: () -> Response<String>,
    ) : Call<String> {
        private var executed = false

        override fun execute(): Response<String> {
            executed = true
            return executeBlock()
        }

        override fun enqueue(callback: Callback<String>) {
            throw UnsupportedOperationException()
        }

        override fun isExecuted(): Boolean = executed

        override fun cancel() {}

        override fun isCanceled(): Boolean = false

        override fun clone(): Call<String> = FakeCall(executeBlock)

        override fun request(): Request = Request.Builder().url("https://example.test/").build()

        override fun timeout(): Timeout = Timeout.NONE
    }
}
