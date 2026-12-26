package com.nexusai.server.ai

import android.content.Context
import com.nexusai.server.device.DeviceInfoProvider
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.model.InstalledModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean

enum class EngineLifecycleState {
    UNLOADED,
    LOADING,
    READY,
    GENERATING,
    ERROR
}

data class AiEngineState(
    val status: EngineLifecycleState = EngineLifecycleState.UNLOADED,
    val loadedModelName: String? = null,
    val loadedModelPath: String? = null,
    val loadedModelSizeMb: Long = 0L,
    val contextLength: Int = 2048,
    val lastTokensPerSecond: Double = 0.0,
    val errorMessage: String? = null,
    val nativeRuntimeReady: Boolean = LlamaNativeBridge.isNativeLibraryAvailable()
)

data class ChatTurn(
    val role: String,
    val content: String
)

class LocalAiEngine(context: Context) {

    private val deviceInfoProvider = DeviceInfoProvider(context.applicationContext)
    private val isLoadInProgress = AtomicBoolean(false)

    private val _state = MutableStateFlow(AiEngineState())
    val state: StateFlow<AiEngineState> = _state.asStateFlow()

    suspend fun loadModel(model: InstalledModel): Result<Unit> = withContext(Dispatchers.IO) {
        if (!LlamaNativeBridge.isNativeLibraryAvailable()) {
            val msg = "Native C++ AI library failed to load on this device."
            _state.update { it.copy(status = EngineLifecycleState.ERROR, errorMessage = msg) }
            return@withContext Result.failure(IllegalStateException(msg))
        }

        if (_state.value.status == EngineLifecycleState.GENERATING) {
            return@withContext Result.failure(IllegalStateException("Stop active generation before switching models."))
        }

        if (_state.value.status == EngineLifecycleState.READY && _state.value.loadedModelPath == model.absolutePath) {
            return@withContext Result.success(Unit)
        }

        if (!isLoadInProgress.compareAndSet(false, true)) {
            ServiceLogger.info("Ignored duplicate loadModel request while ${model.fileName} is already loading.")
            return@withContext Result.failure(IllegalStateException("Model load already in progress."))
        }

        try {
            if (_state.value.loadedModelPath != null) {
                ServiceLogger.info("Unloading previous model before switching to ${model.fileName}...")
                LlamaNativeBridge.unloadModel()
                kotlinx.coroutines.delay(250L)
            }

            val file = File(model.absolutePath)
            if (!file.exists() || !hasValidGgufMagic(file)) {
                val msg = "Invalid or missing GGUF file: ${model.fileName}"
                _state.update { it.copy(status = EngineLifecycleState.ERROR, errorMessage = msg) }
                return@withContext Result.failure(IllegalArgumentException(msg))
            }

            val availRamMb = deviceInfoProvider.getSnapshot().availableRamMb
            val workers = LlamaNativeBridge.getDetailedClusterWorkers()
            val plannedCase = LlamaNativeBridge.evaluatePlacementCase(model.sizeMb, availRamMb, workers)

            // Pre-flight memory safeguard so Android LMK never kills the process mid-load
            val p1UsableMb = (availRamMb - 350L).coerceAtLeast(128L)
            val totalClusterUsableMb = p1UsableMb + workers.sumOf { (it.usableRamMb - 180L).coerceAtLeast(128L) }
            val minNeededMb = (model.sizeMb + 180L)

            if (plannedCase == ClusterPlacementCase.SOLO_LOCAL && p1UsableMb < minNeededMb) {
                val msg = "Not enough free RAM on Phone 1 (${availRamMb} MB free, need ~${minNeededMb} MB). Close apps or link Phone 2."
                _state.update { it.copy(status = EngineLifecycleState.ERROR, errorMessage = msg) }
                return@withContext Result.failure(IllegalStateException(msg))
            }

            if (plannedCase != ClusterPlacementCase.SOLO_LOCAL &&
                plannedCase != ClusterPlacementCase.CASE1_P1_COMPUTE_P2_CONTEXT &&
                totalClusterUsableMb < minNeededMb
            ) {
                val msg = "Combined 2-phone RAM (${totalClusterUsableMb} MB) is too tight for ${model.fileName} (${model.sizeMb} MB). Use a smaller quantization (Q4_K_S / Q3_K_M)."
                _state.update { it.copy(status = EngineLifecycleState.ERROR, errorMessage = msg) }
                return@withContext Result.failure(IllegalStateException(msg))
            }

            _state.update {
                it.copy(
                    status = EngineLifecycleState.LOADING,
                    loadedModelName = model.fileName,
                    loadedModelSizeMb = model.sizeMb,
                    errorMessage = null
                )
            }
            ServiceLogger.info("Loading ${model.fileName} (${model.sizeMb} MB) via ${plannedCase.label}...")

            val adaptiveCtx = if (plannedCase == ClusterPlacementCase.SOLO_LOCAL && availRamMb < 1100L) 1536 else 2048
            val fastThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            val loaded = LlamaNativeBridge.loadModel(model.absolutePath, adaptiveCtx, fastThreads, model.sizeMb, availRamMb)

            if (loaded) {
                _state.update {
                    it.copy(
                        status = EngineLifecycleState.READY,
                        loadedModelName = model.fileName,
                        loadedModelPath = model.absolutePath,
                        loadedModelSizeMb = model.sizeMb,
                        contextLength = adaptiveCtx,
                        errorMessage = null
                    )
                }
                val activeWorkers = LlamaNativeBridge.getActiveClusterWorkers().size
                ServiceLogger.info("Model ready: ${model.fileName} -> ${LlamaNativeBridge.lastPlacementCase.label} (workers=$activeWorkers, ctx=$adaptiveCtx, threads=$fastThreads)")
                Result.success(Unit)
            } else {
                val nativeReason = LlamaNativeBridge.getLastError().trim()
                val err = if (nativeReason.isNotEmpty()) {
                    "${plannedCase.label}: $nativeReason"
                } else if (plannedCase == ClusterPlacementCase.CASE2_P2_COMPUTE_SHARED_CTX ||
                    plannedCase == ClusterPlacementCase.CASE3_RATIO_SPLIT_SHARED
                ) {
                    "Distributed load failed (${plannedCase.label}). Check that Phone 2 is open on Wi-Fi with matching Desk Code."
                } else {
                    "Failed to initialize ${model.fileName}. Ensure valid GGUF quantization and sufficient free RAM."
                }
                _state.update {
                    it.copy(
                        status = EngineLifecycleState.ERROR,
                        loadedModelName = null,
                        loadedModelPath = null,
                        loadedModelSizeMb = 0L,
                        errorMessage = err
                    )
                }
                ServiceLogger.error(err)
                Result.failure(RuntimeException(err))
            }
        } finally {
            isLoadInProgress.set(false)
        }
    }

