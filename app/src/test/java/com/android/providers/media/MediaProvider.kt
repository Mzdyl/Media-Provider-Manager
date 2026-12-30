package com.android.providers.media

/**
 * Minimal test double matching [me.gm.cleaner.plugin.xposed.hooker.MediaProviderHooker.ensureMediaProvider].
 */
open class MediaProvider(
    identity: Any? = null,
) {
    @Suppress("unused")
    private val mCallingIdentity: ThreadLocal<Any?> = ThreadLocal.withInitial { identity }

    @Suppress("unused")
    fun isFuseThread(): Boolean = false

    @Suppress("unused")
    fun query(uri: Any?, projection: Any?, queryArgs: Any?, signal: Any?): Any? = null

    @Suppress("unused")
    fun insertFile(
        a0: Any?,
        a1: Any?,
        a2: Any?,
        a3: Any?,
        a4: Any?,
        a5: Any?,
    ): Any? = null

    @Suppress("unused")
    fun deleteInternal(uri: Any?, extras: Any?): Int = 0
}
