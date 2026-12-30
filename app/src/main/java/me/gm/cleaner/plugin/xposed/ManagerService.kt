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

package me.gm.cleaner.plugin.xposed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.*
import androidx.core.content.ContextCompat
import androidx.room.Room
import me.gm.cleaner.plugin.xposed.util.Reflection
import me.gm.cleaner.plugin.BuildConfig
import me.gm.cleaner.plugin.IManagerService
import me.gm.cleaner.plugin.IMediaChangeObserver
import me.gm.cleaner.plugin.dao.MIGRATION_1_4
import me.gm.cleaner.plugin.dao.MIGRATION_2_4
import me.gm.cleaner.plugin.dao.MIGRATION_3_4
import me.gm.cleaner.plugin.recording.RecordWriter
import me.gm.cleaner.plugin.recording.RecordBuffer
import me.gm.cleaner.plugin.recording.RecordPolicy
import me.gm.cleaner.plugin.util.L
import me.gm.cleaner.plugin.xposed.hooker.QueryCircuitBreaker
import me.gm.cleaner.plugin.dao.MediaProviderRecord
import me.gm.cleaner.plugin.dao.MediaProviderRecordDao
import me.gm.cleaner.plugin.dao.MediaProviderRecordDatabase
import me.gm.cleaner.plugin.dao.OperationUsageCount
import me.gm.cleaner.plugin.model.ParceledListSlice
import me.gm.cleaner.plugin.model.SpIdentifiers
import java.io.File

class ManagerService : IManagerService.Stub() {
    lateinit var classLoader: ClassLoader
        protected set
    lateinit var resources: Resources
        protected set
    lateinit var context: Context
        private set
    private lateinit var database: MediaProviderRecordDatabase
    lateinit var dao: MediaProviderRecordDao
        private set
    private val observers = RemoteCallbackList<IMediaChangeObserver>()
    val rootSp by lazy { JsonFileSpImpl(File(context.filesDir, "root")) }
    private val ruleSpLazy = lazy {
        TemplatesJsonFileSpImpl(
            src = File(context.filesDir, "rule"),
            isStorageUnlocked = {
                val userManager = context.getSystemService(UserManager::class.java)
                userManager?.isUserUnlocked != false
            },
        )
    }
    val ruleSp: TemplatesJsonFileSpImpl
        get() = ruleSpLazy.value

    private var userUnlockedReceiver: BroadcastReceiver? = null

    @Volatile
    private var appUid: Int = -1

    private var recordWriter: RecordWriter? = null
    val recordingEnabled: Boolean get() = recordWriter?.enabled == true

    /** Guards MediaProvider against a runaway caller; see [QueryCircuitBreaker]. */
    internal val queryCircuitBreaker = QueryCircuitBreaker()

    fun queryRecordTicket(packageName: String, table: Int, filtered: Boolean): RecordBuffer.Ticket? =
        recordWriter?.query(packageName, table, filtered, System.currentTimeMillis())

    fun insertRecordAsync(record: MediaProviderRecord, ticket: RecordBuffer.Ticket? = null) {
        recordWriter?.offer(record, ticket)
    }

    fun insertRecordsAsync(records: List<MediaProviderRecord>) { records.forEach { insertRecordAsync(it) } }

    /** A hand-edited JSON value must never crash MediaProvider; anything unusable falls back to the default. */
    private fun queryRateLimitPreference(): Int = runCatching {
        rootSp.getInt(QUERY_RATE_LIMIT_KEY, QueryCircuitBreaker.DEFAULT_THRESHOLD_PER_MINUTE)
    }.getOrDefault(QueryCircuitBreaker.DEFAULT_THRESHOLD_PER_MINUTE).coerceAtLeast(0)

    private fun usageRecordPreference(): Boolean = runCatching {
        rootSp.getBoolean("usage_record", true)
    }.getOrDefault(true)

