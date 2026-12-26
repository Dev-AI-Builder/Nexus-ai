package com.nexusai.server.network

data class ConnectivityMethodComparison(
    val method: String,
    val androidFeasibility: String,
    val cgnatBehavior: String,
    val costAndMaintenance: String
)

object RemoteConnectivityEvaluator {

    fun getEngineeringComparison(): List<ConnectivityMethodComparison> = listOf(
        ConnectivityMethodComparison(
            method = "Local Wi-Fi Direct LAN (Default)",
            androidFeasibility = "High (standard Wi-Fi sockets, lowest latency ~5-25 ms)",
            cgnatBehavior = "Not affected (same subnet)",
            costAndMaintenance = "$0 cost, zero external server required"
        ),
        ConnectivityMethodComparison(
            method = "Direct P2P / STUN Hole-Punching",
            androidFeasibility = "Partial (works on cone NATs, fails on mobile carriers)",
            cgnatBehavior = "Usually blocked by Carrier-Grade NAT (CGNAT) and symmetric NATs",
            costAndMaintenance = "$0 using STUN discovery, but unreliable across cellular networks"
        ),
        ConnectivityMethodComparison(
            method = "User-Hosted Encrypted Relay (Optional)",
            androidFeasibility = "High (outbound TLS/WebSocket from both devices, no inbound port forwarding)",
            cgnatBehavior = "Works reliably behind CGNAT and firewalls",
            costAndMaintenance = "Requires user-owned VPS/home server maintenance; end-to-end encrypted"
        )
    )

    fun evaluateDistributedInferenceLink(
        activeTransport: ActiveTransportType,
        estimatedRttMs: Int?,
        estimatedBandwidthMbps: Double?
    ): String {
        if (activeTransport == ActiveTransportType.NONE) {
            return "Offline: Local single-device inference active."
        }
        if (activeTransport == ActiveTransportType.CELLULAR) {
            return "Cellular active: High latency & metered data risk — local inference strongly recommended."
        }
        val rtt = estimatedRttMs ?: return "Latency unmeasured: Run local inference by default unless LAN RTT < 50 ms."
        val bw = estimatedBandwidthMbps ?: 10.0
        return if (rtt <= 50 && bw >= 10.0) {
            "Wi-Fi link viable for experimental split (${rtt} ms RTT, ~${bw.toInt()} Mbps)."
        } else {
            "Link constrained (${rtt} ms RTT) — local single-device inference recommended."
        }
    }
}
