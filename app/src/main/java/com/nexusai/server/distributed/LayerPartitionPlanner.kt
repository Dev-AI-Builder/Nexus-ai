package com.nexusai.server.distributed

import com.nexusai.server.security.TrustedDevice
import java.util.UUID

data class NodeComputeCapacity(
    val deviceId: String,
    val deviceName: String,
    val isCoordinator: Boolean,
    val availableRamMb: Long,
    val cpuThreads: Int,
    val estimatedRttMs: Int
)

object LayerPartitionPlanner {

    /**
     * Plans contiguous transformer layer stages across the Coordinator and eligible Companions.
     * Coordinator retains embeddings + lower layers + output head to keep vocabulary lookup local.
     */
    fun createPlan(
        modelFileName: String,
        modelSha256: String,
        totalLayers: Int,
        hiddenDimension: Int,
        vocabSize: Int,
        totalModelRamMb: Int,
        contextLength: Int,
        coordinator: NodeComputeCapacity,
        companions: List<NodeComputeCapacity>
    ): Result<ModelPartitionManifest> {
        if (totalLayers < 2) {
            return Result.failure(IllegalArgumentException("Model must have at least 2 transformer layers to partition."))
        }
        if (companions.isEmpty()) {
            return Result.failure(IllegalStateException("No authorized companion devices available for distributed split."))
        }

        // Reject high-latency links (> 120 ms RTT) where network overhead outweighs split benefit
        val viableCompanions = companions.filter { it.availableRamMb >= 256 && it.estimatedRttMs <= 120 }
        if (viableCompanions.isEmpty()) {
            return Result.failure(
                IllegalStateException("Connected companions exceed latency threshold (>120ms) or lack 256MB free RAM. Local inference recommended.")
            )
        }

        val allNodes = listOf(coordinator) + viableCompanions
        val weights = allNodes.map { node ->
            val ramScore = node.availableRamMb.coerceIn(256L, 4096L).toDouble()
            val threadFactor = node.cpuThreads.coerceIn(1, 8) * 120.0
            ramScore + threadFactor
        }
        val totalWeight = weights.sum()

        // Allocate integer layer counts summing exactly to totalLayers
        val rawCounts = weights.map { ((it / totalWeight) * totalLayers).toInt().coerceAtLeast(1) }.toMutableList()
        while (rawCounts.sum() > totalLayers) {
            val maxIdx = rawCounts.indices.maxByOrNull { rawCounts[it] } ?: 0
            if (rawCounts[maxIdx] > 1) rawCounts[maxIdx]-- else break
        }
        while (rawCounts.sum() < totalLayers) {
            val maxIdx = weights.indices.maxByOrNull { weights[it] } ?: 0
            rawCounts[maxIdx]++
        }

        val ramPerLayer = (totalModelRamMb.toDouble() / totalLayers).coerceAtLeast(4.0)
        val shards = mutableListOf<LayerShardAssignment>()
        var cursor = 0

        for (i in allNodes.indices) {
            val node = allNodes[i]
            val count = rawCounts[i]
            val start = cursor
            val end = cursor + count - 1
            cursor = end + 1

            val shardRam = (count * ramPerLayer + if (node.isCoordinator) 140.0 else 64.0).toInt()
            shards.add(
                LayerShardAssignment(
                    deviceId = node.deviceId,
                    deviceName = node.deviceName,
                    role = if (node.isCoordinator) "COORDINATOR" else "COMPANION",
                    startLayerInclusive = start,
                    endLayerInclusive = end,
                    holdsEmbeddingsAndHead = node.isCoordinator,
                    estimatedShardRamMb = shardRam
                )
            )
        }

        val manifest = ModelPartitionManifest(
            sessionId = "dist-${UUID.randomUUID().toString().take(12)}",
            modelFileName = modelFileName,
            modelSha256 = modelSha256,
            totalLayers = totalLayers,
            hiddenDimension = hiddenDimension,
            vocabSize = vocabSize,
            contextLength = contextLength,
            shards = shards
        )

        if (!manifest.isContiguousAndComplete()) {
            return Result.failure(IllegalStateException("Generated layer manifest failed contiguity verification."))
        }

        return Result.success(manifest)
    }

    fun filterEligibleCompanions(trustedDevices: List<TrustedDevice>): List<TrustedDevice> {
        return trustedDevices.filter { dev ->
            !dev.isRevoked &&
                dev.permissions.allowDistributedInference &&
                dev.permissions.allowResourceSharing &&
                !dev.lastKnownHost.isNullOrBlank()
        }
    }
}
