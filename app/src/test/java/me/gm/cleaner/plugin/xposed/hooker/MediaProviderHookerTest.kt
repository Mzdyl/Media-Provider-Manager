package me.gm.cleaner.plugin.xposed.hooker

import com.android.providers.media.MediaProvider
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Chain
import me.gm.cleaner.plugin.recording.RecordBuffer
import me.gm.cleaner.plugin.recording.RecordWriter
import me.gm.cleaner.plugin.util.L
import me.gm.cleaner.plugin.xposed.ManagerService
import me.gm.cleaner.plugin.xposed.util.Reflection
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import sun.misc.Unsafe
import java.lang.management.ManagementFactory
import java.lang.reflect.Method
import java.lang.reflect.Proxy

class MediaProviderHookerTest {
    private val hooker = object : MediaProviderHooker {}
    private val loggedMessages = mutableListOf<Triple<Int, String, Throwable?>>()

    private class CountingIdentity(private val packageName: String) {
        var calls = 0
            private set

        @Suppress("unused")
        private fun getPackageName(): String {
            calls++
            return packageName
        }
    }

    private open class ParentIdentity(private val pkg: String) {
        @Suppress("unused")
        protected fun getPackageName(): String = pkg
    }

    private class ChildIdentity(pkg: String) : ParentIdentity(pkg)

    private class FailingIdentity(private val error: RuntimeException) {
        @Suppress("unused")
        fun getPackageName(): String = throw error
    }

    private class MissingMethodIdentity

    private class SubMediaProvider(identity: Any?) : MediaProvider(identity)

    private class ProviderWithoutField

    private class CountingToStringArg {
        var toStringCalls = 0
            private set

        override fun toString(): String {
            toStringCalls++
            return "CountingToStringArg"
        }
    }

    private class FakeChain(
        private val method: Method,
        private val receiver: Any,
        private val argList: List<Any?>,
        private val proceedResult: Any? = "proceeded",
    ) : Chain {
        var proceedCalls = 0
            private set

        override fun getExecutable() = method
        override fun getThisObject(): Any = receiver
        override fun getArgs(): List<Any?> = argList
        override fun getArg(index: Int): Any? = argList[index]
        override fun proceed(): Any? {
            proceedCalls++
            return proceedResult
        }

        override fun proceed(arguments: Array<Any?>): Any? = proceed()
        override fun proceedWith(receiver: Any): Any? = proceed()
        override fun proceedWith(receiver: Any, arguments: Array<Any?>): Any? = proceed()
    }

    @Before
    fun setUp() {
        MediaProviderHooker.clearCachesForTest()
        loggedMessages.clear()
        L.debugOverride = false
        L.frameworkLogger = { priority, message, throwable ->
            loggedMessages += Triple(priority, message, throwable)
        }
    }

    @After
    fun tearDown() {
        L.frameworkLogger = null
        L.debugOverride = null
        MediaProviderHooker.clearCachesForTest()
    }

    @Test
    fun resolveNonSystemCallingPackageResolvesOnceAndFiltersSystemAndEmpty() {
        val queryMethod = MediaProvider::class.java.getDeclaredMethod(
            "query", Any::class.java, Any::class.java, Any::class.java, Any::class.java
        )

        val appIdentity = CountingIdentity("com.example.gallery")
        val appChain = FakeChain(queryMethod, MediaProvider(appIdentity), listOf(null, null, null, null))
        with(hooker) {
            assertEquals("com.example.gallery", appChain.resolveNonSystemCallingPackage())
        }
        assertEquals(1, appIdentity.calls)

        for (systemPkg in MediaTables.SYSTEM_CALLING_PACKAGES) {
            val sysIdentity = CountingIdentity(systemPkg)
            val sysChain = FakeChain(queryMethod, MediaProvider(sysIdentity), listOf(null, null, null, null))
            with(hooker) {
                assertNull(sysChain.resolveNonSystemCallingPackage())
            }
            assertEquals(1, sysIdentity.calls)
        }

        val emptyIdentity = CountingIdentity("")
        val emptyChain = FakeChain(queryMethod, MediaProvider(emptyIdentity), listOf(null, null, null, null))
        with(hooker) {
            assertNull(emptyChain.resolveNonSystemCallingPackage())
        }
        assertEquals(1, emptyIdentity.calls)
    }

