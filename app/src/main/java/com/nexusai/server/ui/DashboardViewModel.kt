package com.nexusai.server.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nexusai.server.config.ServerConfig
import com.nexusai.server.device.DeviceInfoProvider
import com.nexusai.server.device.DeviceResourceSnapshot
import com.nexusai.server.logging.LogEntry
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.service.CoordinatorService
import com.nexusai.server.service.CoordinatorStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL

data class DashboardUiState(
    val coordinatorStatus: CoordinatorStatus = CoordinatorStatus(),
    val deviceSnapshot: DeviceResourceSnapshot? = null,
    val logs: List<LogEntry> = emptyList(),
    val healthCheckResult: String? = null,
    val isTestingHealth: Boolean = false
)

class DashboardViewModel(application: Application) : AndroidViewModel(application) {

    private val deviceInfoProvider = DeviceInfoProvider(application.applicationContext)
    private val _deviceSnapshot = MutableStateFlow<DeviceResourceSnapshot?>(null)
    private val _healthCheckResult = MutableStateFlow<String?>(null)
    private val _isTestingHealth = MutableStateFlow(false)

    val uiState: StateFlow<DashboardUiState> = combine(
        CoordinatorService.status,
        _deviceSnapshot.asStateFlow(),
        ServiceLogger.logs,
        _healthCheckResult.asStateFlow(),
        _isTestingHealth.asStateFlow()
    ) { status, snapshot, logs, healthResult, isTesting ->
        DashboardUiState(
            coordinatorStatus = status,
            deviceSnapshot = snapshot,
            logs = logs,
            healthCheckResult = healthResult,
            isTestingHealth = isTesting
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DashboardUiState()
    )

    init {
        refreshDeviceInfo()
    }

    fun refreshDeviceInfo() {
        _deviceSnapshot.value = deviceInfoProvider.getSnapshot()
    }

    fun startServer() {
        val ctx = getApplication<Application>().applicationContext
        CoordinatorService.startService(ctx)
        refreshDeviceInfo()
    }

    fun stopServer() {
        val ctx = getApplication<Application>().applicationContext
        CoordinatorService.stopService(ctx)
        _healthCheckResult.value = null
        refreshDeviceInfo()
    }

    fun testLocalHealthEndpoint() {
        viewModelScope.launch(Dispatchers.IO) {
            _isTestingHealth.value = true
            try {
                val url = URL("http://${ServerConfig.LOOPBACK_HOST}:${ServerConfig.DEFAULT_PORT}/health")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2000
                    readTimeout = 2000
                }
                val code = conn.responseCode
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                _healthCheckResult.value = "HTTP $code: $body"
                ServiceLogger.info("Self-check passed (HTTP $code)")
            } catch (e: Exception) {
                val msg = "Self-check failed: ${e.message ?: "Connection refused"}"
                _healthCheckResult.value = msg
                ServiceLogger.warn(msg)
            } finally {
                _isTestingHealth.value = false
            }
        }
    }

    fun clearLogs() {
        ServiceLogger.clear()
    }
}
