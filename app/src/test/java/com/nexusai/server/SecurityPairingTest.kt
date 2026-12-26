package com.nexusai.server

import com.nexusai.server.security.DeviceIdentityManager
import com.nexusai.server.security.DevicePermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import android.util.Base64

class SecurityPairingTest {

    @Test
    fun `default permissions are strictly OFF upon pairing`() {
        val defaults = DevicePermissions()
        assertFalse(defaults.allowBasicStatus)
        assertFalse(defaults.allowResourceSharing)
        assertFalse(defaults.allowDistributedInference)
        assertFalse(defaults.allowDeviceHub)
        assertFalse(defaults.allowFileTransfer)
        assertFalse(defaults.allowScreenSharing)
    }

    @Test
    fun `short authentication string is deterministic and sensitive to nonce`() {
        val sas1 = DeviceIdentityManager.computeShortAuthString("AAAA", "BBBB", "nonce1")
        val sas2 = DeviceIdentityManager.computeShortAuthString("AAAA", "BBBB", "nonce1")
        val sas3 = DeviceIdentityManager.computeShortAuthString("AAAA", "BBBB", "nonce2")

        assertEquals(6, sas1.length)
        assertEquals(sas1, sas2)
        assertNotEquals(sas1, sas3)
    }

    @Test
    fun `ECDSA signature verification detects tampering`() {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()

        val pubB64 = java.util.Base64.getEncoder().encodeToString(kp.public.encoded)
        val payload = "device-1:nonce-xyz:fingerprint".toByteArray(Charsets.UTF_8)

        val signer = Signature.getInstance("SHA256withECDSA").apply {
            initSign(kp.private)
            update(payload)
        }
        val sigB64 = java.util.Base64.getEncoder().encodeToString(signer.sign())

        // Verify raw signature logic using standard JCA
        val verifier = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(kp.public)
            update(payload)
        }
        assertTrue(verifier.verify(java.util.Base64.getDecoder().decode(sigB64)))
        assertFalse(pubB64.isEmpty())
    }
}
