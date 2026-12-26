package com.nexusai.server

import com.nexusai.server.backup.EncryptedBackupManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.crypto.AEADBadTagException

class EncryptedBackupTest {

    @Test
    fun `AES-256-GCM backup encryption round-trips and rejects wrong passphrase`() {
        val secretJson = """{"conversations":[{"title":"Offline Test","messages":[]}]}"""
        val encrypted = EncryptedBackupManager.encryptBytes(
            secretJson.toByteArray(Charsets.UTF_8),
            "StrongPass123!"
        )

        val decrypted = EncryptedBackupManager.decryptBytes(encrypted, "StrongPass123!")
        assertEquals(secretJson, String(decrypted, Charsets.UTF_8))

        assertThrows(AEADBadTagException::class.java) {
            EncryptedBackupManager.decryptBytes(encrypted, "WrongPass999!")
        }
    }
}
