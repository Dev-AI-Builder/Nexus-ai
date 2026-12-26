package com.nexusai.server.devicehub

enum class HubDevicePresence {
    AVAILABLE,
    CONNECTED,
    BUSY,
    AWAITING_OWNER_APPROVAL,
    PERMISSION_DENIED,
    OFFLINE,
    DISCONNECTED
}

enum class DeviceActionType(
    val displayName: String,
    val requiresExplicitOwnerPrompt: Boolean
) {
    GET_DEVICE_DASHBOARD("Read Basic Device Dashboard", requiresExplicitOwnerPrompt = false),
    LAUNCH_APP("Launch Installed Application", requiresExplicitOwnerPrompt = true),
    TRANSFER_SELECTED_FILE("Receive Selected File into NEXUS Folder", requiresExplicitOwnerPrompt = true),
    OPEN_DEVICE_SETTINGS("Open Android Settings Screen", requiresExplicitOwnerPrompt = true),
    REQUEST_SCREEN_SHARE("Request Screen Sharing (MediaProjection Consent)", requiresExplicitOwnerPrompt = true)
}

data class SignedDeviceCommand(
    val requestId: String,
    val senderDeviceId: String,
    val targetDeviceId: String,
    val actionType: DeviceActionType,
    val parameter: String, // e.g. package name, file name, or settings target
    val issuedAtMs: Long,
    val expiresAtMs: Long,
    val signatureBase64: String
) {
    fun canonicalSigningPayload(): ByteArray {
        return "$requestId|$senderDeviceId|$targetDeviceId|${actionType.name}|$parameter|$issuedAtMs|$expiresAtMs"
            .toByteArray(Charsets.UTF_8)
    }
}

data class PendingOwnerApproval(
    val command: SignedDeviceCommand,
    val senderDeviceName: String,
    val receivedAtMs: Long
)

data class HubActivityRecord(
    val timestampMs: Long,
    val peerDeviceName: String,
    val actionLabel: String,
    val outcome: String
)
