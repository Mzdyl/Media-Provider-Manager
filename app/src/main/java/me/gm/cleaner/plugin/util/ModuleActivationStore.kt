package me.gm.cleaner.plugin.util

import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Process-local framework connection; never persist an activation claim across launches. */
object ModuleActivationStore {
    private val services = mutableMapOf<XposedService, Boolean>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _frameworkConnected = MutableStateFlow(false)
    val frameworkConnected = _frameworkConnected.asStateFlow()
    private val _canRequestScope = MutableStateFlow(false)
    val canRequestScope = _canRequestScope.asStateFlow()
    private var registered = false

    private fun activeService(): XposedService? = synchronized(services) {
        services.entries.firstOrNull { it.value }?.key
    }

    private fun updateServiceFlagsLocked() {
        val connected = services.values.any { it }
        _frameworkConnected.value = connected
        _canRequestScope.value = connected
    }

    fun currentScope(): Set<String>? {
        val service = activeService() ?: return null
        return runCatching { service.scope.toSet() }.getOrNull()
    }

    fun requestScope(
        packages: List<String>,
        onResult: (approved: List<String>?, error: String?) -> Unit,
    ) {
        val distinctPackages = packages.filter { it.isNotBlank() }.distinct()
        if (distinctPackages.isEmpty()) {
            onResult(emptyList(), null)
            return
        }
        val service = activeService()
        if (service == null) {
            onResult(null, "Xposed service unavailable")
            return
        }
        scope.launch {
            runCatching {
                service.requestScope(
                    distinctPackages,
                    object : XposedService.OnScopeEventListener {
                        override fun onScopeRequestApproved(approved: MutableList<String>) {
                            onResult(approved.toList(), null)
                        }

                        override fun onScopeRequestFailed(message: String) {
                            onResult(null, message)
                        }
                    },
                )
            }.onFailure { throwable ->
                onResult(null, throwable.message ?: throwable.javaClass.simpleName)
            }
        }
    }

    @Synchronized
    fun initialize() {
        if (registered) return
        registered = true
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(service: XposedService) {
                synchronized(services) { services[service] = false }
                scope.launch {
                    val compatible = runCatching {
                        service.apiVersion >= XposedService.API_102 &&
                            service.frameworkProperties and XposedService.PROP_CAP_SYSTEM != 0L
                    }.getOrDefault(false)
                    synchronized(services) {
                        // A death callback can arrive while the Binder calls are in flight.
                        if (services.containsKey(service)) services[service] = compatible
                        updateServiceFlagsLocked()
                    }
                }
            }

            override fun onServiceDied(service: XposedService) {
                synchronized(services) {
                    services.remove(service)
                    updateServiceFlagsLocked()
                }
            }
        })
    }
}