    fun isAuthorizedCaller(callingUid: Int = Binder.getCallingUid()): Boolean =
        callingUid == Process.SYSTEM_UID || (appUid != -1 && callingUid == appUid)

    private fun enforceCallerPermission() {
        val callingUid = Binder.getCallingUid()
        if (!isAuthorizedCaller(callingUid)) {
            throw SecurityException("Unauthorized caller: uid=$callingUid")
        }
    }

    fun initialize(context: Context, providerClassLoader: ClassLoader, moduleInfo: android.content.pm.ApplicationInfo) {
        classLoader = providerClassLoader
        resources = context.packageManager.getResourcesForApplication(moduleInfo)
        this.context = context
        appUid = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageUid(
                    BuildConfig.APPLICATION_ID,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageUid(BuildConfig.APPLICATION_ID, 0)
            }
        }.getOrDefault(-1)
        database = Room
            .databaseBuilder(
                context,
                MediaProviderRecordDatabase::class.java,
                MEDIA_PROVIDER_USAGE_RECORD_DATABASE_NAME
            )
            .addMigrations(MIGRATION_1_4, MIGRATION_2_4, MIGRATION_3_4)
            .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        dao = database.mediaProviderRecordDao()

        recordWriter = RecordWriter(database, context.getDatabasePath(MEDIA_PROVIDER_USAGE_RECORD_DATABASE_NAME),
            usageRecordPreference(), ::dispatchMediaChangeInternal)
        queryCircuitBreaker.thresholdPerWindow = queryRateLimitPreference()
        registerUserUnlockedReceiver(context)
        ruleSp.loadNowIfUnlocked()
        ruleSp.triggerReload()
    }

    private fun registerUserUnlockedReceiver(context: Context) {
        if (userUnlockedReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                    ruleSp.triggerReload()
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(Intent.ACTION_USER_UNLOCKED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            userUnlockedReceiver = receiver
        }.onFailure { t ->
            L.e("ManagerService", "Failed to register ACTION_USER_UNLOCKED receiver", t)
        }
    }

    fun close() {
        userUnlockedReceiver?.let { receiver ->
            userUnlockedReceiver = null
            if (::context.isInitialized) {
                runCatching { context.unregisterReceiver(receiver) }
            }
        }
        if (ruleSpLazy.isInitialized()) {
            ruleSpLazy.value.close()
        }
        recordWriter?.close()
        recordWriter = null
        observers.kill()
    }

    private val packageManagerService: IInterface by lazy {
        val binder = Reflection.callStaticMethod(
            Reflection.findClass("android.os.ServiceManager", classLoader),
            "getService", "package"
        ) as IBinder
        Reflection.callStaticMethod(
            Reflection.findClass(
                "android.content.pm.IPackageManager\$Stub", classLoader
            ), "asInterface", binder
        ) as IInterface
    }

    override fun getModuleVersion(): Int {
        enforceCallerPermission()
        return BuildConfig.VERSION_CODE
    }

    override fun getXposedApiVersion(): Int {
        enforceCallerPermission()
        return BuildConfig.XPOSED_API_VERSION
    }

    override fun getInstalledPackages(userId: Int, flags: Int): ParceledListSlice<PackageInfo> {
        enforceCallerPermission()
        val parceledListSlice = Reflection.callMethod(
            packageManagerService,
            "getInstalledPackages",
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) flags.toLong() else flags,
            userId
        )
        val list = (Reflection.callMethod(parceledListSlice, "getList") as? List<*>)
            ?.filterIsInstance<PackageInfo>()
            .orEmpty()
        return ParceledListSlice(list)
    }

    override fun getPackageInfo(packageName: String, flags: Int, userId: Int): PackageInfo? {
        enforceCallerPermission()
        return Reflection.callMethod(
            packageManagerService,
            "getPackageInfo",
            packageName,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) flags.toLong() else flags,
            userId
        ) as? PackageInfo
    }

    override fun readSp(who: Int): String? {
        enforceCallerPermission()
        return when (who) {
            SpIdentifiers.ROOT_PREFERENCES -> rootSp.readOrThrow()
            SpIdentifiers.TEMPLATE_PREFERENCES -> ruleSp.readOrThrow()
            else -> null
        }
    }

    override fun writeSp(who: Int, what: String) {
        enforceCallerPermission()
        when (who) {
            SpIdentifiers.ROOT_PREFERENCES -> {
                rootSp.write(what)
                recordWriter?.setEnabled(usageRecordPreference())
                queryCircuitBreaker.thresholdPerWindow = queryRateLimitPreference()
            }
            SpIdentifiers.TEMPLATE_PREFERENCES -> ruleSp.write(what)
        }
    }

    override fun clearAllTables() {
        enforceCallerPermission()
        checkNotNull(recordWriter) { "Record writer unavailable" }.clear()
    }

    override fun getRecordStorageStatus(): String {
        enforceCallerPermission()
        return recordWriter?.statusJson ?: "{\"state\":\"starting\"}"
    }

    @Suppress("WrongConstant") // Values are validated by the client-query protocol before this call.
    fun loadRecords(start: Long, end: Long, operations: IntArray): android.database.Cursor {
        if (recordWriter?.ready != true) return android.database.MatrixCursor(arrayOf("id"))
        return dao.loadForTimeMillis(maxOf(start, System.currentTimeMillis() - RecordPolicy.RETENTION_MS), end, operations)
    }

    override fun packageUsageTimes(operation: Int, packageNames: List<String>): Int {
        enforceCallerPermission()
        if (recordWriter?.ready != true) return 0
        return dao.packageUsageTimes(operation, packageNames.toTypedArray(), System.currentTimeMillis() - RecordPolicy.RETENTION_MS)
    }

    @Suppress("WrongConstant") // Values are validated by the client-query protocol before this call.
    override fun packageUsageTimesBatch(operations: IntArray, packageNames: List<String>): IntArray {
        enforceCallerPermission()
        if (operations.isEmpty()) return IntArray(0)
        if (packageNames.isEmpty() || recordWriter?.ready != true) return IntArray(operations.size)
        val rows = dao.packageUsageTimesBatch(
            operations,
            packageNames.toTypedArray(),
            System.currentTimeMillis() - RecordPolicy.RETENTION_MS,
        )
        return mapOperationUsageCounts(operations, rows)
    }

    override fun registerMediaChangeObserver(observer: IMediaChangeObserver) {
        enforceCallerPermission()
        observers.register(observer)
    }

    override fun unregisterMediaChangeObserver(observer: IMediaChangeObserver) {
        enforceCallerPermission()
        observers.unregister(observer)
    }

    fun dispatchMediaChange() { recordWriter?.signalChange() }

    private fun dispatchMediaChangeInternal() {
        var i = observers.beginBroadcast()
        while (i > 0) {
            i--
            val observer = observers.getBroadcastItem(i)
            if (observer != null) {
                try {
                    observer.onChange()
                } catch (ignored: RemoteException) {
                }
            }
        }
        observers.finishBroadcast()
    }

    companion object {
        const val MEDIA_PROVIDER_USAGE_RECORD_DATABASE_NAME = "media_provider.db"

        /**
         * Queries allowed per package inside one minute before its hook path is bypassed. 0 turns
         * the breaker off. Stored in the root preferences so it can be changed without a rebuild.
         */
        const val QUERY_RATE_LIMIT_KEY = "query_rate_limit_per_minute"
    }
}

internal fun mapOperationUsageCounts(
    operations: IntArray,
    rows: List<OperationUsageCount>,
): IntArray {
    if (operations.isEmpty()) return IntArray(0)
    val countsByOperation = HashMap<Int, Int>(rows.size)
    for (row in rows) {
        countsByOperation[row.operation] = row.count
    }
    return IntArray(operations.size) { index -> countsByOperation[operations[index]] ?: 0 }
}