    @Test
    fun cachesFieldAndMethodHandlesAcrossInheritedTypes() {
        val queryMethod = MediaProvider::class.java.getDeclaredMethod(
            "query", Any::class.java, Any::class.java, Any::class.java, Any::class.java
        )
        val provider = SubMediaProvider(ChildIdentity("com.example.inherited"))
        val chain = FakeChain(queryMethod, provider, listOf(null, null, null, null))

        with(hooker) {
            assertEquals("com.example.inherited", chain.resolveNonSystemCallingPackage())
            assertEquals("com.example.inherited", chain.resolveNonSystemCallingPackage())
        }
        assertEquals(1, MediaProviderHooker.callingIdentityCacheSizeForTest())
        assertEquals(1, MediaProviderHooker.packageNameCacheSizeForTest())
    }

    @Test
    fun cachesRemainBoundedUnderClassChurn() {
        val queryMethod = MediaProvider::class.java.getDeclaredMethod(
            "query", Any::class.java, Any::class.java, Any::class.java, Any::class.java
        )
        val provider = MediaProvider(CountingIdentity("com.example.app"))
        val loader = object : ClassLoader(javaClass.classLoader) {
            fun defineSubProvider(index: Int): Class<*> {
                val bytes = buildEmptySubclassBytes(
                    className = "com/android/providers/media/DynamicProvider$index",
                    superName = "com/android/providers/media/MediaProvider",
                )
                return defineClass("com.android.providers.media.DynamicProvider$index", bytes, 0, bytes.size)
            }
        }
        val ctorField = MediaProvider::class.java.getDeclaredField("mCallingIdentity").apply { isAccessible = true }
        val tl = ctorField.get(provider)
        val unsafe = unsafe()

        repeat(260) { index ->
            val cls = loader.defineSubProvider(index)
            val instance = unsafe.allocateInstance(cls)
            ctorField.set(instance, tl)
            val chain = FakeChain(queryMethod, instance, listOf(null, null, null, null))
            with(hooker) {
                assertEquals("com.example.app", chain.resolveNonSystemCallingPackage())
            }
            assertTrue(
                "Cache exceeded bound: ${MediaProviderHooker.callingIdentityCacheSizeForTest()}",
                MediaProviderHooker.callingIdentityCacheSizeForTest() <= 256,
            )
        }
    }

    @Test
    fun missingFieldNullIdentityMissingMethodAndExceptionsLogAndReturnFallback() {
        val queryMethod = MediaProvider::class.java.getDeclaredMethod(
            "query", Any::class.java, Any::class.java, Any::class.java, Any::class.java
        )

        val missingFieldChain = FakeChain(queryMethod, ProviderWithoutField(), listOf(null, null, null, null))
        with(hooker) {
            assertEquals("", missingFieldChain.callingPackage)
            assertNull(missingFieldChain.resolveNonSystemCallingPackage())
        }
        assertTrue(loggedMessages.any { it.second.contains("mCallingIdentity field not found") })

        loggedMessages.clear()
        val nullIdentityChain = FakeChain(queryMethod, MediaProvider(null), listOf(null, null, null, null))
        with(hooker) {
            assertEquals("", nullIdentityChain.callingPackage)
            assertNull(nullIdentityChain.resolveNonSystemCallingPackage())
        }
        assertTrue(loggedMessages.any { it.second.contains("mCallingIdentity ThreadLocal.get() returned null") })

        loggedMessages.clear()
        val missingMethodChain = FakeChain(queryMethod, MediaProvider(MissingMethodIdentity()), listOf(null, null, null, null))
        with(hooker) {
            assertEquals("", missingMethodChain.callingPackage)
            assertNull(missingMethodChain.resolveNonSystemCallingPackage())
        }
        assertTrue(loggedMessages.any { it.second.contains("Unexpected error resolving callingPackage") })

        loggedMessages.clear()
        val boom = IllegalStateException("boom")
        val failingChain = FakeChain(queryMethod, MediaProvider(FailingIdentity(boom)), listOf(null, null, null, null))
        with(hooker) {
            assertEquals("", failingChain.callingPackage)
        }
        assertTrue(loggedMessages.any { it.third === boom })
    }

