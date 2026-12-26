package com.nexusai.server.devicehub

import android.content.Context
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.security.DeviceIdentityManager
import com.nexusai.server.security.TrustedDeviceRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

data class DeviceHubUiState(
    val isHubAgentActive: Boolean = false,
    val isScreenSharingActive: Boolean = false,
    val pendingApprovals: List<PendingOwnerApproval> = emptyList(),
    val recentActivity: List<HubActivityRecord> = emptyList(),
    val lastRemoteDashboardJson: String? = null,
    val statusBanner: String? = null
)

class DeviceHubManager(
    context: Context,
    private val registry: TrustedDeviceRegistry
) {
    private val identityManager = DeviceIdentityManager()
    private val localIdentity = identityManager.getOrCreateIdentity()
    private val validator = DeviceCommandValidator(registry, localIdentity.deviceId)
    private val executor = DeviceActionExecutor(context)

    private val _state = MutableStateFlow(DeviceHubUiState())
    val state: StateFlow<DeviceHubUiState> = _state.asStateFlow()

    fun setHubAgentActive(active: Boolean) {
        if (!active) {
            emergencyDisconnectAll("Companion owner paused Device Hub agent.")
            return
        }
        _state.update {
            it.copy(
                isHubAgentActive = true,
                statusBanner = "Device Hub agent active. Sensitive commands still require your explicit approval."
            )
        }
        ServiceLogger.info("NEXUS Device Hub agent enabled by owner.")
    }

    fun submitIncomingCommand(
        command: SignedDeviceCommand,
        verifySignature: Boolean = true
    ): Result<String> {
        if (!_state.value.isHubAgentActive) {
            recordActivity(command.senderDeviceId, command.actionType.displayName, "Blocked (Hub OFF)")
            return Result.failure(IllegalStateException("Device Hub agent is currently OFF."))
        }

        return when (val verdict = validator.validate(command, verifySignature = verifySignature)) {
            is CommandValidationOutcome.Rejected -> {
                recordActivity(command.senderDeviceId, command.actionType.displayName, "Rejected: ${verdict.reason}")
                ServiceLogger.warn("DeviceHub rejected command ${command.requestId}: ${verdict.reason}")
                Result.failure(SecurityException(verdict.reason))
            }

            is CommandValidationOutcome.RequiresOwnerApproval -> {
                val pending = PendingOwnerApproval(
                    command = command,
                    senderDeviceName = verdict.sender.deviceName,
                    receivedAtMs = System.currentTimeMillis()
                )
                _state.update {
                    it.copy(
                        pendingApprovals = it.pendingApprovals + pending,
                        statusBanner = "Approval required from ${verdict.sender.deviceName}: ${command.actionType.displayName}"
                    )
                }
                recordActivity(verdict.sender.deviceName, command.actionType.displayName, "Awaiting owner approval")
                Result.success("AWAITING_OWNER_APPROVAL")
            }

            is CommandValidationOutcome.ApprovedToExecute -> {
                val execResult = executor.executeApprovedAction(command)
                execResult.fold(
                    onSuccess = { output ->
                        recordActivity(verdict.sender.deviceName, command.actionType.displayName, "Executed")
                        if (command.actionType == DeviceActionType.GET_DEVICE_DASHBOARD) {
                            _state.update { it.copy(lastRemoteDashboardJson = output) }
                        }
                        Result.success(output)
                    },
                    onFailure = { err ->
                        recordActivity(verdict.sender.deviceName, command.actionType.displayName, "Failed: ${err.message}")
                        Result.failure(err)
                    }
                )
            }
        }
    }

    fun approvePendingRequest(requestId: String) {
        val pending = _state.value.pendingApprovals.find { it.command.requestId == requestId } ?: return
        _state.update {
            it.copy(pendingApprovals = it.pendingApprovals.filterNot { p -> p.command.requestId == requestId })
        }

        // Re-verify device is still paired and not revoked before executing
        if (!registry.isDeviceAuthorized(pending.command.senderDeviceId)) {
            recordActivity(pending.senderDeviceName, pending.command.actionType.displayName, "Aborted (Device revoked)")
            return
        }

        val result = executor.executeApprovedAction(pending.command)
        result.fold(
            onSuccess = { msg ->
                if (pending.command.actionType == DeviceActionType.REQUEST_SCREEN_SHARE) {
                    _state.update { it.copy(isScreenSharingActive = true, statusBanner = msg) }
                } else {
                    _state.update { it.copy(statusBanner = msg) }
                }
                recordActivity(pending.senderDeviceName, pending.command.actionType.displayName, "Approved & Executed")
                ServiceLogger.info("Owner approved Device Hub action: ${pending.command.actionType.displayName}")
            },
            onFailure = { err ->
                _state.update { it.copy(statusBanner = "Action failed: ${err.message}") }
                recordActivity(pending.senderDeviceName, pending.command.actionType.displayName, "Failed: ${err.message}")
            }
        )
    }

    fun rejectPendingRequest(requestId: String) {
        val pending = _state.value.pendingApprovals.find { it.command.requestId == requestId } ?: return
        _state.update {
            it.copy(
                pendingApprovals = it.pendingApprovals.filterNot { p -> p.command.requestId == requestId },
                statusBanner = "Rejected '${pending.command.actionType.displayName}' from ${pending.senderDeviceName}."
            )
        }
        recordActivity(pending.senderDeviceName, pending.command.actionType.displayName, "Rejected by owner")
        ServiceLogger.warn("Owner rejected Device Hub command ${pending.command.requestId}")
    }

    fun stopScreenSharingImmediately() {
        _state.update {
            it.copy(
                isScreenSharingActive = false,
                statusBanner = "Screen sharing session stopped by owner."
            )
        }
        recordActivity("Local Owner", "Screen Sharing", "Stopped immediately")
    }

    fun emergencyDisconnectAll(reason: String = "Emergency disconnect triggered by owner.") {
        _state.update {
            it.copy(
                isHubAgentActive = false,
                isScreenSharingActive = false,
                pendingApprovals = emptyList(),
                statusBanner = reason
            )
        }
        recordActivity("Local Owner", "Emergency Disconnect", reason)
        ServiceLogger.warn("DEVICE HUB EMERGENCY DISCONNECT: $reason")
    }

    fun buildSignedCommandForPeer(
        targetDeviceId: String,
        actionType: DeviceActionType,
        parameter: String = ""
    ): SignedDeviceCommand {
        val now = System.currentTimeMillis()
        val unsigned = SignedDeviceCommand(
            requestId = "cmd-${UUID.randomUUID().toString().take(12)}",
            senderDeviceId = localIdentity.deviceId,
            targetDeviceId = targetDeviceId,
            actionType = actionType,
            parameter = parameter,
            issuedAtMs = now,
            expiresAtMs = now + 60_000L,
            signatureBase64 = ""
        )
        val sig = identityManager.signPayload(unsigned.canonicalSigningPayload())
        return unsigned.copy(signatureBase64 = sig)
    }

    private fun recordActivity(peerName: String, action: String, outcome: String) {
        val entry = HubActivityRecord(
            timestampMs = System.currentTimeMillis(),
            peerDeviceName = peerName,
            actionLabel = action,
            outcome = outcome
        )
        _state.update {
            it.copy(recentActivity = (listOf(entry) + it.recentActivity).take(30))
        }
    }
}
