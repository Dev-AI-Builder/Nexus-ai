package com.nexusai.server.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.nexusai.server.logging.ServiceLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.math.min

enum class ActiveTransportType(val label: String) {
    WIFI("Wi-Fi"),
    CELLULAR("Mobile Data"),
    NONE("Disconnected / Offline")
}

data class RoutingDecision(
    val isCommunicationPermitted: Boolean,
    val activeTransport: ActiveTransportType,
    val isUsingMobileData: Boolean,
    val isRemoteRelayActive: Boolean,
    val warningMessage: String?,
    val blockingReason: String?
)

data class NetworkDashboardState(
    val activeTransport: ActiveTransportType = ActiveTransportType.NONE,
    val localWifiIp: String? = null,
    val routingDecision: RoutingDecision = RoutingDecision(
        isCommunicationPermitted = false,
        activeTransport = ActiveTransportType.NONE,
        isUsingMobileData = false,
        isRemoteRelayActive = false,
        warningMessage = null,
        blockingReason = "Checking network..."
    ),
    val reconnectAttemptCount: Int = 0,
    val nextRetryBackoffMs: Long = 0L,
    val lastNetworkError: String? = null
)

class NetworkManager(private val context: Context) {

    val policyStore = NetworkPolicyStore(context)
    val usageMonitor = NetworkUsageMonitor()

    private val _dashboardState = MutableStateFlow(NetworkDashboardState())
    val dashboardState: StateFlow<NetworkDashboardState> = _dashboardState.asStateFlow()

    fun refreshNetworkState(): RoutingDecision {
        usageMonitor.refreshUidStats()
        val transport = detectSystemTransport()
        val wifiIp = if (transport == ActiveTransportType.WIFI) detectWifiIpv4() else null
        val config = policyStore.config.value
        val usage = usageMonitor.usage.value

        val decision = evaluateRouting(config, transport, usage.sessionMobileBytes)
        _dashboardState.value = _dashboardState.value.copy(
            activeTransport = transport,
            localWifiIp = wifiIp,
            routingDecision = decision
        )
        return decision
    }

    fun recordReconnectFailure(errorMessage: String) {
        val nextAttempt = (_dashboardState.value.reconnectAttemptCount + 1).coerceAtMost(MAX_RECONNECT_ATTEMPTS)
        // Bounded exponential backoff: 2s, 4s, 8s, 16s, max 30s — prevents endless battery-draining loops
        val backoffMs = min(30_000L, 1000L * (1L shl nextAttempt))
        _dashboardState.value = _dashboardState.value.copy(
            reconnectAttemptCount = nextAttempt,
            nextRetryBackoffMs = backoffMs,
            lastNetworkError = if (nextAttempt >= MAX_RECONNECT_ATTEMPTS) {
                "Paused retries after $MAX_RECONNECT_ATTEMPTS attempts: $errorMessage"
            } else {
                errorMessage
            }
        )
        ServiceLogger.warn("Network retry $nextAttempt/$MAX_RECONNECT_ATTEMPTS (backoff ${backoffMs}ms): $errorMessage")
    }

    fun resetReconnectBackoff() {
        _dashboardState.value = _dashboardState.value.copy(
            reconnectAttemptCount = 0,
            nextRetryBackoffMs = 0L,
            lastNetworkError = null
        )
    }

    fun emergencyDisconnect() {
        policyStore.emergencyDisconnectNetwork()
        resetReconnectBackoff()
        refreshNetworkState()
        ServiceLogger.warn("NETWORK EMERGENCY DISCONNECT: Switched to Mode D (Disconnected) and disabled remote access.")
    }

