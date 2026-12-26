package com.nexusai.server.ai

import com.nexusai.server.logging.ServiceLogger
import java.util.concurrent.CopyOnWriteArrayList

fun interface TokenStreamCallback {
    fun onToken(token: String): Boolean
}

data class ClusterWorkerSpec(
    val endpoint: String,
    val score: Int,
    val usableRamMb: Long
)

enum class ClusterPlacementCase(val label: String) {
    SOLO_LOCAL("Solo Local Device"),
    CASE1_P1_COMPUTE_P2_CONTEXT("Case 1: Phone 1 Compute + Phone 2 Context Vault"),
    CASE2_P2_COMPUTE_SHARED_CTX("Case 2: Phone 2 Compute + Shared Context"),
    CASE3_RATIO_SPLIT_SHARED("Case 3: Dual-Node Ratio Split + Infinite Context")
}

object LlamaNativeBridge {
    private var libraryLoaded = false
    private val activeRpcEndpoints = CopyOnWriteArrayList<String>()
    private val activeWorkerSpecs = CopyOnWriteArrayList<ClusterWorkerSpec>()

    @Volatile
    var lastPlacementCase: ClusterPlacementCase = ClusterPlacementCase.SOLO_LOCAL
        private set

    init {
        try {
            System.loadLibrary("nexus_llama")
            libraryLoaded = true
        } catch (e: UnsatisfiedLinkError) {
            libraryLoaded = false
            ServiceLogger.error("Native llama library unavailable on this CPU/runtime: ${e.message}")
        }
    }

    fun isNativeLibraryAvailable(): Boolean = libraryLoaded

    fun setActiveClusterWorkers(endpoints: List<String>) {
        activeRpcEndpoints.clear()
        activeRpcEndpoints.addAll(endpoints.distinct().filter { it.isNotBlank() })
        activeWorkerSpecs.clear()
        activeWorkerSpecs.addAll(
            activeRpcEndpoints.map { raw ->
                val ep = raw.substringBefore("=")
                val sc = raw.substringAfter("=", "500").toIntOrNull() ?: 500
                val estRam = ((sc - 100) / 0.75).toLong().coerceAtLeast(256L)
                ClusterWorkerSpec(endpoint = ep, score = sc, usableRamMb = estRam)
            }
        )
    }

    fun setDetailedClusterWorkers(workers: List<ClusterWorkerSpec>) {
        activeWorkerSpecs.clear()
        activeWorkerSpecs.addAll(workers)
        activeRpcEndpoints.clear()
        activeRpcEndpoints.addAll(workers.map { "${it.endpoint}=${it.score}" })
    }

    fun getActiveClusterWorkers(): List<String> = activeRpcEndpoints.toList()

    fun getDetailedClusterWorkers(): List<ClusterWorkerSpec> = activeWorkerSpecs.toList()

    fun evaluatePlacementCase(
        modelSizeMb: Long,
        localAvailRamMb: Long,
        workers: List<ClusterWorkerSpec> = activeWorkerSpecs.toList()
    ): ClusterPlacementCase {
        val p1SafeBudgetMb = (localAvailRamMb - 420L).coerceAtLeast(256L)
        val requiredModelMb = if (modelSizeMb > 0L) (modelSizeMb + 240L) else 450L

        if (workers.isEmpty()) {
            return ClusterPlacementCase.SOLO_LOCAL
        }

        val bestWorker = workers.maxByOrNull { it.usableRamMb }!!
        val p2SafeBudgetMb = (bestWorker.usableRamMb - 220L).coerceAtLeast(256L)
        val p1Fits = p1SafeBudgetMb >= requiredModelMb
        val p2Fits = p2SafeBudgetMb >= requiredModelMb

        return when {
            p1Fits && p2Fits -> ClusterPlacementCase.CASE1_P1_COMPUTE_P2_CONTEXT
            !p1Fits && p2Fits -> ClusterPlacementCase.CASE2_P2_COMPUTE_SHARED_CTX
            p1Fits && !p2Fits -> ClusterPlacementCase.CASE1_P1_COMPUTE_P2_CONTEXT
            else -> ClusterPlacementCase.CASE3_RATIO_SPLIT_SHARED
        }
    }

    fun startRpcWorker(port: Int = 50052, cacheDir: String = ""): Boolean {
        if (!libraryLoaded) return false
        return nativeStartRpcWorker(port, cacheDir)
    }

    fun loadModel(
        modelPath: String,
        contextSize: Int = 1024,
        threads: Int = 4,
        modelSizeMb: Long = 0L,
        localAvailRamMb: Long = 2048L
    ): Boolean {
        if (!libraryLoaded) return false
        val workers = activeWorkerSpecs.toList()
        val placement = evaluatePlacementCase(modelSizeMb, localAvailRamMb, workers)
        lastPlacementCase = placement

        val rpcCsv = when (placement) {
            ClusterPlacementCase.SOLO_LOCAL,
            ClusterPlacementCase.CASE1_P1_COMPUTE_P2_CONTEXT -> {
                // Case 1: Run 100% of weights on Phone 1 locally for maximum speed;
                // Phone 2 handles shared context, SQLite memory vault & session state.
                ""
            }
            ClusterPlacementCase.CASE2_P2_COMPUTE_SHARED_CTX -> {
                // Case 2: Phone 2 fits the model comfortably while Phone 1 is tight;
                // Route 100% of transformer layers + Q8_0 KV-cache onto Phone 2.
                val best = workers.maxByOrNull { it.usableRamMb }!!
                "HOST=1,${best.endpoint}=1000"
            }
            ClusterPlacementCase.CASE3_RATIO_SPLIT_SHARED -> {
                // Case 3: Neither device fits the model alone; split layers & KV-cache
                // proportionally across both devices over ggml-rpc.
                val hostScore = ((localAvailRamMb - 220L).coerceAtLeast(192L) * 0.75 + threads * 120.0)
                    .toInt()
                    .coerceAtLeast(100)
                val workerCsv = workers.joinToString(",") { "${it.endpoint}=${it.score}" }
                "HOST=$hostScore,$workerCsv"
            }
        }

        ServiceLogger.info("Cluster Placement -> ${placement.label} (model=${modelSizeMb}MB, rpcCsv='$rpcCsv')")
        return nativeLoadModel(modelPath, contextSize, threads, rpcCsv)
    }

    fun unloadModel() {
        if (libraryLoaded) {
            nativeUnloadModel()
        }
    }

    fun cancelGeneration() {
        if (libraryLoaded) {
            nativeCancelGeneration()
        }
    }

    fun generateStream(prompt: String, maxTokens: Int, callback: TokenStreamCallback): Int {
        if (!libraryLoaded) return -99
        return nativeGenerateStream(prompt, maxTokens, callback)
    }

    fun getRuntimeStats(): String = if (libraryLoaded) nativeGetRuntimeStats() else "native_unavailable"

    fun getLastError(): String = if (libraryLoaded) nativeGetLastError() else "Native library not loaded"

    private external fun nativeGetRuntimeStats(): String
    private external fun nativeGetLastError(): String
    private external fun nativeStartRpcWorker(port: Int, cacheDir: String): Boolean
    private external fun nativeLoadModel(modelPath: String, nCtx: Int, nThreads: Int, rpcServers: String): Boolean
    private external fun nativeUnloadModel()
    private external fun nativeCancelGeneration()
    private external fun nativeGenerateStream(prompt: String, maxTokens: Int, callback: TokenStreamCallback): Int
}