    @Test
    fun queryHookerResolvesCallerOnceAndExtractsProjectionLazily() {
        val queryMethod = MediaProvider::class.java.getDeclaredMethod(
            "query", Any::class.java, Any::class.java, Any::class.java, Any::class.java
        )
        val identity = CountingIdentity("com.example.gallery")
        val provider = MediaProvider(identity)
        val service = allocateManagerService(recordingEnabled = false)
        val framework = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(XposedInterface::class.java),
        ) { _, _, _ -> error("Unexpected framework call") } as XposedInterface
        val queryHooker = QueryHooker(service, framework)

        val projectionArg = arrayOf<Any?>("_id", "_data", 123, null)
        val chain = FakeChain(queryMethod, provider, listOf(null, projectionArg, null, null))
        assertEquals("proceeded", queryHooker.intercept(chain))
        assertEquals(1, identity.calls)
        assertEquals(1, chain.proceedCalls)

        assertNull(QueryHooker.extractProjection(null))
        assertNull(QueryHooker.extractProjection("not-an-array"))
        assertArrayEquals(arrayOf("_id", "_data"), QueryHooker.extractProjection(projectionArg))
    }

    @Test
    fun insertHookerResolvesCallerOnceAndSkipsDebugFormattingWhenNotDebug() {
        val insertMethod = MediaProvider::class.java.getDeclaredMethod(
            "insertFile",
            Any::class.java, Any::class.java, Any::class.java,
            Any::class.java, Any::class.java, Any::class.java,
        )
        val service = allocateManagerService(recordingEnabled = false)
        val insertHooker = InsertHooker(service)

        // Release mode (L.isDebug == false): zero arg.toString() calls and single caller lookup.
        L.debugOverride = false
        val releaseIdentity = CountingIdentity("com.example.camera")
        val releaseArg = CountingToStringArg()
        val releaseChain = FakeChain(
            insertMethod,
            MediaProvider(releaseIdentity),
            listOf(releaseArg, "not-an-int", "not-an-int", null, null, null),
        )
        assertEquals("proceeded", insertHooker.intercept(releaseChain))
        assertEquals(1, releaseIdentity.calls)
        assertEquals(0, releaseArg.toStringCalls)
        assertEquals(0, loggedMessages.size)

        // Debug mode (L.isDebug == true): argument formatting runs as expected.
        L.debugOverride = true
        val debugIdentity = CountingIdentity("com.example.camera")
        val debugArg = CountingToStringArg()
        val debugChain = FakeChain(
            insertMethod,
            MediaProvider(debugIdentity),
            listOf(debugArg, "not-an-int", "not-an-int", null, null, null),
        )
        assertEquals("proceeded", insertHooker.intercept(debugChain))
        assertEquals(1, debugIdentity.calls)
        assertEquals(1, debugArg.toStringCalls)
        assertTrue(loggedMessages.any { it.second.contains("insertFile called") })
    }

    @Test
    fun deleteHookerResolvesCallerOnceAndLazyDlogEvaluatesOnlyInDebug() {
        val deleteMethod = MediaProvider::class.java.getDeclaredMethod(
            "deleteInternal", Any::class.java, Any::class.java
        )

        // Recording disabled: exits before caller reflection.
        val disabledIdentity = CountingIdentity("com.example.files")
        val disabledHooker = DeleteHooker(allocateManagerService(recordingEnabled = false))
        val disabledChain = FakeChain(deleteMethod, MediaProvider(disabledIdentity), listOf(null, null))
        assertEquals("proceeded", disabledHooker.intercept(disabledChain))
        assertEquals(0, disabledIdentity.calls)

        // Recording enabled: resolves caller identity exactly once.
        val enabledIdentity = CountingIdentity("com.example.files")
        val enabledHooker = DeleteHooker(allocateManagerService(recordingEnabled = true))
        val enabledChain = FakeChain(deleteMethod, MediaProvider(enabledIdentity), listOf(null, null))
        assertEquals("proceeded", enabledHooker.intercept(enabledChain))
        assertEquals(1, enabledIdentity.calls)

        // Lazy dlog helper never evaluates lambda when L.isDebug is false.
        L.debugOverride = false
        var evaluated = 0
        enabledHooker.dlog {
            evaluated++
            "should not evaluate"
        }
        assertEquals(0, evaluated)

        L.debugOverride = true
        enabledHooker.dlog {
            evaluated++
            "should evaluate"
        }
        assertEquals(1, evaluated)
    }

    @Test
    fun benchmarkSinglePassCachedCallerResolutionReducesAllocationsAndImprovesThroughput() {
        val queryMethod = MediaProvider::class.java.getDeclaredMethod(
            "query", Any::class.java, Any::class.java, Any::class.java, Any::class.java
        )
        val identity = CountingIdentity("com.example.gallery")
        val provider = MediaProvider(identity)
        val projectionArg = arrayOf<Any?>("_id", "_data", "mime_type", "date_modified")
        val chain = FakeChain(queryMethod, provider, listOf(null, projectionArg, null, null))
        val iterations = 100_000
        val warmup = 20_000

        // Warm up both old (uncached Reflection x2 + eager projection copy) and new (cached single-pass) paths.
        repeat(warmup) {
            oldUncachedEntryPath(provider, projectionArg)
            with(hooker) { chain.resolveNonSystemCallingPackage() }
        }

        val threadBean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean

        val oldStartAlloc = threadBean?.currentThreadAllocatedBytes ?: -1L
        val oldStartNs = System.nanoTime()
        var oldSink = 0
        repeat(iterations) {
            val pkg = oldUncachedEntryPath(provider, projectionArg)
            if (pkg != null) oldSink++
        }
        val oldElapsedNs = System.nanoTime() - oldStartNs
        val oldAllocBytes = if (threadBean != null) {
            threadBean.currentThreadAllocatedBytes - oldStartAlloc
        } else {
            -1L
        }

        val newStartAlloc = threadBean?.currentThreadAllocatedBytes ?: -1L
        val newStartNs = System.nanoTime()
        var newSink = 0
        with(hooker) {
            repeat(iterations) {
                val pkg = chain.resolveNonSystemCallingPackage()
                if (pkg != null) newSink++
            }
        }
        val newElapsedNs = System.nanoTime() - newStartNs
        val newAllocBytes = if (threadBean != null) {
            threadBean.currentThreadAllocatedBytes - newStartAlloc
        } else {
            -1L
        }

        assertEquals(iterations, oldSink)
        assertEquals(iterations, newSink)

        val oldBytesPerOp = oldAllocBytes.toDouble() / iterations
        val newBytesPerOp = newAllocBytes.toDouble() / iterations
        val oldNsPerOp = oldElapsedNs.toDouble() / iterations
        val newNsPerOp = newElapsedNs.toDouble() / iterations
        println(
            "BENCHMARK MediaProviderHooker entry path ($iterations iters): " +
                "before=%.1f ns/op, %.1f B/op | after=%.1f ns/op, %.1f B/op".format(
                    oldNsPerOp, oldBytesPerOp, newNsPerOp, newBytesPerOp
                )
        )

        if (threadBean != null) {
            assertTrue(
                "Expected cached single-pass path to allocate drastically less than uncached path " +
                    "(before=$oldBytesPerOp B/op, after=$newBytesPerOp B/op)",
                newAllocBytes < oldAllocBytes / 5,
            )
            assertTrue(
                "Expected near-zero allocations per call on cached single-pass path, got $newBytesPerOp B/op",
                newBytesPerOp <= 1.0,
            )
        }
    }

    private fun oldUncachedEntryPath(provider: Any, projectionArg: Any?): String? {
        // Mirrors pre-change path: isSystemCallingPackage (Reflection x2) + eager projection copy + callingPackage (Reflection x2)
        val tl1 = Reflection.getObjectField(provider, "mCallingIdentity") as ThreadLocal<*>
        val id1 = tl1.get() ?: return null
        val pkg1 = Reflection.callMethod(id1, "getPackageName") as String
        if (pkg1 in MediaTables.SYSTEM_CALLING_PACKAGES) return null
        val projection = (projectionArg as? Array<*>)?.mapNotNull { it as? String }?.toTypedArray()
        val tl2 = Reflection.getObjectField(provider, "mCallingIdentity") as ThreadLocal<*>
        val id2 = tl2.get() ?: return null
        val pkg2 = Reflection.callMethod(id2, "getPackageName") as String
        if (pkg2.isEmpty() || projection == null) return null
        return pkg2
    }

    private fun allocateManagerService(recordingEnabled: Boolean): ManagerService {
        val unsafe = unsafe()
        val service = unsafe.allocateInstance(ManagerService::class.java) as ManagerService
        if (recordingEnabled) {
            val writer = unsafe.allocateInstance(RecordWriter::class.java) as RecordWriter
            RecordWriter::class.java.getDeclaredField("buffer").apply { isAccessible = true }
                .set(writer, RecordBuffer(true))
            RecordWriter::class.java.getDeclaredField("ready").apply { isAccessible = true }
                .setBoolean(writer, true)
            RecordWriter::class.java.getDeclaredField("writable").apply { isAccessible = true }
                .setBoolean(writer, true)
            RecordWriter::class.java.getDeclaredField("closed").apply { isAccessible = true }
                .setBoolean(writer, false)
            ManagerService::class.java.getDeclaredField("recordWriter").apply { isAccessible = true }
                .set(service, writer)
        }
        return service
    }

    private fun unsafe(): Unsafe {
        val field = Unsafe::class.java.getDeclaredField("theUnsafe")
        field.isAccessible = true
        return field.get(null) as Unsafe
    }

    /**
     * Builds minimal valid Java 8 classfile bytes for `public class <className> extends <superName> {}`.
     */
    private fun buildEmptySubclassBytes(className: String, superName: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val data = java.io.DataOutputStream(out)
        data.writeInt(0xCAFEBABE.toInt())
        data.writeShort(0) // minor
        data.writeShort(52) // major (Java 8)
        data.writeShort(5) // constant_pool_count = 4 + 1
        // #1 CONSTANT_Class -> #2
        data.writeByte(7); data.writeShort(2)
        // #2 CONSTANT_Utf8 className
        data.writeByte(1); data.writeUTF(className)
        // #3 CONSTANT_Class -> #4
        data.writeByte(7); data.writeShort(4)
        // #4 CONSTANT_Utf8 superName
        data.writeByte(1); data.writeUTF(superName)
        data.writeShort(0x0021) // ACC_PUBLIC | ACC_SUPER
        data.writeShort(1) // this_class
        data.writeShort(3) // super_class
        data.writeShort(0) // interfaces_count
        data.writeShort(0) // fields_count
        data.writeShort(0) // methods_count
        data.writeShort(0) // attributes_count
        data.flush()
        return out.toByteArray()
    }
}