    private fun detectSystemTransport(): ActiveTransportType {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return ActiveTransportType.NONE
        val caps = cm.getNetworkCapabilities(net) ?: return ActiveTransportType.NONE
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> ActiveTransportType.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> ActiveTransportType.CELLULAR
            else -> ActiveTransportType.NONE
        }
    }

    private fun detectWifiIpv4(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                if (!intf.name.lowercase().startsWith("wlan")) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val MAX_RECONNECT_ATTEMPTS = 5

        fun evaluateRouting(
            config: NetworkPolicyConfig,
            transport: ActiveTransportType,
            sessionMobileBytes: Long
        ): RoutingDecision {
            if (config.mode == NexusNetworkMode.DISCONNECTED) {
                return RoutingDecision(
                    isCommunicationPermitted = false,
                    activeTransport = transport,
                    isUsingMobileData = false,
                    isRemoteRelayActive = false,
                    warningMessage = null,
                    blockingReason = "Mode D (Disconnected): All peer networking disabled. Local AI remains active."
                )
            }

            if (transport == ActiveTransportType.NONE) {
                return RoutingDecision(
                    isCommunicationPermitted = false,
                    activeTransport = ActiveTransportType.NONE,
                    isUsingMobileData = false,
                    isRemoteRelayActive = false,
                    warningMessage = null,
                    blockingReason = "No network interface connected. Operating in offline-first mode."
                )
            }

            val remoteActive = config.remoteAccessEnabled && config.userHostedRelayEndpoint.isNotBlank()

            return when (config.mode) {
                NexusNetworkMode.WIFI_ONLY -> {
                    if (transport == ActiveTransportType.WIFI) {
                        RoutingDecision(
                            isCommunicationPermitted = true,
                            activeTransport = ActiveTransportType.WIFI,
                            isUsingMobileData = false,
                            isRemoteRelayActive = remoteActive,
                            warningMessage = null,
                            blockingReason = null
                        )
                    } else {
                        RoutingDecision(
                            isCommunicationPermitted = false,
                            activeTransport = transport,
                            isUsingMobileData = false,
                            isRemoteRelayActive = false,
                            warningMessage = null,
                            blockingReason = "Mode A (Wi-Fi Only): Mobile data is blocked by default policy."
                        )
                    }
                }

                NexusNetworkMode.WIFI_PLUS_MOBILE_DATA -> {
                    if (transport == ActiveTransportType.WIFI) {
                        RoutingDecision(
                            isCommunicationPermitted = true,
                            activeTransport = ActiveTransportType.WIFI,
                            isUsingMobileData = false,
                            isRemoteRelayActive = remoteActive,
                            warningMessage = null,
                            blockingReason = null
                        )
                    } else {
                        evaluateMobileDataAllowance(config, sessionMobileBytes, remoteActive)
                    }
                }

                NexusNetworkMode.MOBILE_DATA_ONLY -> {
                    if (transport == ActiveTransportType.CELLULAR) {
                        evaluateMobileDataAllowance(config, sessionMobileBytes, remoteActive)
                    } else {
                        RoutingDecision(
                            isCommunicationPermitted = false,
                            activeTransport = transport,
                            isUsingMobileData = false,
                            isRemoteRelayActive = false,
                            warningMessage = null,
                            blockingReason = "Mode C (Mobile Data Only): Wi-Fi traffic is disabled by selected policy."
                        )
                    }
                }

                NexusNetworkMode.DISCONNECTED -> RoutingDecision(
                    isCommunicationPermitted = false,
                    activeTransport = transport,
                    isUsingMobileData = false,
                    isRemoteRelayActive = false,
                    warningMessage = null,
                    blockingReason = "Disconnected mode active."
                )
            }
        }

        private fun evaluateMobileDataAllowance(
            config: NetworkPolicyConfig,
            sessionMobileBytes: Long,
            remoteActive: Boolean
        ): RoutingDecision {
            if (!config.mobileDataConsentGranted) {
                return RoutingDecision(
                    isCommunicationPermitted = false,
                    activeTransport = ActiveTransportType.CELLULAR,
                    isUsingMobileData = false,
                    isRemoteRelayActive = false,
                    warningMessage = null,
                    blockingReason = "Mobile data consent has not been granted."
                )
            }

            val budgetBytes = config.mobileDataBudgetMb * 1024L * 1024L
            val warnBytes = (budgetBytes * config.mobileDataWarningPercent) / 100L

            if (config.autoPauseAtBudget && sessionMobileBytes >= budgetBytes) {
                return RoutingDecision(
                    isCommunicationPermitted = false,
                    activeTransport = ActiveTransportType.CELLULAR,
                    isUsingMobileData = false,
                    isRemoteRelayActive = false,
                    warningMessage = null,
                    blockingReason = "Auto-paused: Mobile data limit (${config.mobileDataBudgetMb} MB) reached."
                )
            }

            val warn = if (sessionMobileBytes >= warnBytes) {
                "Warning: Mobile data usage exceeded ${config.mobileDataWarningPercent}% of your ${config.mobileDataBudgetMb} MB cap."
            } else {
                "Metered mobile data active (carrier charges may apply)."
            }

            return RoutingDecision(
                isCommunicationPermitted = true,
                activeTransport = ActiveTransportType.CELLULAR,
                isUsingMobileData = true,
                isRemoteRelayActive = remoteActive,
                warningMessage = warn,
                blockingReason = null
            )
        }
    }
}
