package com.nexusai.server.backup

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.model.ModelManager
import com.nexusai.server.network.NetworkPolicyStore
import com.nexusai.server.resources.ResourcePolicyStore
import com.nexusai.server.security.TrustedDeviceRegistry
import com.nexusai.server.storage.NexusDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-encrypted local backup & restore using standard PBKDF2-HMAC-SHA256 + AES-256-GCM.
 * Private keys stored in Android Keystore are NEVER exported in backups.
 */
class EncryptedBackupManager(
    private val context: Context,
    private val database: NexusDatabase,
    private val trustedRegistry: TrustedDeviceRegistry,
    private val resourcePolicyStore: ResourcePolicyStore,
    private val networkPolicyStore: NetworkPolicyStore,
    private val modelManager: ModelManager
) {

    suspend fun exportEncryptedBackup(destinationUri: Uri, passphrase: String): Result<String> =
        withContext(Dispatchers.IO) {
            if (passphrase.length < 8) {
                return@withContext Result.failure(IllegalArgumentException("Passphrase must be at least 8 characters."))
            }
            try {
                val payloadJson = buildBackupPayloadJson()
                val plaintextBytes = payloadJson.toByteArray(Charsets.UTF_8)
                val encryptedBlob = encryptBytes(plaintextBytes, passphrase)

                context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                    out.write(encryptedBlob)
                    out.flush()
                } ?: return@withContext Result.failure(IllegalStateException("Unable to write to selected backup file."))

                ServiceLogger.info("Exported encrypted local backup (${encryptedBlob.size} bytes).")
                Result.success("Encrypted backup saved (${encryptedBlob.size / 1024} KB). Private keys excluded.")
            } catch (e: Exception) {
                ServiceLogger.error("Backup export failed: ${e.message}")
                Result.failure(e)
            }
        }

    suspend fun restoreEncryptedBackup(sourceUri: Uri, passphrase: String): Result<String> =
        withContext(Dispatchers.IO) {
            if (passphrase.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Enter the backup passphrase."))
            }
            try {
                val encryptedBlob = context.contentResolver.openInputStream(sourceUri)?.use { it.readBytes() }
                    ?: return@withContext Result.failure(IllegalStateException("Unable to read selected backup file."))

                val plaintextBytes = decryptBytes(encryptedBlob, passphrase)
                val root = JSONObject(String(plaintextBytes, Charsets.UTF_8))

                val expectedSha = root.optString("payloadSha256", "")
                val innerDataStr = root.getString("data")
                val actualSha = sha256Hex(innerDataStr.toByteArray(Charsets.UTF_8))
                if (expectedSha != actualSha) {
                    return@withContext Result.failure(SecurityException("Backup integrity check failed (corrupted file)."))
                }

                val data = JSONObject(innerDataStr)
                val convArray = data.optJSONArray("conversations") ?: JSONArray()
                var restoredConversations = 0

                for (i in 0 until convArray.length()) {
                    val convObj = convArray.getJSONObject(i)
                    val title = convObj.optString("title", "Restored Chat")
                    val newConvId = database.createConversation(title)
                    val msgs = convObj.optJSONArray("messages") ?: JSONArray()
                    for (j in 0 until msgs.length()) {
                        val m = msgs.getJSONObject(j)
                        database.insertMessage(
                            conversationId = newConvId,
                            role = m.optString("role", "user"),
                            content = m.optString("content", "")
                        )
                    }
                    restoredConversations++
                }

                ServiceLogger.info("Restored $restoredConversations conversations from verified encrypted backup.")
                Result.success("Restored $restoredConversations conversation(s). Security defaults remain enforced.")
            } catch (e: Exception) {
                ServiceLogger.warn("Backup restore rejected: ${e.message}")
                Result.failure(IllegalArgumentException("Failed to decrypt or verify backup: wrong passphrase or corrupted file."))
            }
        }

    private fun buildBackupPayloadJson(): String {
        val convArray = JSONArray()
        for (conv in database.listConversations()) {
            val msgsArray = JSONArray()
            for (msg in database.getMessages(conv.id)) {
                msgsArray.put(
                    JSONObject().apply {
                        put("role", msg.role)
                        put("content", msg.content)
                        put("timestamp", msg.timestamp)
                    }
                )
            }
            convArray.put(
                JSONObject().apply {
                    put("title", conv.title)
                    put("updatedAt", conv.updatedAt)
                    put("messages", msgsArray)
                }
            )
        }

        val modelsMeta = JSONArray()
        for (m in modelManager.refreshModels()) {
            modelsMeta.put(
                JSONObject().apply {
                    put("fileName", m.fileName)
                    put("sizeMb", m.sizeMb)
                }
            )
        }

        val trustedMeta = JSONArray()
        for (d in trustedRegistry.devices.value.filterNot { it.isRevoked }) {
            trustedMeta.put(
                JSONObject().apply {
                    put("deviceId", d.deviceId)
                    put("deviceName", d.deviceName)
                    put("fingerprintHex", d.fingerprintHex)
                }
            )
        }

        val dataObj = JSONObject().apply {
            put("appVersion", "1.0.0-beta.1")
            put("exportedAtMs", System.currentTimeMillis())
            put("conversations", convArray)
            put("installedModelsMetadata", modelsMeta)
            put("trustedDeviceFingerprints", trustedMeta)
            put("settings", JSONObject().apply {
                put("networkMode", networkPolicyStore.config.value.mode.name)
                put("mobileBudgetMb", networkPolicyStore.config.value.mobileDataBudgetMb)
                put("maxCpuThreads", resourcePolicyStore.policy.value.maxCpuThreads)
                put("maxRamShareMb", resourcePolicyStore.policy.value.maxRamShareMb)
            })
        }
        val dataStr = dataObj.toString()
        val digestHex = sha256Hex(dataStr.toByteArray(Charsets.UTF_8))

        return JSONObject().apply {
            put("format", "NEXUS_ENCRYPTED_BACKUP_V1")
            put("payloadSha256", digestHex)
            put("data", dataStr)
        }.toString()
    }

    companion object {
        private val MAGIC = byteArrayOf(0x4E, 0x58, 0x42, 0x31) // "NXB1"
        private const val SALT_LEN = 16
        private const val IV_LEN = 12
        private const val PBKDF2_ITERATIONS = 120_000

        fun encryptBytes(plaintext: ByteArray, passphrase: String): ByteArray {
            val rng = SecureRandom()
            val salt = ByteArray(SALT_LEN).also { rng.nextBytes(it) }
            val iv = ByteArray(IV_LEN).also { rng.nextBytes(it) }
            val key = deriveAesKey(passphrase, salt)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            }
            val ciphertext = cipher.doFinal(plaintext)

            val out = ByteBuffer.allocate(MAGIC.size + SALT_LEN + IV_LEN + ciphertext.size)
            out.put(MAGIC)
            out.put(salt)
            out.put(iv)
            out.put(ciphertext)
            return out.array()
        }

        fun decryptBytes(blob: ByteArray, passphrase: String): ByteArray {
            val minLen = MAGIC.size + SALT_LEN + IV_LEN + 16
            require(blob.size >= minLen) { "Backup file too short." }

            val buf = ByteBuffer.wrap(blob)
            val magic = ByteArray(4).also { buf.get(it) }
            require(magic.contentEquals(MAGIC)) { "Invalid NEXUS backup header." }

            val salt = ByteArray(SALT_LEN).also { buf.get(it) }
            val iv = ByteArray(IV_LEN).also { buf.get(it) }
            val ciphertext = ByteArray(buf.remaining()).also { buf.get(it) }

            val key = deriveAesKey(passphrase, salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            }
            return cipher.doFinal(ciphertext)
        }

        private fun deriveAesKey(passphrase: String, salt: ByteArray): SecretKeySpec {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
            val raw = factory.generateSecret(spec).encoded
            return SecretKeySpec(raw, "AES")
        }

        private fun sha256Hex(bytes: ByteArray): String {
            return MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
        }
    }
}
