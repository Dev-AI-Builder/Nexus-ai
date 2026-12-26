package com.nexusai.server

import com.nexusai.server.distributed.ActivationFrameCodec
import com.nexusai.server.distributed.ActivationTensorFrame
import com.nexusai.server.distributed.LayerPartitionPlanner
import com.nexusai.server.distributed.NodeComputeCapacity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DistributedInferenceTest {

    @Test
    fun `layer planner builds contiguous non-overlapping shards across coordinator and companion`() {
        val coord = NodeComputeCapacity("nx-coord", "Realme C15", true, 1200L, 4, 0)
        val comp = NodeComputeCapacity("nx-comp1", "Companion Phone", false, 1600L, 4, 15)

        val result = LayerPartitionPlanner.createPlan(
            modelFileName = "qwen2.5-0.5b-q4_k_m.gguf",
            modelSha256 = "abcdef1234567890",
            totalLayers = 24,
            hiddenDimension = 896,
            vocabSize = 151936,
            totalModelRamMb = 620,
            contextLength = 1024,
            coordinator = coord,
            companions = listOf(comp)
        )

        assertTrue(result.isSuccess)
        val manifest = result.getOrThrow()
        assertTrue(manifest.isContiguousAndComplete())
        assertEquals(2, manifest.shards.size)
        assertEquals(0, manifest.shards.first().startLayerInclusive)
        assertEquals(23, manifest.shards.last().endLayerInclusive)
    }

    @Test
    fun `activation tensor codec round-trips floats and detects bit corruption`() {
        val tensor = floatArrayOf(0.125f, -1.5f, 3.14159f, 0.0f)
        val frame = ActivationTensorFrame(
            sessionIdHash = 987654,
            stepIndex = 7,
            startLayer = 12,
            endLayer = 23,
            hiddenDim = 4,
            activations = tensor
        )

        val encoded = ActivationFrameCodec.encode(frame)
        val decoded = ActivationFrameCodec.decode(encoded)
        assertTrue(decoded.isSuccess)
        assertArrayEquals(tensor, decoded.getOrThrow().activations, 0.0001f)

        // Corrupt last payload byte and verify CRC32 catches it
        encoded[encoded.lastIndex] = (encoded.last().toInt() xor 0xFF).toByte()
        val corrupted = ActivationFrameCodec.decode(encoded)
        assertTrue(corrupted.isFailure)
    }
}
