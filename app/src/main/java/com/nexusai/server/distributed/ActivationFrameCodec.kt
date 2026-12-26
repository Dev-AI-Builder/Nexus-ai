package com.nexusai.server.distributed

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

data class ActivationTensorFrame(
    val sessionIdHash: Int,
    val stepIndex: Int,
    val startLayer: Int,
    val endLayer: Int,
    val hiddenDim: Int,
    val activations: FloatArray
)

/**
 * Compact binary wire codec for intermediate hidden-state activation tensors.
 * Header (28 bytes): Magic(4) + Version(2) + Flags(2) + SessionHash(4) + Step(4) + StartLayer(2) + EndLayer(2) + HiddenDim(4) + CRC32(4)
 */
object ActivationFrameCodec {
    private const val MAGIC = 0x4E584146 // "NXAF"
    private const val VERSION: Short = 1
    private const val HEADER_BYTES = 28

    fun encode(frame: ActivationTensorFrame): ByteArray {
        require(frame.activations.size == frame.hiddenDim) {
            "Activation length (${frame.activations.size}) must match hiddenDim (${frame.hiddenDim})."
        }

        val payloadBytes = frame.hiddenDim * 4
        val payloadBuf = ByteBuffer.allocate(payloadBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (value in frame.activations) {
            payloadBuf.putFloat(value)
        }
        val payloadArr = payloadBuf.array()

        val crc = CRC32().apply { update(payloadArr) }.value.toInt()

        val packet = ByteBuffer.allocate(HEADER_BYTES + payloadBytes).order(ByteOrder.LITTLE_ENDIAN)
        packet.putInt(MAGIC)
        packet.putShort(VERSION)
        packet.putShort(0) // Flags: 0 = Float32 tensor
        packet.putInt(frame.sessionIdHash)
        packet.putInt(frame.stepIndex)
        packet.putShort(frame.startLayer.toShort())
        packet.putShort(frame.endLayer.toShort())
        packet.putInt(frame.hiddenDim)
        packet.putInt(crc)
        packet.put(payloadArr)
        return packet.array()
    }

    fun decode(rawPacket: ByteArray): Result<ActivationTensorFrame> {
        if (rawPacket.size < HEADER_BYTES) {
            return Result.failure(IllegalArgumentException("Truncated activation frame (${rawPacket.size} bytes)."))
        }

        val buf = ByteBuffer.wrap(rawPacket).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        if (magic != MAGIC) {
            return Result.failure(IllegalArgumentException("Invalid activation frame magic header."))
        }

        val version = buf.short
        if (version != VERSION) {
            return Result.failure(IllegalArgumentException("Unsupported activation frame version: $version"))
        }

        buf.short // flags
        val sessionHash = buf.int
        val stepIndex = buf.int
        val startLayer = buf.short.toInt()
        val endLayer = buf.short.toInt()
        val hiddenDim = buf.int
        val expectedCrc = buf.int

        if (hiddenDim <= 0 || hiddenDim > 16384) {
            return Result.failure(IllegalArgumentException("Out-of-bounds hidden dimension: $hiddenDim"))
        }

        val expectedPayloadBytes = hiddenDim * 4
        if (rawPacket.size != HEADER_BYTES + expectedPayloadBytes) {
            return Result.failure(IllegalArgumentException("Activation payload byte-length mismatch."))
        }

        val crc = CRC32().apply {
            update(rawPacket, HEADER_BYTES, expectedPayloadBytes)
        }.value.toInt()

        if (crc != expectedCrc) {
            return Result.failure(SecurityException("Activation frame CRC32 checksum mismatch (corrupted transfer)."))
        }

        val floats = FloatArray(hiddenDim)
        for (i in 0 until hiddenDim) {
            floats[i] = buf.float
        }

        return Result.success(
            ActivationTensorFrame(
                sessionIdHash = sessionHash,
                stepIndex = stepIndex,
                startLayer = startLayer,
                endLayer = endLayer,
                hiddenDim = hiddenDim,
                activations = floats
            )
        )
    }
}
