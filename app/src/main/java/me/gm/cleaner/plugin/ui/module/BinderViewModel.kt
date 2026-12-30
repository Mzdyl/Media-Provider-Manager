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

package me.gm.cleaner.plugin.ui.module

import android.content.Context
import android.content.pm.PackageInfo
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.provider.MediaStore
import android.util.Log
import android.util.SparseArray
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import me.gm.cleaner.plugin.BuildConfig
import me.gm.cleaner.plugin.IManagerService
import me.gm.cleaner.plugin.IMediaChangeObserver
import me.gm.cleaner.plugin.model.SpIdentifiers.ROOT_PREFERENCES
import me.gm.cleaner.plugin.model.SpIdentifiers.TEMPLATE_PREFERENCES
import me.gm.cleaner.plugin.model.Template
import me.gm.cleaner.plugin.model.Templates
import javax.inject.Inject

@HiltViewModel
class BinderViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context
) : ViewModel() {
    private val tag = "MPM/BinderVM"
    private val connectionLock = Any()
    private val spCacheLock = Any()
    private val spOperationLock = Any()

    private val _connectionGeneration = MutableStateFlow(0)
    val connectionGeneration: StateFlow<Int> = _connectionGeneration.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val deathRecipient = IBinder.DeathRecipient {
        Log.w(tag, "Remote binder died, invalidating cache")
        invalidateBinderCache(clearSpCache = true, notifyGeneration = true)
    }

    // Mutable state to allow refresh after module activation
    private var _binder: IBinder? = null
    private var binderQueried = false
    private var _service: IManagerService? = null

    private val binder: IBinder?
        get() = synchronized(connectionLock) {
            if (!binderQueried) {
                val acquired = queryBinder()
                attachBinderLocked(acquired)
                if (acquired != null) {
                    Log.d(tag, "Binder acquired, locking cache")
                } else {
                    Log.d(tag, "Binder is null, NOT locking — allowing retry on next access")
                }
            }
            _binder
        }

    private fun attachBinderLocked(newBinder: IBinder?) {
        _binder = newBinder
        _service = null
        binderQueried = newBinder != null
        if (newBinder != null) {
            runCatching {
                newBinder.linkToDeath(deathRecipient, 0)
            }.onFailure { e ->
                Log.w(tag, "linkToDeath failed", e)
            }
        }
    }

    private fun queryBinder(): IBinder? = runCatching {
        Log.d(tag, "Executing contentResolver.query for binder...")
        val cursor = context.contentResolver.query(
            MediaStore.Images.Media.INTERNAL_CONTENT_URI, null, null, null, null,
        )
        Log.d(tag, "Query returned cursor: ${cursor != null}")
        cursor?.use {
            Log.d(tag, "Cursor extras keys: ${it.extras?.keySet()?.joinToString()}")
            val binderResult = it.extras.getBinder(BINDER_EXTRA_KEY)
            Log.d(tag, "Extracted binder from extras: ${binderResult != null}")
            binderResult
        }
    }.onFailure { e ->
        Log.e(tag, "queryBinder failed", e)
    }.getOrNull()

    /**
     * Refresh binder connection. Call this when user activates the Xposed module
     * and wants to verify the connection without restarting the app.
     */
    fun refreshBinder() {
        var shouldClearSpCache = false
        var shouldNotifyGeneration = false
        synchronized(connectionLock) {
            val previousBinder = _binder
            Log.d(tag, "refreshBinder called: previous binderQueried=$binderQueried, previous _binder=${previousBinder != null}")
            if (previousBinder != null) {
                runCatching { previousBinder.unlinkToDeath(deathRecipient, 0) }
            }
            binderQueried = false
            _binder = null
            _service = null
            val acquired = queryBinder()
            attachBinderLocked(acquired)
            if (previousBinder !== acquired) {
                shouldClearSpCache = previousBinder != null
                shouldNotifyGeneration = true
            }
            if (acquired == null) {
                _isConnected.value = false
            }
            Log.d(tag, "After refreshBinder: binderQueried=$binderQueried, _binder=${_binder != null}")
        }
        if (shouldClearSpCache) {
            clearRemoteSpCache()
        }
        if (shouldNotifyGeneration) {
            _connectionGeneration.update { it + 1 }
        }
    }

    /**
     * Refresh the binder connection, verify module compatibility, and reload cached SP state.
     * Must be called on a background thread.
     */
    fun refreshAndReload(): Boolean {
        refreshBinder()
        val connected = pingBinder()
        if (connected) {
            readTemplateSp()
            readRootSp()
        }
        return connected
    }

    private val service: IManagerService?
        get() = synchronized(connectionLock) {
            if (_service == null) {
                _service = binder?.let { IManagerService.Stub.asInterface(it) }
            }
            _service
        }

    private fun invalidateBinderCache(
        clearSpCache: Boolean = false,
        notifyGeneration: Boolean = false,
    ) {
        synchronized(connectionLock) {
            _binder?.let { previous ->
                runCatching { previous.unlinkToDeath(deathRecipient, 0) }
            }
            binderQueried = false
            _binder = null
            _service = null
        }
        _isConnected.value = false
        if (clearSpCache) {
            clearRemoteSpCache()
        }
        if (notifyGeneration) {
            _connectionGeneration.update { it + 1 }
        }
    }

    private fun handleRemoteFailure(operation: String, throwable: Throwable) {
        when (throwable) {
            is SecurityException,
            is DeadObjectException,
            is RemoteException -> {
                Log.w(tag, "$operation failed, invalidating binder cache", throwable)
                invalidateBinderCache(clearSpCache = true, notifyGeneration = true)
            }
            else -> {
                Log.e(tag, "$operation failed", throwable)
            }
        }
    }

    private inline fun <T> serviceCall(
        operation: String,
        block: IManagerService.() -> T
    ): T? {
        val remoteService = service ?: run {
            _isConnected.value = false
            return null
        }
        return try {
            remoteService.block()
        } catch (e: DeadObjectException) {
            Log.w(tag, "$operation caught DeadObjectException, invalidating and retrying once", e)
            invalidateBinderCache(clearSpCache = true, notifyGeneration = true)
            val retryService = service ?: return null
            runCatching {
                retryService.block()
            }.onFailure { throwable ->
                handleRemoteFailure("$operation (retry)", throwable)
            }.getOrNull()
        } catch (throwable: Throwable) {
            handleRemoteFailure(operation, throwable)
            null
        }
    }

    private val _remoteSpCacheLiveData = MutableLiveData(SparseArray<String>())
    private val remoteSpCache = SparseArray<String>()
    val remoteSpCacheLiveData: LiveData<SparseArray<String>>
        get() = _remoteSpCacheLiveData

    private fun clearRemoteSpCache() {
        synchronized(spCacheLock) {
            remoteSpCache.clear()
        }
        _remoteSpCacheLiveData.postValue(SparseArray())
    }

    private fun updateRemoteSpCache(who: Int, value: String) {
        val copy = synchronized(spCacheLock) {
            remoteSpCache.put(who, value)
            SparseArray<String>(remoteSpCache.size()).also { copy ->
                for (i in 0 until remoteSpCache.size()) {
                    copy.put(remoteSpCache.keyAt(i), remoteSpCache.valueAt(i))
                }
            }
        }
        _remoteSpCacheLiveData.postValue(copy)
    }

    fun pingBinder(): Boolean {
        val generationBefore = _connectionGeneration.value
        val connected = serviceCall("checkModuleApi") {
            xposedApiVersion == BuildConfig.XPOSED_API_VERSION && moduleVersion > 0
        } == true
        synchronized(connectionLock) {
            if (_connectionGeneration.value == generationBefore) {
                _isConnected.value = connected
            }
        }
        return connected
    }

    val moduleVersion: Int
        get() = serviceCall("getModuleVersion") { moduleVersion } ?: 0

    fun getInstalledPackages(flags: Int = 0): List<PackageInfo> =
        serviceCall("getInstalledPackages") {
            getInstalledPackages(Process.myUid() / AID_USER_OFFSET, flags).list
        } ?: emptyList()

    fun getPackageInfo(packageName: String): PackageInfo? =
        serviceCall("getPackageInfo") {
            getPackageInfo(packageName, 0, Process.myUid() / AID_USER_OFFSET)
        }

    fun readSp(who: Int): String? = synchronized(spOperationLock) {
        serviceCall("readSp($who)") { readSp(who) }
            ?.also { updateRemoteSpCache(who, it) }
    }

    fun writeSpResult(who: Int, what: String, force: Boolean = false): Result<Unit> =
        synchronized(spOperationLock) {
            val cacheValue = synchronized(spCacheLock) {
                remoteSpCache[who]
            }
            if (!force && cacheValue == what) {
                return@synchronized Result.success(Unit)
            }
            val remoteService = service
                ?: run {
                    _isConnected.value = false
                    return@synchronized Result.failure(IllegalStateException("Service unavailable"))
                }
            try {
                remoteService.writeSp(who, what)
                updateRemoteSpCache(who, what)
                Result.success(Unit)
            } catch (e: DeadObjectException) {
                Log.w(tag, "writeSp($who) caught DeadObjectException, retrying once", e)
                invalidateBinderCache(clearSpCache = true, notifyGeneration = true)
                val retryService = service
                    ?: return@synchronized Result.failure(IllegalStateException("Service unavailable", e))
                try {
                    retryService.writeSp(who, what)
                    updateRemoteSpCache(who, what)
                    Result.success(Unit)
                } catch (retryException: Exception) {
                    handleRemoteFailure("writeSp($who) (retry)", retryException)
                    Result.failure(retryException)
                }
            } catch (exception: Exception) {
                handleRemoteFailure("writeSp($who)", exception)
                Result.failure(exception)
            }
        }

    fun writeSp(who: Int, what: String): Result<Unit> = writeSpResult(who, what)

    /** Serialize read/modify/write and report remote failures to the editor. */
    fun updateTemplates(transform: (List<Template>) -> List<Template>) {
        synchronized(spOperationLock) {
            fun executeWith(remoteService: IManagerService) {
                val current = Templates(remoteService.readSp(TEMPLATE_PREFERENCES)).values
                val json = Template.toJson(transform(current))
                remoteService.writeSp(TEMPLATE_PREFERENCES, json)
                updateRemoteSpCache(TEMPLATE_PREFERENCES, json)
            }
            val remoteService = service ?: run {
                _isConnected.value = false
                error("Module service is unavailable")
            }
            try {
                executeWith(remoteService)
            } catch (e: DeadObjectException) {
                Log.w(tag, "updateTemplates caught DeadObjectException, retrying once", e)
                invalidateBinderCache(clearSpCache = true, notifyGeneration = true)
                val retryService = service ?: throw IllegalStateException("Module service is unavailable", e)
                try {
                    executeWith(retryService)
                } catch (retryException: Exception) {
                    handleRemoteFailure("updateTemplates (retry)", retryException)
                    throw retryException
                }
            } catch (exception: Exception) {
                handleRemoteFailure("updateTemplates", exception)
                throw exception
            }
        }
    }

    fun updateTemplatesResult(transform: (List<Template>) -> List<Template>): Result<Unit> =
        runCatching { updateTemplates(transform) }

    fun readRootSp(): String? = readSp(ROOT_PREFERENCES)
    fun readTemplateSp(): String? = readSp(TEMPLATE_PREFERENCES)
    fun writeRootSp(what: String): Result<Unit> = writeSpResult(ROOT_PREFERENCES, what)
    fun writeTemplateSp(what: String): Result<Unit> = writeSpResult(TEMPLATE_PREFERENCES, what)

    fun recordStorageStatus(): String = serviceCall("getRecordStorageStatus") { recordStorageStatus }
        ?: "{\"state\":\"error\"}"

    fun clearAllTables() {
        val remote = service ?: error("Module service is unavailable")
        try {
            remote.clearAllTables()
        } catch (failure: Exception) {
            handleRemoteFailure("clearAllTables", failure)
            throw failure
        }
    }

    fun packageUsageTimes(operation: Int, packageNames: List<String>): Int =
        serviceCall("packageUsageTimes") {
            packageUsageTimes(operation, packageNames)
        } ?: 0

    suspend fun packageUsageTimesBatch(
        operations: IntArray,
        packageNames: List<String>,
    ): IntArray {
        if (operations.isEmpty()) return IntArray(0)
        if (service == null) return IntArray(operations.size)
        return fetchPackageUsageTimesBatch(
            operations = operations,
            packageNames = packageNames,
            batchCall = {
                serviceCall("packageUsageTimesBatch") {
                    packageUsageTimesBatch(operations, packageNames)
                }
            },
            singleCall = { operation, pkgs ->
                packageUsageTimes(operation, pkgs)
            },
        )
    }

    fun registerMediaChangeObserver(observer: IMediaChangeObserver) {
        serviceCall("registerMediaChangeObserver") {
            registerMediaChangeObserver(observer)
        }
    }

    fun unregisterMediaChangeObserver(observer: IMediaChangeObserver) {
        serviceCall("unregisterMediaChangeObserver") {
            unregisterMediaChangeObserver(observer)
        }
    }

    override fun onCleared() {
        super.onCleared()
        invalidateBinderCache(clearSpCache = false, notifyGeneration = false)
    }

    companion object {
        const val AID_USER_OFFSET = 100000
        const val BINDER_EXTRA_KEY = "me.gm.cleaner.plugin.cursor.extra.BINDER"
    }
}

internal suspend fun fetchPackageUsageTimesBatch(
    operations: IntArray,
    packageNames: List<String>,
    batchCall: () -> IntArray?,
    singleCall: (Int, List<String>) -> Int,
    fallbackDispatcher: CoroutineDispatcher = Dispatchers.IO,
): IntArray {
    if (operations.isEmpty()) return IntArray(0)
    val batched = batchCall()
    if (batched != null && batched.size == operations.size) {
        return batched
    }
    return coroutineScope {
        operations.map { operation ->
            async(fallbackDispatcher) {
                singleCall(operation, packageNames)
            }
        }.awaitAll().toIntArray()
    }
}
