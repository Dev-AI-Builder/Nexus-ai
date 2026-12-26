package com.nexusai.server

import com.nexusai.server.network.ActiveTransportType
import com.nexusai.server.network.NetworkManager
import com.nexusai.server.network.NetworkPolicyConfig
import com.nexusai.server.network.NexusNetworkMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkPolicyTest {

    @Test
    fun `default Wi-Fi-only policy permits Wi-Fi and blocks cellular data`() {
        val defaultCfg = NetworkPolicyConfig()
        val wifiDecision = NetworkManager.evaluateRouting(defaultCfg, ActiveTransportType.WIFI, 0L)
        assertTrue(wifiDecision.isCommunicationPermitted)
        assertFalse(wifiDecision.isUsingMobileData)

        val cellDecision = NetworkManager.evaluateRouting(defaultCfg, ActiveTransportType.CELLULAR, 0L)
        assertFalse(cellDecision.isCommunicationPermitted)
    }

    @Test
    fun `mobile data auto-pauses when configured session cap is reached`() {
        val cfg = NetworkPolicyConfig(
            mode = NexusNetworkMode.MOBILE_DATA_ONLY,
            mobileDataConsentGranted = true,
            mobileDataBudgetMb = 50,
            autoPauseAtBudget = true
        )

        val underCap = NetworkManager.evaluateRouting(cfg, ActiveTransportType.CELLULAR, 10L * 1024L * 1024L)
        assertTrue(underCap.isCommunicationPermitted)
        assertTrue(underCap.isUsingMobileData)

        val overCap = NetworkManager.evaluateRouting(cfg, ActiveTransportType.CELLULAR, 55L * 1024L * 1024L)
        assertFalse(overCap.isCommunicationPermitted)
        assertTrue(overCap.blockingReason!!.contains("Auto-paused"))
    }

    @Test
    fun `disconnected mode blocks all networking cleanly`() {
        val cfg = NetworkPolicyConfig(mode = NexusNetworkMode.DISCONNECTED)
        val decision = NetworkManager.evaluateRouting(cfg, ActiveTransportType.WIFI, 0L)
        assertFalse(decision.isCommunicationPermitted)
    }
}
