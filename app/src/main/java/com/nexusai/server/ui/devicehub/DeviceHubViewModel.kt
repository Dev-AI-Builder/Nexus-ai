package com.nexusai.server.ui.devicehub

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.nexusai.server.NexusApplication
import com.nexusai.server.devicehub.DeviceActionType
import com.nexusai.server.devicehub.DeviceHubManager
import com.nexusai.server.devicehub.DeviceHubUiState
import com.nexusai.server.devicehub.HubDevicePresence
import com.nexusai.server.security.TrustedDevice
import com.nexusai.server.security.TrustedDeviceRegistry
import kotlinx.coroutines.flow.StateFlow

class DeviceHubViewModel(application: Application) : AndroidViewModel(application) {

    private val core = (application as NexusApplication).core
    val registry = core.trustedRegistry
    val hubManager = core.deviceHubManager

    val hubState: StateFlow<DeviceHubUiState> = hubManager.state
    val pairedDevices: StateFlow<List<TrustedDevice>> = registry.devices

    fun toggleHubAgent(enabled: Boolean) {
        registry.reload()
        hubManager.setHubAgentActive(enabled)
    }

    fun approveRequest(requestId: String) {
        registry.reload()
        hubManager.approvePendingRequest(requestId)
    }

    fun rejectRequest(requestId: String) {
        hubManager.rejectPendingRequest(requestId)
    }

    fun stopScreenSharing() {
        hubManager.stopScreenSharingImmediately()
    }

    fun emergencyDisconnect() {
        hubManager.emergencyDisconnectAll()
    }

    fun revokePeer(deviceId: String) {
        registry.revokeDevice(deviceId)
    }

    fun queueAuthorizedCommandPreview(target: TrustedDevice, action: DeviceActionType, param: String = "") {
        val cmd = hubManager.buildSignedCommandForPeer(target.deviceId, action, param)
        hubManager.submitIncomingCommand(cmd, verifySignature = true)
    }

    fun resolveDevicePresence(device: TrustedDevice): HubDevicePresence {
        if (device.isRevoked) return HubDevicePresence.DISCONNECTED
        if (!hubState.value.isHubAgentActive) return HubDevicePresence.OFFLINE
        val hasPending = hubState.value.pendingApprovals.any { it.command.senderDeviceId == device.deviceId }
        if (hasPending) return HubDevicePresence.AWAITING_OWNER_APPROVAL
        if (!device.permissions.allowDeviceHub && !device.permissions.allowBasicStatus) {
            return HubDevicePresence.PERMISSION_DENIED
        }
        return if (!device.lastKnownHost.isNullOrBlank()) {
            HubDevicePresence.CONNECTED
        } else {
            HubDevicePresence.AVAILABLE
        }
    }
}
