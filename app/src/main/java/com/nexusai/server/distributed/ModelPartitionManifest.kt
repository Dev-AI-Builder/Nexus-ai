package com.nexusai.server.distributed

import org.json.JSONArray
import org.json.JSONObject

data class LayerShardAssignment(
    val deviceId: String,
    val deviceName: String,
    val role: String, // "COORDINATOR" or "COMPANION"
    val startLayerInclusive: Int,
    val endLayerInclusive: Int,
    val holdsEmbeddingsAndHead: Boolean,
    val estimatedShardRamMb: Int
) {
    val layerCount: Int
        get() = (endLayerInclusive - startLayerInclusive + 1).coerceAtLeast(0)
}

data class ModelPartitionManifest(
    val sessionId: String,
    val modelFileName: String,
    val modelSha256: String,
    val totalLayers: Int,
    val hiddenDimension: Int,
    val vocabSize: Int,
    val contextLength: Int,
    val shards: List<LayerShardAssignment>,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): String {
        val shardArray = JSONArray()
        for (s in shards) {
            shardArray.put(
                JSONObject().apply {
                    put("deviceId", s.deviceId)
                    put("deviceName", s.deviceName)
                    put("role", s.role)
                    put("startLayer", s.startLayerInclusive)
                    put("endLayer", s.endLayerInclusive)
                    put("holdsEmbeddingsAndHead", s.holdsEmbeddingsAndHead)
                    put("estimatedShardRamMb", s.estimatedShardRamMb)
                }
            )
        }
        return JSONObject().apply {
            put("sessionId", sessionId)
            put("modelFileName", modelFileName)
            put("modelSha256", modelSha256)
            put("totalLayers", totalLayers)
            put("hiddenDimension", hiddenDimension)
            put("vocabSize", vocabSize)
            put("contextLength", contextLength)
            put("shards", shardArray)
            put("createdAtMs", createdAtMs)
        }.toString()
    }

    fun isContiguousAndComplete(): Boolean {
        if (shards.isEmpty() || totalLayers <= 0) return false
        val sorted = shards.sortedBy { it.startLayerInclusive }
        if (sorted.first().startLayerInclusive != 0) return false
        if (sorted.last().endLayerInclusive != totalLayers - 1) return false
        for (i in 1 until sorted.size) {
            if (sorted[i].startLayerInclusive != sorted[i - 1].endLayerInclusive + 1) {
                return false
            }
        }
        return shards.count { it.holdsEmbeddingsAndHead } == 1
    }
}
