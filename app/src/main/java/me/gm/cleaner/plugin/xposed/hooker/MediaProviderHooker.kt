/*
 * Copyright 2021 Green Mushroom
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *     required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package me.gm.cleaner.plugin.xposed.hooker

import android.net.Uri
import android.os.Bundle
import io.github.libxposed.api.XposedInterface.Chain
import me.gm.cleaner.plugin.xposed.util.Reflection
import me.gm.cleaner.plugin.util.L
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

interface MediaProviderHooker {
    companion object {
        private const val CACHE_LIMIT = 256
        private val queryBuilderMethods = ConcurrentHashMap<Class<*>, List<Method>>()
        private val callingIdentityFields = ConcurrentHashMap<Class<*>, Field>()
        private val packageNameMethods = ConcurrentHashMap<Class<*>, Method>()
        private val cacheLock = Any()

        private fun <K : Any, V : Any> putBounded(cache: ConcurrentHashMap<K, V>, key: K, value: V) {
            synchronized(cacheLock) {
                if (!cache.containsKey(key) && cache.size >= CACHE_LIMIT) {
                    cache.clear()
                }
                cache[key] = value
            }
        }

        /**
         * `FuseDaemon.native_is_fuse_thread()` answers for the calling thread, so one probe per
         * thread is enough. Serving binder threads are never reused as the native FUSE daemon.
         * Without this cache every media query paid a class lookup plus a reflective static call.
         */
        private val fuseThreadState = ThreadLocal<Boolean>()

        private fun resolveCallingIdentityField(providerClass: Class<*>): Field {
            callingIdentityFields[providerClass]?.let { return it }
            var current: Class<*>? = providerClass
            while (current != null) {
                try {
                    val field = current.getDeclaredField("mCallingIdentity")
                    field.isAccessible = true
                    putBounded(callingIdentityFields, providerClass, field)
                    return field
                } catch (_: NoSuchFieldException) {
                    current = current.superclass
                }
            }
            throw NoSuchFieldException("${providerClass.name}.mCallingIdentity")
        }

        private fun resolvePackageNameMethod(identityClass: Class<*>): Method {
            packageNameMethods[identityClass]?.let { return it }
            var current: Class<*>? = identityClass
            while (current != null) {
                try {
                    val method = current.getDeclaredMethod("getPackageName")
                    method.isAccessible = true
                    putBounded(packageNameMethods, identityClass, method)
                    return method
                } catch (_: NoSuchMethodException) {
                    current = current.superclass
                }
            }
            val method = try {
                identityClass.getMethod("getPackageName")
            } catch (_: NoSuchMethodException) {
                throw NoSuchMethodException("${identityClass.name}.getPackageName()")
            }
            method.isAccessible = true
            putBounded(packageNameMethods, identityClass, method)
            return method
        }

        internal fun clearCachesForTest() {
            callingIdentityFields.clear()
            packageNameMethods.clear()
            fuseThreadState.remove()
        }

        internal fun callingIdentityCacheSizeForTest(): Int = callingIdentityFields.size

        internal fun packageNameCacheSizeForTest(): Int = packageNameMethods.size
    }

    fun dlog(message: String) = L.dlog(message)

    private fun resolveQueryBuilderMethods(thisObject: Any): List<Method> =
        queryBuilderMethods.getOrPut(thisObject.javaClass) {
            thisObject.javaClass.declaredMethods.filter { method ->
                if (method.name != "getQueryBuilder") return@filter false
                val params = method.parameterTypes
                when (params.size) {
                    5, 6 -> params[0] == Int::class.javaPrimitiveType &&
                        params[1] == Int::class.javaPrimitiveType &&
                        params[2] == Uri::class.java &&
                        params[3] == Bundle::class.java

                    4 -> params[0] == Int::class.javaPrimitiveType &&
                        (params[1] == Uri::class.java || params[2] == Uri::class.java)

                    else -> false
                }
            }.onEach { it.isAccessible = true }
        }

    private fun invokeQueryBuilder(
        thisObject: Any,
        type: Int,
        table: Int,
        uri: Uri,
        query: Bundle,
        honoredArgs: java.util.function.Consumer<String>?,
    ): Any? {
        val methods = resolveQueryBuilderMethods(thisObject)
        for (method in methods) {
            try {
                val params = method.parameterTypes
                return when (params.size) {
                    6 -> method.invoke(
                        thisObject,
                        type,
                        table,
                        uri,
                        query,
                        honoredArgs,
                        defaultArgument(params[5]),
                    )

                    5 -> method.invoke(thisObject, type, table, uri, query, honoredArgs)
                    4 -> if (params[1] == Uri::class.java) {
                        method.invoke(thisObject, type, uri, table, query)
                    } else {
                        method.invoke(thisObject, type, table, uri, query)
                    }

                    else -> null
                }
            } catch (_: IllegalArgumentException) {
                // Try another compatible overload.
            } catch (t: Throwable) {
                val cause = if (t is java.lang.reflect.InvocationTargetException) {
                    t.targetException
                } else {
                    t
                }
                dlog("Error invoking getQueryBuilder: $cause")
                return null
            }
        }
        dlog("Failed to resolve a working getQueryBuilder overload")
        return null
    }

    private fun defaultArgument(type: Class<*>): Any? = when {
        type == Optional::class.java -> Optional.empty<Any>()
        !type.isPrimitive -> null
        type == Boolean::class.javaPrimitiveType -> false
        type == Char::class.javaPrimitiveType -> '\u0000'
        type == Byte::class.javaPrimitiveType -> 0.toByte()
        type == Short::class.javaPrimitiveType -> 0.toShort()
        type == Int::class.javaPrimitiveType -> 0
        type == Long::class.javaPrimitiveType -> 0L
        type == Float::class.javaPrimitiveType -> 0F
        type == Double::class.javaPrimitiveType -> 0.0
        else -> null
    }

    fun callGetQueryBuilder(
        thisObject: Any, type: Int, table: Int, uri: Uri, query: Bundle,
        honoredArgs: java.util.function.Consumer<String>
    ): Any? {
        return invokeQueryBuilder(thisObject, type, table, uri, query, honoredArgs)
    }

    fun callGetQueryBuilderDelete(
        thisObject: Any, type: Int, match: Int, uri: Uri, extras: Bundle
    ): Any? {
        return invokeQueryBuilder(thisObject, type, match, uri, extras, null)
    }

    val Chain.provider: Any
        get() = requireNotNull(thisObject) { "MediaProvider instance is missing" }

    fun Chain.ensureMediaProvider() {
        require(executable.declaringClass.name == "com.android.providers.media.MediaProvider")
    }

    val Chain.isFuseThread: Boolean
        get() = fuseThreadState.get() ?: probeFuseThread().also { fuseThreadState.set(it) }

    private fun Chain.probeFuseThread(): Boolean = try {
        val fuseDaemonCls = Reflection.findClass(
            "com.android.providers.media.fuse.FuseDaemon", provider.javaClass.classLoader
        )
        Reflection.callStaticMethod(fuseDaemonCls, "native_is_fuse_thread") as Boolean
    } catch (e: ClassNotFoundException) {
        // Android 16+ may have changed FUSE architecture
        // Try to detect via alternative method on MediaProvider itself
        try {
            Reflection.callMethod(provider, "isFuseThread") as Boolean
        } catch (e2: Throwable) {
            // If we cannot determine, default to false to avoid blocking legitimate queries
            // (e.g., the binder query from the client app used to detect module activation)
            dlog("Cannot determine FUSE thread status, assuming NOT FUSE thread: $e2")
            false
        }
    } catch (e: Throwable) {
        dlog("Unexpected error checking FUSE thread: $e")
        false  // Default to false to avoid blocking legitimate queries
    }

    val Chain.isSystemCallingPackage: Boolean
        get() {
            val pkg = callingPackage
            return pkg in MediaTables.SYSTEM_CALLING_PACKAGES
        }

    /**
     * Resolves the calling package once for a hooked MediaProvider IPC call.
     * Returns `null` when the caller cannot be resolved (empty) or belongs to
     * [MediaTables.SYSTEM_CALLING_PACKAGES], allowing hookers to exit in a single pass.
     */
    fun Chain.resolveNonSystemCallingPackage(): String? {
        val pkg = callingPackage
        if (pkg.isEmpty() || pkg in MediaTables.SYSTEM_CALLING_PACKAGES) return null
        return pkg
    }

    val Chain.callingPackage: String
        get() {
            ensureMediaProvider()
            return try {
                val threadLocal =
                    resolveCallingIdentityField(provider.javaClass).get(provider) as ThreadLocal<*>
                val identity = threadLocal.get()
                if (identity == null) {
                    L.e("QueryHooker", "mCallingIdentity ThreadLocal.get() returned null")
                    ""
                } else {
                    val pkg = ZeroArgInvoker.invoke(
                        resolvePackageNameMethod(identity.javaClass),
                        identity,
                    ) as String
                    // Interpolating here would build a string on every hooked query even in a
                    // release build where dlog drops the message.
                    if (L.isDebug) dlog("callingPackage resolved: $pkg")
                    pkg
                }
            } catch (e: NoSuchFieldException) {
                L.e("QueryHooker", "mCallingIdentity field not found on this Android version", e)
                ""
            } catch (e: ClassNotFoundException) {
                L.e("QueryHooker", "mCallingIdentity class not found", e)
                ""
            } catch (e: Throwable) {
                val cause = if (e is InvocationTargetException) e.targetException ?: e else e
                L.e("QueryHooker", "Unexpected error resolving callingPackage", cause)
                ""
            }
        }

    val Chain.isCallingPackageAllowedHidden: Boolean
        get() {
            ensureMediaProvider()
            return Reflection.callMethod(provider, "isCallingPackageAllowedHidden") as Boolean
        }

    fun Chain.matchUri(uri: Uri, allowHidden: Boolean): Int {
        ensureMediaProvider()
        return Reflection.callMethod(provider, "matchUri", uri, allowHidden) as Int
    }
}

internal inline fun MediaProviderHooker.dlog(message: () -> String) {
    if (L.isDebug) dlog(message())
}
