package com.nexusai.server

import com.nexusai.server.devicehub.DeviceActionType
import com.nexusai.server.devicehub.SignedDeviceCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceHubValidatorTest {

    @Test
    fun `sensitive actions require explicit owner prompt while basic dashboard does not`() {
        assertTrue(DeviceActionType.LAUNCH_APP.requiresExplicitOwnerPrompt)
        assertTrue(DeviceActionType.TRANSFER_SELECTED_FILE.requiresExplicitOwnerPrompt)
        assertTrue(DeviceActionType.OPEN_DEVICE_SETTINGS.requiresExplicitOwnerPrompt)
        assertTrue(DeviceActionType.REQUEST_SCREEN_SHARE.requiresExplicitOwnerPrompt)
        assertEquals(false, DeviceActionType.GET_DEVICE_DASHBOARD.requiresExplicitOwnerPrompt)
    }

    @Test
    fun `canonical signing payload binds request id, sender, target, action, and expiry`() {
        val cmd = SignedDeviceCommand(
            requestId = "req-101",
            senderDeviceId = "nx-coord",
            targetDeviceId = "nx-comp",
            actionType = DeviceActionType.LAUNCH_APP,
            parameter = "com.termux",
            issuedAtMs = 1000L,
            expiresAtMs = 61000L,
            signatureBase64 = "sig"
        )
        val payload = String(cmd.canonicalSigningPayload(), Charsets.UTF_8)
        assertEquals("req-101|nx-coord|nx-comp|LAUNCH_APP|com.termux|1000|61000", payload)
    }
}