    private fun hasValidGgufMagic(file: File): Boolean {
        return try {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 16L) return false
                val magic = ByteArray(4)
                raf.readFully(magic)
                magic[0] == 'G'.code.toByte() &&
                    magic[1] == 'G'.code.toByte() &&
                    magic[2] == 'U'.code.toByte() &&
                    magic[3] == 'F'.code.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun unloadModel() = withContext(Dispatchers.IO) {
        if (isLoadInProgress.get()) {
            ServiceLogger.info("Deferring unload while model load is completing.")
            return@withContext
        }
        LlamaNativeBridge.unloadModel()
        _state.update {
            it.copy(
                status = EngineLifecycleState.UNLOADED,
                loadedModelName = null,
                loadedModelPath = null,
                loadedModelSizeMb = 0L,
                errorMessage = null
            )
        }
        ServiceLogger.info("AI model unloaded; native RAM released.")
    }

    fun cancelGeneration() {
        LlamaNativeBridge.cancelGeneration()
    }

    suspend fun generateReply(
        history: List<ChatTurn>,
        maxTokens: Int = 256,
        onTokenStreamed: (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        if (_state.value.status != EngineLifecycleState.READY) {
            return@withContext Result.failure(IllegalStateException("No AI model is loaded on Phone 1."))
        }

        _state.update { it.copy(status = EngineLifecycleState.GENERATING, errorMessage = null) }
        val modelNameLower = (_state.value.loadedModelName ?: "").lowercase()
        val prompt = buildModelAwarePrompt(history, modelNameLower)
        val builder = StringBuilder()
        val startMs = System.currentTimeMillis()
        var lastUiPushMs = 0L

        var isFirstToken = true
        val resultCode = LlamaNativeBridge.generateStream(prompt, maxTokens) { token ->
            builder.append(token)
            val now = System.currentTimeMillis()
            if (isFirstToken || now - lastUiPushMs >= 24L || token.contains('<')) {
                val currentText = builder.toString()
                val hitStop = STOP_MARKERS.firstOrNull { marker -> currentText.contains(marker) }
                if (hitStop != null) {
                    val cleaned = stripControlArtifacts(currentText)
                    builder.clear()
                    builder.append(cleaned)
                    onTokenStreamed(cleaned)
                    return@generateStream false
                }
                isFirstToken = false
                lastUiPushMs = now
                onTokenStreamed(stripControlArtifacts(currentText))
            }
            true
        }
        val finalClean = stripControlArtifacts(builder.toString())
        onTokenStreamed(finalClean)

        val elapsedSec = ((System.currentTimeMillis() - startMs) / 1000.0).coerceAtLeast(0.05)
        val tps = if (resultCode > 0) resultCode / elapsedSec else 0.0

        _state.update {
            it.copy(
                status = EngineLifecycleState.READY,
                lastTokensPerSecond = tps
            )
        }

        val activeMode = LlamaNativeBridge.lastPlacementCase.label
        return@withContext when {
            resultCode > 0 && finalClean.isNotBlank() -> Result.success(finalClean.trim())
            resultCode == 0 || finalClean.isBlank() -> Result.failure(
                IllegalStateException("Model returned empty output in $activeMode (code=$resultCode). Verify worker RPC connection.")
            )
            resultCode == -4 -> Result.failure(IllegalStateException("Conversation exceeded context window. Start a new chat."))
            else -> Result.failure(RuntimeException("Inference failed in $activeMode (code=$resultCode)"))
        }
    }

    companion object {
        private val STOP_MARKERS = listOf(
            "<|im_end|>", "<|im_start|>", "<|eot_id|>", "<|end_of_text|>",
            "<end_of_turn>", "<start_of_turn>", "<|end|>", "<|user|>",
            "</s>", "\nUser:", "\nHuman:"
        )

        fun stripControlArtifacts(raw: String): String {
            var out = raw
            for (marker in STOP_MARKERS) {
                val idx = out.indexOf(marker)
                if (idx >= 0) {
                    out = out.substring(0, idx)
                }
            }
            return out.replace(Regex("<\\|[^|>]+\\|>"), "").trimStart()
        }

        fun buildChatMlPrompt(history: List<ChatTurn>): String = buildModelAwarePrompt(history, "chatml")

        fun buildModelAwarePrompt(history: List<ChatTurn>, modelNameLower: String): String {
            val sysText = history.firstOrNull { it.role == "system" }?.content
                ?: "You are NEXUS AI, a helpful and concise assistant."
            val dialog = history.filter { it.role != "system" }.takeLast(8)

            return when {
                modelNameLower.contains("llama-3") || modelNameLower.contains("llama3") -> buildString {
                    append("<|begin_of_text|><|start_header_id|>system<|end_header_id|>\n\n")
                    append(sysText)
                    append("<|eot_id|>")
                    for (turn in dialog) {
                        val r = if (turn.role == "assistant") "assistant" else "user"
                        append("<|start_header_id|>$r<|end_header_id|>\n\n${turn.content}<|eot_id|>")
                    }
                    append("<|start_header_id|>assistant<|end_header_id|>\n\n")
                }
                modelNameLower.contains("gemma") -> buildString {
                    for ((idx, turn) in dialog.withIndex()) {
                        val r = if (turn.role == "assistant") "model" else "user"
                        val content = if (idx == 0 && r == "user") "$sysText\n\n${turn.content}" else turn.content
                        append("<start_of_turn>$r\n$content<end_of_turn>\n")
                    }
                    append("<start_of_turn>model\n")
                }
                modelNameLower.contains("phi-3") || modelNameLower.contains("phi3") -> buildString {
                    append("<|system|>\n$sysText<|end|>\n")
                    for (turn in dialog) {
                        val r = if (turn.role == "assistant") "assistant" else "user"
                        append("<|$r|>\n${turn.content}<|end|>\n")
                    }
                    append("<|assistant|>\n")
                }
                modelNameLower.contains("mistral") || modelNameLower.contains("zephyr") -> buildString {
                    for ((idx, turn) in dialog.withIndex()) {
                        if (turn.role == "assistant") {
                            append(" ${turn.content}</s>")
                        } else {
                            val content = if (idx == 0) "$sysText\n\n${turn.content}" else turn.content
                            append("[INST] $content [/INST]")
                        }
                    }
                }
                else -> buildString {
                    append("<|im_start|>system\n$sysText<|im_end|>\n")
                    for (turn in dialog) {
                        val r = if (turn.role == "assistant") "assistant" else "user"
                        append("<|im_start|>$r\n${turn.content}<|im_end|>\n")
                    }
                    append("<|im_start|>assistant\n")
                }
            }
        }
    }
}
