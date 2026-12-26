package com.nexusai.server.network

import android.net.TrafficStats
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class NetworkUsageSnapshot(
    val sessionMobileBytes: Long = 0L,
    val sessionWifiBytes: Long = 0L,
    val totalAppUidBytesSinceBoot: Long = 0L,
    val isEstimated: Boolean = true
) {
    val sessionMobileMb: Double
        get() = sessionMobileBytes / (1024.0 * 1024.0)

    val sessionWifiMb: Double
        get() = sessionWifiBytes / (1024.0 * 1024.0)
}

class NetworkUsageMonitor {

    private val uid = Process.myUid()
    private val baselineUidBytes: Long = readUidTotalBytes()

    private val _usage = MutableStateFlow(NetworkUsageSnapshot())
    val usage: StateFlow<NetworkUsageSnapshot> = _usage.asStateFlow()

    fun recordSessionTransfer(bytes: Long, overMobileData: Boolean) {
        if (bytes <= 0L) return
        val uidDelta = (readUidTotalBytes() - baselineUidBytes).coerceAtLeast(0L)
        _usage.update { current ->
            current.copy(
                sessionMobileBytes = current.sessionMobileBytes + if (overMobileData) bytes else 0L,
                sessionWifiBytes = current.sessionWifiBytes + if (!overMobileData) bytes else 0L,
                totalAppUidBytesSinceBoot = uidDelta,
                isEstimated = true
            )
        }
    }

    fun refreshUidStats() {
        val uidDelta = (readUidTotalBytes() - baselineUidBytes).coerceAtLeast(0L)
        _usage.update { it.copy(totalAppUidBytesSinceBoot = uidDelta) }
    }

    fun resetSessionCounters() {
        _usage.value = NetworkUsageSnapshot(totalAppUidBytesSinceBoot = (readUidTotalBytes() - baselineUidBytes).coerceAtLeast(0L))
    }

    private fun readUidTotalBytes(): Long {
        val rx = TrafficStats.getUidRxBytes(uid)
        val tx = TrafficStats.getUidTxBytes(uid)
        return if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
            0L
        } else {
            (rx + tx).coerceAtLeast(0L)
        }
    }
}
