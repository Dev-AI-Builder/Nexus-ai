package com.nexusai.server.devicehub

import com.nexusai.server.security.DeviceIdentityManager
import com.nexusai.server.security.TrustedDevice
import com.nexusai.server.security.TrustedDeviceRegistry

sealed class CommandValidationOutcome {
    data class ApprovedToExecute(val sender: TrustedDevice) : CommandValidationOutcome()
    data class RequiresOwnerApproval(val sender: TrustedDevice) : CommandValidationOutcome()
    data class Rejected(val reason: String, val isPermissionError: Boolean = false) : CommandValidationOutcome()
}

class DeviceCommandValidator(
    private val registry: TrustedDeviceRegistry,
    private val localDeviceId: String
) {
    private val seenRequestIds = LinkedHashMap<String, Long>(128, 0.75f, true)
    private val recentTimestampsByDevice = mutableMapOf<String, MutableList<Long>>()

    @Synchronized
    fun validate(
        command: SignedDeviceCommand,
        nowMs: Long = System.currentTimeMillis(),
        verifySignature: Boolean = true
    ): CommandValidationOutcome {
        // 1. Validate request structure and target
        if (command.requestId.isBlank() || command.requestId.length > 64) {
            return CommandValidationOutcome.Rejected("Invalid request identifier.")
        }
        if (command.targetDeviceId != localDeviceId) {
            return CommandValidationOutcome.Rejected("Command target device ID mismatch.")
        }

        // 2. Check expiration & clock skew
        if (nowMs > command.expiresAtMs) {
            return CommandValidationOutcome.Rejected("Command expired.")
        }
        if (command.issuedAtMs > nowMs + MAX_CLOCK_SKEW_MS) {
            return CommandValidationOutcome.Rejected("Command timestamp is in the future.")
        }

        // 3. Anti-replay check
        pruneReplayCache(nowMs)
        if (seenRequestIds.containsKey(command.requestId)) {
            return CommandValidationOutcome.Rejected("Duplicate or replayed request ID blocked.")
        }

        // 4. Rate limit per sender (max 20 commands per 60 seconds)
        val history = recentTimestampsByDevice.getOrPut(command.senderDeviceId) { mutableListOf() }
        history.removeAll { nowMs - it > RATE_WINDOW_MS }
        if (history.size >= MAX_COMMANDS_PER_WINDOW) {
            return CommandValidationOutcome.Rejected("Rate limit exceeded for sender device.")
        }

        // 5. Verify paired device identity & non-revoked status
        val sender = registry.getActiveDevice(command.senderDeviceId)
            ?: return CommandValidationOutcome.Rejected("Sender device is unpaired or revoked.")

        // 6. Verify ECDSA cryptographic signature
        if (verifySignature) {
            val validSig = DeviceIdentityManager.verifyRemoteSignature(
                publicKeyBase64 = sender.publicKeyBase64,
                payload = command.canonicalSigningPayload(),
                signatureBase64 = command.signatureBase64
            )
            if (!validSig) {
                return CommandValidationOutcome.Rejected("Invalid cryptographic command signature.")
            }
        }

        // 7. Verify granular per-category permission (all default OFF)
        val hasCategoryPermission = when (command.actionType) {
            DeviceActionType.GET_DEVICE_DASHBOARD -> sender.permissions.allowBasicStatus
            DeviceActionType.LAUNCH_APP -> sender.permissions.allowDeviceHub
            DeviceActionType.OPEN_DEVICE_SETTINGS -> sender.permissions.allowDeviceHub
            DeviceActionType.TRANSFER_SELECTED_FILE -> sender.permissions.allowFileTransfer
            DeviceActionType.REQUEST_SCREEN_SHARE -> sender.permissions.allowScreenSharing
        }
        if (!hasCategoryPermission) {
            return CommandValidationOutcome.Rejected(
                reason = "Permission '${command.actionType.displayName}' is OFF for ${sender.deviceName}.",
                isPermissionError = true
            )
        }

        // Record nonce and rate-limit entry only after cryptographic + permission checks pass
        seenRequestIds[command.requestId] = command.expiresAtMs
        history.add(nowMs)

        return if (command.actionType.requiresExplicitOwnerPrompt) {
            CommandValidationOutcome.RequiresOwnerApproval(sender)
        } else {
            CommandValidationOutcome.ApprovedToExecute(sender)
        }
    }

    private fun pruneReplayCache(nowMs: Long) {
        val iter = seenRequestIds.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (nowMs > entry.value || seenRequestIds.size > 256) {
                iter.remove()
            }
        }
    }

    companion object {
        private const val MAX_CLOCK_SKEW_MS = 30_000L
        private const val RATE_WINDOW_MS = 60_000L
        private const val MAX_COMMANDS_PER_WINDOW = 20
    }
}
