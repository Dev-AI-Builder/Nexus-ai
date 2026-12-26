package com.nexusai.server.ui.network

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.nexusai.server.NexusApplication
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.network.NetworkDashboardState
import com.nexusai.server.network.NetworkManager
import com.nexusai.server.network.NetworkPolicyConfig
import com.nexusai.server.network.NetworkUsageSnapshot
import com.nexusai.server.network.NexusNetworkMode
import kotlinx.coroutines.flow.StateFlow

class NetworkViewModel(application: Application) : AndroidViewModel(application) {

    val networkManager = (application as NexusApplication).core.networkManager

    val policyConfig: StateFlow<NetworkPolicyConfig> = networkManager.policyStore.config
    val dashboardState: StateFlow<NetworkDashboardState> = networkManager.dashboardState
    val usageState: StateFlow<NetworkUsageSnapshot> = networkManager.usageMonitor.usage

    init {
        networkManager.refreshNetworkState()
    }

    fun refresh() {
        networkManager.refreshNetworkState()
    }

    fun selectModeWithConfirmation(targetMode: NexusNetworkMode, confirmedMobileConsent: Boolean = false) {
        val current = policyConfig.value
        val grantConsent = when (targetMode) {
            NexusNetworkMode.WIFI_ONLY, NexusNetworkMode.DISCONNECTED -> false
            NexusNetworkMode.WIFI_PLUS_MOBILE_DATA, NexusNetworkMode.MOBILE_DATA_ONLY ->
                confirmedMobileConsent || current.mobileDataConsentGranted
        }
        networkManager.policyStore.updateConfig(
            current.copy(
                mode = targetMode,
                mobileDataConsentGranted = grantConsent
            )
        )
        networkManager.refreshNetworkState()
        ServiceLogger.info("Network mode set to ${targetMode.name} (mobileConsent=$grantConsent).")
    }

    fun setRemoteAccess(enabled: Boolean, relayUrl: String = policyConfig.value.userHostedRelayEndpoint) {
        val current = policyConfig.value
        networkManager.policyStore.updateConfig(
            current.copy(
                remoteAccessEnabled = enabled,
                userHostedRelayEndpoint = relayUrl
            )
        )
        networkManager.refreshNetworkState()
        ServiceLogger.info("Remote connectivity toggled ${if (enabled) "ON" else "OFF"}.")
    }

    fun updateDataBudget(budgetMb: Int, autoPause: Boolean = policyConfig.value.autoPauseAtBudget) {
        val current = policyConfig.value
        networkManager.policyStore.updateConfig(
            current.copy(
                mobileDataBudgetMb = budgetMb,
                autoPauseAtBudget = autoPause
            )
        )
        networkManager.refreshNetworkState()
    }

    fun resetDataCounters() {
        networkManager.usageMonitor.resetSessionCounters()
        networkManager.refreshNetworkState()
    }

    fun emergencyDisconnect() {
        networkManager.emergencyDisconnect()
    }
}
