package com.nexusai.server.network

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class NexusNetworkMode(val title: String, val summary: String) {
    WIFI_ONLY(
        "Mode A — Wi-Fi Only (Default)",
        "Permits local Wi-Fi communication with paired devices; mobile data stays strictly disabled."
    ),
    WIFI_PLUS_MOBILE_DATA(
        "Mode B — Wi-Fi + Mobile Data",
        "Prefers Wi-Fi and permits mobile data fallback up to your configured data cap."
    ),
    MOBILE_DATA_ONLY(
        "Mode C — Mobile Data Only",
        "Uses mobile data only (Wi-Fi disabled for NEXUS traffic) within your data budget."
    ),
    DISCONNECTED(
        "Mode D — Disconnected (Offline)",
        "Disables all peer networking; local AI models and chat history remain fully usable."
    )
}

data class NetworkPolicyConfig(
    val mode: NexusNetworkMode = NexusNetworkMode.WIFI_ONLY,
    // Both mobile data and remote connectivity default strictly to OFF
    val mobileDataConsentGranted: Boolean = false,
    val remoteAccessEnabled: Boolean = false,
    val userHostedRelayEndpoint: String = "",
    val mobileDataBudgetMb: Int = 100,
    val mobileDataWarningPercent: Int = 80,
    val autoPauseAtBudget: Boolean = true
)

class NetworkPolicyStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config: StateFlow<NetworkPolicyConfig> = _config.asStateFlow()

    private fun load(): NetworkPolicyConfig {
        val savedMode = runCatching {
            NexusNetworkMode.valueOf(prefs.getString(KEY_MODE, NexusNetworkMode.WIFI_ONLY.name)!!)
        }.getOrDefault(NexusNetworkMode.WIFI_ONLY)

        val mobileConsent = prefs.getBoolean(KEY_MOBILE_CONSENT, false)
        // Safety invariant: never restore a mobile-data mode without explicit consent flag
        val effectiveMode = if (
            (savedMode == NexusNetworkMode.WIFI_PLUS_MOBILE_DATA || savedMode == NexusNetworkMode.MOBILE_DATA_ONLY) &&
            !mobileConsent
        ) {
            NexusNetworkMode.WIFI_ONLY
        } else {
            savedMode
        }

        return NetworkPolicyConfig(
            mode = effectiveMode,
            mobileDataConsentGranted = mobileConsent,
            remoteAccessEnabled = prefs.getBoolean(KEY_REMOTE_ENABLED, false),
            userHostedRelayEndpoint = prefs.getString(KEY_RELAY_URL, "") ?: "",
            mobileDataBudgetMb = prefs.getInt(KEY_DATA_BUDGET_MB, 100).coerceIn(10, 10240),
            mobileDataWarningPercent = prefs.getInt(KEY_WARN_PCT, 80).coerceIn(50, 95),
            autoPauseAtBudget = prefs.getBoolean(KEY_AUTO_PAUSE, true)
        )
    }

    @Synchronized
    fun updateConfig(updated: NetworkPolicyConfig) {
        val safeMobileConsent = updated.mobileDataConsentGranted
        val safeMode = if (
            (updated.mode == NexusNetworkMode.WIFI_PLUS_MOBILE_DATA || updated.mode == NexusNetworkMode.MOBILE_DATA_ONLY) &&
            !safeMobileConsent
        ) {
            NexusNetworkMode.WIFI_ONLY
        } else {
            updated.mode
        }

        val sanitized = updated.copy(
            mode = safeMode,
            mobileDataConsentGranted = safeMobileConsent,
            mobileDataBudgetMb = updated.mobileDataBudgetMb.coerceIn(10, 10240),
            mobileDataWarningPercent = updated.mobileDataWarningPercent.coerceIn(50, 95)
        )

        prefs.edit()
            .putString(KEY_MODE, sanitized.mode.name)
            .putBoolean(KEY_MOBILE_CONSENT, sanitized.mobileDataConsentGranted)
            .putBoolean(KEY_REMOTE_ENABLED, sanitized.remoteAccessEnabled)
            .putString(KEY_RELAY_URL, sanitized.userHostedRelayEndpoint.trim())
            .putInt(KEY_DATA_BUDGET_MB, sanitized.mobileDataBudgetMb)
            .putInt(KEY_WARN_PCT, sanitized.mobileDataWarningPercent)
            .putBoolean(KEY_AUTO_PAUSE, sanitized.autoPauseAtBudget)
            .apply()
        _config.value = sanitized
    }

    @Synchronized
    fun emergencyDisconnectNetwork() {
        updateConfig(
            _config.value.copy(
                mode = NexusNetworkMode.DISCONNECTED,
                remoteAccessEnabled = false
            )
        )
    }

    companion object {
        private const val PREFS_NAME = "nexus_network_policy_v1"
        private const val KEY_MODE = "network_mode"
        private const val KEY_MOBILE_CONSENT = "mobile_data_consent"
        private const val KEY_REMOTE_ENABLED = "remote_access_enabled"
        private const val KEY_RELAY_URL = "user_hosted_relay_url"
        private const val KEY_DATA_BUDGET_MB = "mobile_data_budget_mb"
        private const val KEY_WARN_PCT = "mobile_data_warn_pct"
        private const val KEY_AUTO_PAUSE = "mobile_data_auto_pause"
    }
}
