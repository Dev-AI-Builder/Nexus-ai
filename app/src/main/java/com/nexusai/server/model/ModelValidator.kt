package com.nexusai.server.model

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

data class ModelValidationResult(
    val isValid: Boolean,
    val reason: String,
    val fileSizeBytes: Long = 0L,
    val estimatedRamMb: Long = 0L
)

object ModelValidator {
    private val GGUF_MAGIC = byteArrayOf(0x47, 0x47, 0x55, 0x46)
    private const val MIN_MODEL_BYTES = 10L * 1024L * 1024L

    fun validateGgufFile(file: File, availableRamMb: Long): ModelValidationResult {
        if (!file.exists() || !file.isFile) {
            return ModelValidationResult(false, "Model file not found.")
        }
        if (!file.name.endsWith(".gguf", ignoreCase = true)) {
            return ModelValidationResult(false, "Unsupported format. Only .gguf models are supported.")
        }
        val sizeBytes = file.length()
        if (sizeBytes < MIN_MODEL_BYTES) {
            return ModelValidationResult(false, "Model file is too small or corrupted (${sizeBytes / 1024} KB).")
        }

        val header = ByteArray(4)
        val readCount = FileInputStream(file).use { it.read(header) }
        if (readCount != 4 || !header.contentEquals(GGUF_MAGIC)) {
            return ModelValidationResult(false, "Invalid GGUF header signature. File may be corrupted.")
        }

        val fileSizeMb = sizeBytes / (1024L * 1024L)
        val estimatedRamMb = fileSizeMb + 220L
        val safeCeilingMb = (availableRamMb * 0.80).toLong()

        if (estimatedRamMb > safeCeilingMb) {
            return ModelValidationResult(
                isValid = false,
                reason = "Insufficient free RAM: model needs ~${estimatedRamMb} MB, but only ${availableRamMb} MB is free (safe limit ${safeCeilingMb} MB). Use a smaller ~0.5B Q4_K_M model.",
                fileSizeBytes = sizeBytes,
                estimatedRamMb = estimatedRamMb
            )
        }

        return ModelValidationResult(
            isValid = true,
            reason = "Valid GGUF model (~${estimatedRamMb} MB estimated RAM)",
            fileSizeBytes = sizeBytes,
            estimatedRamMb = estimatedRamMb
        )
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(65536)
            var bytesRead: Int
            while (input.read(buf).also { bytesRead = it } != -1) {
                digest.update(buf, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
