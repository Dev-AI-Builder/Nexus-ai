package com.nexusai.server.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.nexusai.server.logging.ServiceLogger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec

data class LocalDeviceIdentity(
    val deviceId: String,
    val deviceName: String,
    val publicKeyBase64: String,
    val fingerprintHex: String,
    val formattedFingerprint: String,
    val isHardwareBacked: Boolean
)

class DeviceIdentityManager {

    fun getOrCreateIdentity(): LocalDeviceIdentity {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            generateKeyPair()
        }

        val entry = keyStore.getEntry(KEY_ALIAS, null) as KeyStore.PrivateKeyEntry
        val publicKey = entry.certificate.publicKey
        val encodedPub = publicKey.encoded
        val pubBase64 = Base64.encodeToString(encodedPub, Base64.NO_WRAP)

        val sha256 = MessageDigest.getInstance("SHA-256").digest(encodedPub)
        val hex = sha256.joinToString("") { "%02X".format(it) }
        val deviceId = "nx-${hex.take(16).lowercase()}"
        val formatted = hex.chunked(4).take(8).joinToString("-")

        val manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val model = Build.MODEL
        val name = if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer$model"

        return LocalDeviceIdentity(
            deviceId = deviceId,
            deviceName = name,
            publicKeyBase64 = pubBase64,
            fingerprintHex = hex,
            formattedFingerprint = formatted,
            isHardwareBacked = true
        )
    }

    fun signPayload(data: ByteArray): String {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val privateKey = keyStore.getKey(KEY_ALIAS, null) as PrivateKey
        val signature = Signature.getInstance("SHA256withECDSA").apply {
            initSign(privateKey)
            update(data)
        }
        return Base64.encodeToString(signature.sign(), Base64.NO_WRAP)
    }

    fun rotateIdentity(): LocalDeviceIdentity {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(KEY_ALIAS)) {
            keyStore.deleteEntry(KEY_ALIAS)
        }
        generateKeyPair()
        ServiceLogger.warn("Rotated local Android Keystore device identity keypair.")
        return getOrCreateIdentity()
    }

    private fun generateKeyPair() {
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        kpg.initialize(spec)
        kpg.generateKeyPair()
        ServiceLogger.info("Generated new ECDSA P-256 identity key in Android Keystore.")
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "nexus_ai_device_identity_v1"

        fun verifyRemoteSignature(
            publicKeyBase64: String,
            payload: ByteArray,
            signatureBase64: String
        ): Boolean {
            return try {
                val keyBytes = Base64.decode(publicKeyBase64, Base64.NO_WRAP)
                val sigBytes = Base64.decode(signatureBase64, Base64.NO_WRAP)
                val pubKey: PublicKey = KeyFactory.getInstance("EC")
                    .generatePublic(X509EncodedKeySpec(keyBytes))
                val verifier = Signature.getInstance("SHA256withECDSA").apply {
                    initVerify(pubKey)
                    update(payload)
                }
                verifier.verify(sigBytes)
            } catch (_: Exception) {
                false
            }
        }

        fun computeFingerprintFromPublicKey(publicKeyBase64: String): String {
            val keyBytes = Base64.decode(publicKeyBase64, Base64.NO_WRAP)
            val sha256 = MessageDigest.getInstance("SHA-256").digest(keyBytes)
            return sha256.joinToString("") { "%02X".format(it) }
        }

        fun computeShortAuthString(
            coordinatorFingerprint: String,
            companionFingerprint: String,
            challengeNonce: String
        ): String {
            val material = "${coordinatorFingerprint.uppercase()}:${companionFingerprint.uppercase()}:$challengeNonce"
            val hash = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
            val num = ((hash[0].toInt() and 0xFF) shl 16) or
                ((hash[1].toInt() and 0xFF) shl 8) or
                (hash[2].toInt() and 0xFF)
            return "%06d".format(num % 1_000_000)
        }
    }
}
