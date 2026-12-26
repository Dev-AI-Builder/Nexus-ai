package com.nexusai.server.sync

import android.content.Context
import android.os.Build
import com.nexusai.server.ai.ChatTurn
import com.nexusai.server.ai.EngineLifecycleState
import com.nexusai.server.ai.LlamaNativeBridge
import com.nexusai.server.ai.LocalAiEngine
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.resources.ResourceManager
import com.nexusai.server.security.DeviceIdentityManager
import com.nexusai.server.security.PairingManager
import com.nexusai.server.security.TrustedDeviceRegistry
import com.nexusai.server.storage.ConversationSummary
import com.nexusai.server.storage.NexusDatabase
import com.nexusai.server.storage.StoredMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.io.RandomAccessFile
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import kotlin.math.roundToInt

enum class DeviceAppRole {
    UNSET,
    MAIN_DEVICE,
    COMPANION_DEVICE
}

enum class CompanionDeskMode(val label: String, val description: String) {
    COMPUTE_AND_CHAT("Unified Compute + Chat", "Holds its proportional RAM/CPU share of the model over Wi-Fi and mirrors live chat."),
    CODE_CANVAS("Live Output Canvas", "Displays full-screen formatted code & responses while you prompt on Phone 1."),
    OLED_STEALTH("OLED Stealth Mode", "Pure-black battery saver while dedicating RAM & CPU to Phone 1's model.")
}

enum class AiPersona(val label: String, val systemPrompt: String) {
    BALANCED("Balanced", "You are NEXUS AI, a helpful, accurate, and concise assistant."),
    CODE_ARCHITECT("Code", "You are an expert software architect. Provide clean, production-ready code with concise explanations."),
    DEEP_REASONER("Reasoner", "Think step-by-step through edge cases and trade-offs before giving a clear final answer."),
    FAST_CONCISE("Fast", "Answer directly in crisp bullet points or 1-3 clear sentences with zero filler."),
    STUDY_TUTOR("Tutor", "Explain concepts clearly using intuitive analogies and step-by-step breakdowns."),
    DEBUG_DOCTOR("Debug", "Diagnose root causes methodically, highlight exact bugs, and provide verified fixes.")
}

data class PeerResourceSnapshot(
    val deviceId: String = "",
    val deviceName: String = "Phone 2",
    val hostIp: String = "",
    val isConnected: Boolean = false,
    val totalRamMb: Long = 0L,
    val availableRamMb: Long = 0L,
    val sharedRamMb: Int = 0,
    val utilizedRamMb: Long = 0L,
    val allocatedThreads: Int = 0,
    val cpuSpeedScore: Int = 100,
    val batteryPercent: Int = 0,
    val isCharging: Boolean = false,
    val thermalLabel: String = "Normal",
    val thermalCode: Int = 0,
    val assignedLayerRange: String = "Standby",
    val streamedShardMb: Float = 0f,
    val pingMs: Long = 0L,
    val lastSeenMs: Long = 0L
)

data class SharedSyncState(
    val role: DeviceAppRole = DeviceAppRole.UNSET,
    val deskCode: String = "2026",
    val companionDeskMode: CompanionDeskMode = CompanionDeskMode.COMPUTE_AND_CHAT,
    val connectedHostIp: String = "",
    val connectedHostName: String = "",
    val isPeerConnected: Boolean = false,
    val partner: PeerResourceSnapshot? = null,
    val splitRatioLabel: String = "1 : 0 (Single Phone)",
    val phone1Parts: Int = 1,
    val phone2Parts: Int = 0,
    val totalParts: Int = 1,
    val phone1AssignedMb: Long = 0L,
    val phone2AssignedMb: Long = 0L,
    val partnerBufferedShardMb: Float = 0f,
    val isPrefetchingWeights: Boolean = false,
    val pinnedMemories: List<String> = emptyList(),
    val sharedClipboard: String = "",
    val sharedClipboardSource: String = "",
    val activePersona: AiPersona = AiPersona.BALANCED,
    val customSystemInstruction: String = "",
    val maxOutputTokens: Int = 256,
    val wakeLockEnabled: Boolean = true,
    val oledPureBlack: Boolean = false,
    val fontScalePercent: Int = 100,
    val activeModelName: String = "No model loaded",
    val activeModelSizeMb: Long = 0L,
    val mainLayerRange: String = "All Layers (100%)",
    val companionLayerRange: String = "Standby",
    val lastTokensPerSec: Float = 0f,
    val peakTokensPerSec: Float = 0f,
    val totalClusterTokens: Long = 0L,
    val clusterStartTimeMs: Long = System.currentTimeMillis(),
    val lastBenchmarkSummary: String = "Not run yet",
    val syncedConversations: List<ConversationSummary> = emptyList(),
    val syncedActiveConvId: Long? = null,
    val syncedMessages: List<StoredMessage> = emptyList(),
    val syncedStreamingReply: String = "",
    val syncedIsGenerating: Boolean = false,
    val statusNote: String = "Select Phone 1 (Model Host) or Phone 2 (Wi-Fi Partner)."
)

/**
 * Proportional 2-Phone GGUF Shard Coordinator:
 * - Phone 1 holds the model file & Wi-Fi link; Phone 2 holds only the app & Wi-Fi.
 * - Computes exact RAM + Processor Speed ratio (e.g., 2GB + 4GB = 1:2 -> 3 parts: 1 on Phone 1, 2 on Phone 2).
 * - Streams only Phone 2's needed layer byte-range over TCP 8770 at runtime (never pre-copying the full file).
 */
class DualDeviceSyncEngine(
    context: Context,
    private val db: NexusDatabase,
    private val aiEngine: LocalAiEngine,
    private val resourceManager: ResourceManager,
    private val trustedRegistry: TrustedDeviceRegistry,
    private val pairingManager: PairingManager
) {
    private val appContext = context.applicationContext
    private val prefs = context.getSharedPreferences("nexus_2phone_prefs", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val identity = DeviceIdentityManager().getOrCreateIdentity()
    val localDeviceLabel: String = Build.MODEL ?: "Android Phone"
    val localCpuSpeedScore: Int = measureLocalCpuSpeedScore()

    @Volatile
    private var activePartner: PeerResourceSnapshot? = null

    private val clusterWorkers = java.util.concurrent.ConcurrentHashMap<String, PeerResourceSnapshot>()

    @Volatile
    private var partnerRamShardBuffer: ByteArray = ByteArray(0)

    private val _state = MutableStateFlow(
        SharedSyncState(
            role = loadSavedRole(),
            deskCode = prefs.getString("desk_code", "2026") ?: "2026",
            companionDeskMode = loadSavedDeskMode(),
            connectedHostIp = prefs.getString("saved_host_ip", "") ?: "",
            pinnedMemories = loadSavedMemories(),
            sharedClipboard = prefs.getString("shared_clip", "") ?: "",
            activePersona = loadSavedPersona(),
            customSystemInstruction = prefs.getString("custom_sys_prompt", "") ?: "",
            maxOutputTokens = prefs.getInt("max_out_tokens", 256),
            wakeLockEnabled = prefs.getBoolean("wake_lock_enabled", true),
            oledPureBlack = prefs.getBoolean("oled_black", false),
            fontScalePercent = prefs.getInt("font_scale_pct", 100)
        )
    )
    val state: StateFlow<SharedSyncState> = _state.asStateFlow()

    private var controlServerSocket: ServerSocket? = null
    private var shardServerSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var shardServerJob: Job? = null
    private var companionPollJob: Job? = null
    private var telemetryLoopJob: Job? = null
    private var beaconJob: Job? = null

    init {
        startTelemetryMonitorLoop()
        resumeRoleWorkers(_state.value.role)
    }

    fun selectRole(role: DeviceAppRole) {
        prefs.edit().putString("device_role", role.name).apply()
        activePartner = null
        partnerRamShardBuffer = ByteArray(0)
        _state.update {
            it.copy(
                role = role,
                isPeerConnected = false,
                partner = null,
                partnerBufferedShardMb = 0f,
                statusNote = when (role) {
                    DeviceAppRole.MAIN_DEVICE -> "Phone 1 active — holds model file & streams needed shards over Wi-Fi."
                    DeviceAppRole.COMPANION_DEVICE -> "Phone 2 active — ready to receive proportional model layers in RAM."
                    DeviceAppRole.UNSET -> "Choose Phone 1 or Phone 2."
                }
            )
        }
        resumeRoleWorkers(role)
    }

    fun setDeskCode(code: String) {
        val digits = code.filter { it.isDigit() }.take(4).padEnd(4, '0')
        prefs.edit().putString("desk_code", digits).apply()
        _state.update { it.copy(deskCode = digits) }
    }

    fun setCompanionDeskMode(mode: CompanionDeskMode) {
        prefs.edit().putString("companion_desk_mode", mode.name).apply()
        _state.update { it.copy(companionDeskMode = mode) }
    }

    fun setCompanionTargetHost(hostIp: String) {
        val clean = hostIp.trim()
        prefs.edit().putString("saved_host_ip", clean).apply()
        _state.update { it.copy(connectedHostIp = clean) }
        if (_state.value.role == DeviceAppRole.COMPANION_DEVICE && clean.isNotEmpty()) {
            resumeRoleWorkers(DeviceAppRole.COMPANION_DEVICE)
        }
    }

    fun setPersona(persona: AiPersona) {
        prefs.edit().putString("ai_persona", persona.name).apply()
        _state.update { it.copy(activePersona = persona) }
    }

    fun setCustomSystemInstruction(text: String) {
        val clean = text.trim().take(500)
        prefs.edit().putString("custom_sys_prompt", clean).apply()
        _state.update { it.copy(customSystemInstruction = clean) }
    }

    fun setMaxOutputTokens(tokens: Int) {
        val clamped = tokens.coerceIn(64, 1024)
        prefs.edit().putInt("max_out_tokens", clamped).apply()
        _state.update { it.copy(maxOutputTokens = clamped) }
    }

    fun setWakeLockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("wake_lock_enabled", enabled).apply()
        _state.update { it.copy(wakeLockEnabled = enabled) }
    }

    fun setOledPureBlack(enabled: Boolean) {
        prefs.edit().putBoolean("oled_black", enabled).apply()
        _state.update { it.copy(oledPureBlack = enabled) }
    }

    fun setFontScalePercent(pct: Int) {
        val clamped = pct.coerceIn(85, 135)
        prefs.edit().putInt("font_scale_pct", clamped).apply()
        _state.update { it.copy(fontScalePercent = clamped) }
    }

    fun pushSharedClipboard(text: String, sourceDevice: String = localDeviceLabel) {
        val clean = text.trim().take(4000)
        if (clean.isEmpty()) return
        prefs.edit().putString("shared_clip", clean).apply()
        _state.update { it.copy(sharedClipboard = clean, sharedClipboardSource = sourceDevice) }
        if (_state.value.role == DeviceAppRole.COMPANION_DEVICE) {
            scope.launch(Dispatchers.IO) {
                sendCompanionAction("PUSH_CLIP", clipboardText = clean)
            }
        }
    }

    fun addPinnedMemory(note: String) {
        val clean = note.trim().take(200)
        if (clean.isEmpty()) return
        val updated = (_state.value.pinnedMemories + clean).distinct().takeLast(20)
        saveMemories(updated)
        _state.update { it.copy(pinnedMemories = updated) }
    }

    fun removePinnedMemory(index: Int) {
        val current = _state.value.pinnedMemories.toMutableList()
        if (index in current.indices) {
            current.removeAt(index)
            saveMemories(current)
            _state.update { it.copy(pinnedMemories = current) }
        }
    }

    fun forceRebalanceLayers() {
        recomputeProportionalSplit()
        if (_state.value.role == DeviceAppRole.COMPANION_DEVICE && _state.value.connectedHostIp.isNotBlank()) {
            scope.launch(Dispatchers.IO) {
                prefetchNeededShardIntoPartnerRam(_state.value.connectedHostIp)
            }
        }
        ServiceLogger.info("Recalculated proportional RAM + CPU speed split: ${_state.value.splitRatioLabel}")
    }

    suspend fun runClusterBenchmark(): String {
        val t0 = System.currentTimeMillis()
        val p = _state.value.partner
        if (_state.value.role == DeviceAppRole.COMPANION_DEVICE && _state.value.connectedHostIp.isNotBlank()) {
            val ok = sendCompanionAction("PING")
            val rtt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            val msg = if (ok) {
                "Wi-Fi RTT: ${rtt}ms • Ratio ${_state.value.splitRatioLabel} • Peak: ${String.format(Locale.US, "%.1f", _state.value.peakTokensPerSec)} tok/s"
            } else {
                "Ping failed: Phone 1 unreachable."
            }
            _state.update { it.copy(lastBenchmarkSummary = msg) }
            return msg
        }

        val totalSharedMb = resourceManager.policyStore.policy.value.maxRamShareMb + (p?.sharedRamMb ?: 0)
        val linkStatus = if (p != null && p.isConnected) "Ratio ${_state.value.splitRatioLabel} (${p.pingMs}ms)" else "1 Phone Active"
        val summary = "$linkStatus • Pool: ${totalSharedMb}MB • Peak: ${String.format(Locale.US, "%.1f", _state.value.peakTokensPerSec)} tok/s"
        _state.update { it.copy(lastBenchmarkSummary = summary) }
        return summary
    }

    private fun resumeRoleWorkers(role: DeviceAppRole) {
        serverJob?.cancel()
        shardServerJob?.cancel()
        companionPollJob?.cancel()
        beaconJob?.cancel()
        closeSockets()

        when (role) {
            DeviceAppRole.MAIN_DEVICE -> {
                startMainControlServer()
                startOnDemandShardStreamServer()
                startMainDiscoveryBeacon()
            }
            DeviceAppRole.COMPANION_DEVICE -> {
                val rpcCache = File(appContext.cacheDir, "ggml_rpc_cache").apply { mkdirs() }.absolutePath
                LlamaNativeBridge.startRpcWorker(50052, rpcCache)
                startCompanionSyncLoop()
            }
            DeviceAppRole.UNSET -> Unit
        }
    }

    private fun startTelemetryMonitorLoop() {
        telemetryLoopJob?.cancel()
        telemetryLoopJob = scope.launch {
            while (isActive) {
                resourceManager.refreshAndEnforceSafeguards()
                val now = System.currentTimeMillis()

                val engStatus = aiEngine.state.value.status
                if (_state.value.role == DeviceAppRole.MAIN_DEVICE &&
                    engStatus != EngineLifecycleState.LOADING &&
                    engStatus != EngineLifecycleState.GENERATING) {
                    val p = activePartner
                    if (p != null && now - p.lastSeenMs > 10_000L) {
                        activePartner = null
                    }
                    recomputeProportionalSplit()
                }

                val eng = aiEngine.state.value
                _state.update {
                    it.copy(
                        activeModelName = eng.loadedModelName ?: it.activeModelName.takeIf { _ -> it.role == DeviceAppRole.COMPANION_DEVICE } ?: "No model loaded",
                        activeModelSizeMb = if (eng.loadedModelSizeMb > 0L) eng.loadedModelSizeMb else it.activeModelSizeMb
                    )
                }
                delay(2_000L)
            }
        }
    }

    /**
     * Computes exact RAM + Processor Speed ratio between Phone 1 and Phone 2.
     * Example: Phone 1 (2 GB RAM) + Phone 2 (4 GB RAM) -> 1 : 2 ratio -> 3 total parts
     * (1 part on Phone 1, 2 parts streamed on-demand to Phone 2).
     */
    private fun recomputeProportionalSplit() {
        val localTel = resourceManager.telemetry.value
        val modelMb = _state.value.activeModelSizeMb
        val p = activePartner
        val now = System.currentTimeMillis()
        clusterWorkers.entries.removeIf { now - it.value.lastSeenMs > 12_000L }
        val healthyWorkers = clusterWorkers.values.filter {
            it.isConnected && it.batteryPercent >= 15 && it.thermalCode < 3 && it.hostIp.isNotBlank()
        }

        val workerSpecs = healthyWorkers.map { w ->
            val wUsableMb = (if (w.sharedRamMb > 0) w.sharedRamMb.toLong() else (w.availableRamMb - 150L)).coerceAtLeast(128L)
            val wScore = ((wUsableMb.toDouble() * 0.75) + (w.cpuSpeedScore * 10.0 * 0.25)).toInt().coerceAtLeast(100)
            com.nexusai.server.ai.ClusterWorkerSpec(
                endpoint = "${w.hostIp}:50052",
                score = wScore,
                usableRamMb = wUsableMb
            )
        }
        LlamaNativeBridge.setDetailedClusterWorkers(workerSpecs)

        if (healthyWorkers.isEmpty()) {
            _state.update {
                it.copy(
                    isPeerConnected = false,
                    partner = p?.copy(isConnected = false, assignedLayerRange = "Standby"),
                    splitRatioLabel = "100% : 0% (Solo Device)",
                    phone1Parts = 100,
                    phone2Parts = 0,
                    totalParts = 100,
                    phone1AssignedMb = modelMb,
                    phone2AssignedMb = 0L,
                    mainLayerRange = "All Layers (100% Local)",
                    companionLayerRange = "Standby"
                )
            }
            return
        }

        val placement = LlamaNativeBridge.evaluatePlacementCase(
            modelSizeMb = modelMb,
            localAvailRamMb = localTel.availableRamMb,
            workers = workerSpecs
        )

        val hostSliderMb = resourceManager.policyStore.policy.value.maxRamShareMb.toLong()
        val p1Free = (if (hostSliderMb > 0L) hostSliderMb else (localTel.availableRamMb - 150L)).coerceAtLeast(128L).toDouble()
        val p1Score = (p1Free * 0.75) + (localCpuSpeedScore * 10.0 * 0.25)
        val workerScores = healthyWorkers.map { w ->
            val wFree = (if (w.sharedRamMb > 0) w.sharedRamMb.toLong() else (w.availableRamMb - 150L)).coerceAtLeast(128L).toDouble()
            w to ((wFree * 0.75) + (w.cpuSpeedScore * 10.0 * 0.25))
        }
        val totalClusterScore = p1Score + workerScores.sumOf { it.second }

        val (p1Pct, p2Pct, p1Range, p2Range, ratioText) = when (placement) {
            com.nexusai.server.ai.ClusterPlacementCase.CASE1_P1_COMPUTE_P2_CONTEXT -> {
                val r1 = "Case 1: 100% Model (${modelMb}MB) Local"
                val r2 = "Case 1: Context Vault + Shared Memory"
                Tuple5(100, 0, r1, r2, "Case 1 • P1 Compute + P2 Context")
            }
            com.nexusai.server.ai.ClusterPlacementCase.CASE2_P2_COMPUTE_SHARED_CTX -> {
                val r1 = "Case 2: UI + Shared Memory Host"
                val r2 = "Case 2: 100% Model (${modelMb}MB) + KV Offload"
                Tuple5(5, 95, r1, r2, "Case 2 • P2 Compute + Shared Context")
            }
            else -> {
                val share = (p1Score / totalClusterScore).coerceIn(0.10, 0.90)
                val pct1 = (share * 100.0).roundToInt()
                val pct2 = (100 - pct1).coerceAtLeast(10)
                val m1 = (modelMb * pct1) / 100L
                val m2 = (modelMb - m1).coerceAtLeast(0L)
                val r1 = "Case 3: Host Slice ($pct1% • ${m1}MB)"
                val r2 = "Case 3: Worker Slice ($pct2% • ${m2}MB)"
                Tuple5(pct1, pct2, r1, r2, "Case 3 • Split $pct1% : $pct2%")
            }
        }

        val p1Mb = (modelMb * p1Pct) / 100L
        val workersMb = (modelMb - p1Mb).coerceAtLeast(0L)
        val primaryWorker = healthyWorkers.first().copy(assignedLayerRange = p2Range)
        activePartner = primaryWorker

        _state.update {
            it.copy(
                isPeerConnected = true,
                partner = primaryWorker,
                splitRatioLabel = ratioText,
                phone1Parts = p1Pct,
                phone2Parts = p2Pct,
                totalParts = 100,
                phone1AssignedMb = p1Mb,
                phone2AssignedMb = workersMb,
                mainLayerRange = p1Range,
                companionLayerRange = p2Range,
                statusNote = placement.label
            )
        }
    }

    private data class Tuple5<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)

    /**
     * TCP 8770 On-Demand Byte-Range Weight Shard Server on Phone 1:
     * Streams ONLY Phone 2's proportional byte slice directly from Phone 1's GGUF file
     * when inference runs, without copying the whole model upfront.
     */
    private fun startOnDemandShardStreamServer() {
        shardServerJob = scope.launch {
            try {
                val server = ServerSocket()
                server.reuseAddress = true
                server.bind(InetSocketAddress(SHARD_STREAM_PORT))
                shardServerSocket = server
                ServiceLogger.info("On-Demand GGUF Weight Stream Server ready on TCP $SHARD_STREAM_PORT")

                while (isActive && !server.isClosed) {
                    val client = server.accept()
                    client.tcpNoDelay = true
                    scope.launch(Dispatchers.IO) {
                        handleShardPullRequest(client)
                    }
                }
            } catch (e: Exception) {
                if (isActive) {
                    ServiceLogger.warn("Shard stream server stopped: ${e.message}")
                }
            }
        }
    }

    private fun handleShardPullRequest(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 10_000
            val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
            val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))

            val code = input.readUTF()
            if (code != _state.value.deskCode) {
                output.writeLong(-1L)
                output.flush()
                return
            }

            val modelPath = aiEngine.state.value.loadedModelPath
            if (modelPath.isNullOrBlank()) {
                output.writeLong(0L)
                output.flush()
                return
            }

            val file = File(modelPath)
            if (!file.exists()) {
                output.writeLong(0L)
                output.flush()
                return
            }

            val st = _state.value
            val totalLen = file.length()
            // Phone 1 keeps first p1Parts/totalParts locally; Phone 2 pulls ONLY remaining p2Parts/totalParts
            val startOffset = (totalLen * st.phone1Parts) / st.totalParts.coerceAtLeast(1)
            val neededBytes = (totalLen - startOffset).coerceAtLeast(0L)

            // Cap single runtime burst to 64 MB so even a 2 GB RAM phone never experiences GC pressure
            val streamBytes = neededBytes.coerceAtMost(64L * 1024L * 1024L)
            output.writeLong(streamBytes)

            RandomAccessFile(file, "r").use { raf ->
                raf.seek(startOffset)
                val buf = ByteArray(64 * 1024)
                var remaining = streamBytes
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = raf.read(buf, 0, toRead)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    remaining -= read
                }
            }
            output.flush()
        }
    }

    /**
     * Phone 2 pulls ONLY its assigned proportional byte slice directly into RAM at runtime
     * (never writing duplicate model files to Phone 2's storage).
     */
    /**
     * Native ggml-rpc (TCP 50052) streams transformer layers directly into C++ memory.
     * Keep JVM heap completely free of duplicate weight buffers so Phone 2 never OOMs.
     */
    private fun prefetchNeededShardIntoPartnerRam(@Suppress("UNUSED_PARAMETER") hostIp: String) {
        if (partnerRamShardBuffer.isNotEmpty()) {
            partnerRamShardBuffer = ByteArray(0)
        }
        _state.update { it.copy(isPrefetchingWeights = false, partnerBufferedShardMb = 0f) }
    }

    private fun startMainDiscoveryBeacon() {
        beaconJob?.cancel()
        beaconJob = scope.launch {
            while (isActive && _state.value.role == DeviceAppRole.MAIN_DEVICE) {
                try {
                    val wifiIp = pairingManager.detectLocalWifiIpv4()
                    if (!wifiIp.isNullOrBlank()) {
                        val payload = JSONObject().apply {
                            put("type", "NEXUS_PAIR_BEACON")
                            put("name", localDeviceLabel)
                            put("ip", wifiIp)
                            put("port", PairingManager.QUICK_PAIR_PORT)
                        }.toString().toByteArray(Charsets.UTF_8)
                        DatagramSocket().use { udp ->
                            udp.broadcast = true
                            val bcast = InetAddress.getByName("255.255.255.255")
                            udp.send(DatagramPacket(payload, payload.size, bcast, PairingManager.DISCOVERY_UDP_PORT))
                        }
                    }
                } catch (_: Exception) {
                }
                delay(2_500L)
            }
        }
    }

    private fun startMainControlServer() {
        serverJob = scope.launch {
            try {
                val server = ServerSocket()
                server.reuseAddress = true
                server.bind(InetSocketAddress(SYNC_PORT))
                controlServerSocket = server
                ServiceLogger.info("Phone 1 (Main) ready for Phone 2 on TCP $SYNC_PORT")

                while (isActive && !server.isClosed) {
                    val client = server.accept()
                    client.tcpNoDelay = true
                    scope.launch(Dispatchers.IO) {
                        handleMainClientRequest(client)
                    }
                }
            } catch (e: Exception) {
                if (isActive) {
                    ServiceLogger.warn("Phone 1 control server stopped: ${e.message}")
                }
            }
        }
    }

    private fun handleMainClientRequest(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 6_000
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val writer = PrintWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8), true)
            val line = reader.readLine() ?: return
            val req = JSONObject(line)

            val incomingCode = req.optString("deskCode", "")
            if (incomingCode != _state.value.deskCode) {
                writer.println(JSONObject().apply { put("error", "DESK_CODE_MISMATCH") }.toString())
                return
            }

            val action = req.optString("action", "SYNC")
            val peerId = req.optString("deviceId", sock.inetAddress?.hostAddress ?: "phone2")
            val peerName = req.optString("deviceName", "Phone 2")
            val rawPeerIp = (sock.inetAddress?.hostAddress) ?: req.optString("ip", "")
            val peerIp = rawPeerIp.removePrefix("/").removePrefix("::ffff:").trim().ifBlank { req.optString("ip", "").trim() }
            val peerTotalRam = req.optLong("totalRamMb", 0L)
            val peerAvailRam = req.optLong("availRamMb", 0L)
            val peerSharedRam = req.optInt("sharedRamMb", 1024)
            val peerThreads = req.optInt("threads", 2)
            val peerCpuScore = req.optInt("cpuScore", 100)
            val peerBatt = req.optInt("battery", 100)
            val peerCharging = req.optBoolean("charging", false)
            val peerThermal = req.optString("thermal", "Normal")
            val peerThermalCode = req.optInt("thermalCode", 0)
            val peerBufferedMb = req.optDouble("bufferedShardMb", 0.0).toFloat()

            val snap = PeerResourceSnapshot(
                deviceId = peerId,
                deviceName = peerName,
                hostIp = peerIp,
                isConnected = true,
                totalRamMb = peerTotalRam,
                availableRamMb = peerAvailRam,
                sharedRamMb = peerSharedRam,
                utilizedRamMb = (peerTotalRam - peerAvailRam).coerceAtLeast(0L),
                allocatedThreads = peerThreads,
                cpuSpeedScore = peerCpuScore,
                batteryPercent = peerBatt,
                isCharging = peerCharging,
                thermalLabel = peerThermal,
                thermalCode = peerThermalCode,
                assignedLayerRange = activePartner?.assignedLayerRange ?: "Calculating...",
                streamedShardMb = peerBufferedMb,
                pingMs = 8L,
                lastSeenMs = System.currentTimeMillis()
            )
            clusterWorkers[peerId] = snap
            activePartner = snap
            recomputeProportionalSplit()

            if (req.has("addMemory")) {
                val mem = req.optString("addMemory", "").trim()
                if (mem.isNotEmpty()) addPinnedMemory(mem)
            }

            when (action) {
                "NEW_CHAT" -> {
                    if (!_state.value.syncedIsGenerating) {
                        val newId = db.createConversation("New Chat")
                        _state.update { it.copy(syncedActiveConvId = newId) }
                    }
                }
                "SELECT_CHAT" -> {
                    val targetId = req.optLong("convId", -1L)
                    if (targetId > 0) _state.update { it.copy(syncedActiveConvId = targetId) }
                }
                "PUSH_CLIP" -> {
                    val clip = req.optString("clipText", "").trim()
                    if (clip.isNotEmpty()) {
                        prefs.edit().putString("shared_clip", clip).apply()
                        _state.update { it.copy(sharedClipboard = clip, sharedClipboardSource = peerName) }
                    }
                }
                "STOP_GEN" -> aiEngine.cancelGeneration()
                "SEND_PROMPT" -> {
                    val promptText = req.optString("prompt", "").trim()
                    val senderName = req.optString("deviceName", "Phone 2")
                    if (promptText.isNotEmpty() && !_state.value.syncedIsGenerating) {
                        scope.launch(Dispatchers.IO) {
                            runUnifiedGenerationOnMain(promptText, senderName)
                        }
                    }
                }
            }

            writer.println(buildMainStateJson().toString())
        }
    }

    suspend fun runUnifiedGenerationOnMain(rawPrompt: String, originDeviceName: String = localDeviceLabel) {
        val trimmed = rawPrompt.trim()
        if (trimmed.isEmpty() || _state.value.syncedIsGenerating) return

        val convId = _state.value.syncedActiveConvId
            ?: db.listConversations().firstOrNull()?.id
            ?: db.createConversation("New Chat")

        val taggedPrompt = if (originDeviceName == localDeviceLabel) trimmed else "[$originDeviceName] $trimmed"
        db.insertMessage(convId, "user", taggedPrompt)
        db.updateConversationTitleIfDefault(convId, trimmed)

        val updatedMsgs = db.getMessages(convId)
        _state.update {
            it.copy(
                syncedConversations = db.listConversations(),
                syncedActiveConvId = convId,
                syncedMessages = updatedMsgs,
                syncedStreamingReply = "",
                syncedIsGenerating = true
            )
        }

        val st = _state.value
        val memoryBlock = st.pinnedMemories.joinToString("\n") { "- $it" }
        val sysDirective = buildString {
            append(st.activePersona.systemPrompt)
            if (st.customSystemInstruction.isNotBlank()) {
                append("\n").append(st.customSystemInstruction)
            }
            if (memoryBlock.isNotEmpty()) {
                append("\nShared Memory:\n").append(memoryBlock)
            }
        }

        val turns = buildList {
            add(ChatTurn("system", sysDirective))
            updatedMsgs.forEach { add(ChatTurn(it.role, it.content)) }
        }

        val startMs = System.currentTimeMillis()
        var tokenCounter = 0
        val result = aiEngine.generateReply(turns, maxTokens = st.maxOutputTokens) { partial ->
            tokenCounter++
            val elapsedSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(150L)) / 1000f
            val tps = (tokenCounter / elapsedSec).coerceAtMost(150f)
            _state.update {
                it.copy(
                    syncedStreamingReply = partial,
                    lastTokensPerSec = tps,
                    peakTokensPerSec = maxOf(it.peakTokensPerSec, tps)
                )
            }
        }

        result.fold(
            onSuccess = { reply ->
                db.insertMessage(convId, "assistant", reply.ifBlank { "[Stopped]" })
                _state.update {
                    it.copy(
                        syncedConversations = db.listConversations(),
                        syncedMessages = db.getMessages(convId),
                        syncedStreamingReply = "",
                        syncedIsGenerating = false,
                        totalClusterTokens = it.totalClusterTokens + tokenCounter
                    )
                }
            },
            onFailure = { err ->
                db.insertMessage(convId, "assistant", "[Model Notice: ${err.message ?: "Load a GGUF model on Phone 1"}]")
                _state.update {
                    it.copy(
                        syncedConversations = db.listConversations(),
                        syncedMessages = db.getMessages(convId),
                        syncedStreamingReply = "",
                        syncedIsGenerating = false
                    )
                }
            }
        )
    }

    private fun buildMainStateJson(): JSONObject {
        val st = _state.value
        val localTel = resourceManager.telemetry.value
        val localPolicy = resourceManager.policyStore.policy.value
        val convId = st.syncedActiveConvId ?: db.listConversations().firstOrNull()?.id

        val convArr = JSONArray()
        db.listConversations().forEach { c ->
            convArr.put(JSONObject().apply {
                put("id", c.id)
                put("title", c.title)
                put("updatedAt", c.updatedAt)
            })
        }

        val msgArr = JSONArray()
        if (convId != null) {
            db.getMessages(convId).forEach { m ->
                msgArr.put(JSONObject().apply {
                    put("id", m.id)
                    put("conversationId", m.conversationId)
                    put("role", m.role)
                    put("content", m.content)
                    put("timestamp", m.timestamp)
                })
            }
        }

        val memArr = JSONArray()
        st.pinnedMemories.forEach { memArr.put(it) }

        return JSONObject().apply {
            put("hostId", identity.deviceId)
            put("hostName", localDeviceLabel)
            put("modelName", st.activeModelName)
            put("modelSizeMb", st.activeModelSizeMb)
            put("splitRatio", st.splitRatioLabel)
            put("p1Parts", st.phone1Parts)
            put("p2Parts", st.phone2Parts)
            put("totalParts", st.totalParts)
            put("p1AssignedMb", st.phone1AssignedMb)
            put("p2AssignedMb", st.phone2AssignedMb)
            put("tps", st.lastTokensPerSec.toDouble())
            put("peakTps", st.peakTokensPerSec.toDouble())
            put("totalTokens", st.totalClusterTokens)
            put("persona", st.activePersona.name)
            put("sharedClip", st.sharedClipboard)
            put("sharedClipSource", st.sharedClipboardSource)
            put("totalRamMb", localTel.totalRamMb)
            put("availRamMb", localTel.availableRamMb)
            put("sharedRamMb", localPolicy.maxRamShareMb)
            put("threads", localPolicy.maxCpuThreads)
            put("cpuScore", localCpuSpeedScore)
            put("battery", localTel.batteryPercent)
            put("charging", localTel.isCharging)
            put("thermal", localTel.thermalLabel)
            put("thermalCode", localTel.thermalStatusCode)
            put("mainLayers", st.mainLayerRange)
            put("partnerLayers", st.companionLayerRange)
            put("activeConvId", convId ?: -1L)
            put("conversations", convArr)
            put("messages", msgArr)
            put("streamingReply", st.syncedStreamingReply)
            put("isGenerating", st.syncedIsGenerating)
            put("memories", memArr)
        }
    }

    private fun startCompanionSyncLoop() {
        companionPollJob = scope.launch {
            var lastLoadedModelTag = ""
            while (isActive && _state.value.role == DeviceAppRole.COMPANION_DEVICE) {
                var targetIp = _state.value.connectedHostIp
                if (targetIp.isBlank()) {
                    val pairedHost = trustedRegistry.devices.value
                        .firstOrNull { !it.isRevoked && !it.lastKnownHost.isNullOrBlank() }?.lastKnownHost
                    if (!pairedHost.isNullOrBlank()) {
                        targetIp = pairedHost
                        _state.update { it.copy(connectedHostIp = pairedHost) }
                    } else {
                        val scanned = pairingManager.scanForQuickPairHosts(1_200).firstOrNull()
                        if (scanned != null) {
                            targetIp = scanned.hostIp
                            setCompanionTargetHost(scanned.hostIp)
                        }
                    }
                }

                if (targetIp.isNotBlank()) {
                    val ok = sendCompanionRpc(targetIp, JSONObject().apply { put("action", "SYNC") })
                    val currentTag = "${_state.value.activeModelName}:${_state.value.splitRatioLabel}"
                    // Pull ONLY Phone 2's needed weight slice on-demand when model or ratio changes, or right when generation starts
                    if (ok && _state.value.activeModelSizeMb > 0L && (currentTag != lastLoadedModelTag || _state.value.syncedIsGenerating)) {
                        lastLoadedModelTag = currentTag
                        prefetchNeededShardIntoPartnerRam(targetIp)
                    }
                }
                delay(if (_state.value.syncedIsGenerating) 200L else 1_500L)
            }
        }
    }

    suspend fun sendCompanionAction(
        action: String,
        prompt: String = "",
        convId: Long = -1L,
        memoryNote: String = "",
        clipboardText: String = ""
    ): Boolean {
        val hostIp = _state.value.connectedHostIp
        if (hostIp.isBlank()) return false
        val payload = JSONObject().apply {
            put("action", action)
            if (prompt.isNotEmpty()) put("prompt", prompt)
            if (convId > 0) put("convId", convId)
            if (memoryNote.isNotEmpty()) put("addMemory", memoryNote)
            if (clipboardText.isNotEmpty()) put("clipText", clipboardText)
        }
        return sendCompanionRpc(hostIp, payload)
    }

    private fun sendCompanionRpc(hostIp: String, payload: JSONObject): Boolean {
        return try {
            val tel = resourceManager.telemetry.value
            val pol = resourceManager.policyStore.policy.value
            payload.put("deskCode", _state.value.deskCode)
            payload.put("deviceId", identity.deviceId)
            payload.put("deviceName", localDeviceLabel)
            payload.put("ip", pairingManager.detectLocalWifiIpv4() ?: "")
            payload.put("totalRamMb", tel.totalRamMb)
            payload.put("availRamMb", tel.availableRamMb)
            payload.put("sharedRamMb", pol.maxRamShareMb)
            payload.put("threads", pol.maxCpuThreads)
            payload.put("cpuScore", localCpuSpeedScore)
            payload.put("battery", tel.batteryPercent)
            payload.put("charging", tel.isCharging)
            payload.put("thermal", tel.thermalLabel)
            payload.put("thermalCode", tel.thermalStatusCode)
            payload.put("bufferedShardMb", _state.value.partnerBufferedShardMb.toDouble())

            val t0 = System.currentTimeMillis()
            Socket().use { sock ->
                sock.tcpNoDelay = true
                sock.connect(InetSocketAddress(hostIp, SYNC_PORT), 2_000)
                sock.soTimeout = 4_000
                val writer = PrintWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8), true)
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                writer.println(payload.toString())
                val respLine = reader.readLine() ?: return false
                val ping = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                val resp = JSONObject(respLine)

                if (resp.optString("error") == "DESK_CODE_MISMATCH") {
                    _state.update {
                        it.copy(
                            isPeerConnected = false,
                            partner = null,
                            statusNote = "Desk Code mismatch with Phone 1 (check 4-digit code)."
                        )
                    }
                    return false
                }

                val convs = mutableListOf<ConversationSummary>()
                val cArr = resp.optJSONArray("conversations") ?: JSONArray()
                for (i in 0 until cArr.length()) {
                    val o = cArr.getJSONObject(i)
                    convs.add(ConversationSummary(o.getLong("id"), o.getString("title"), o.getLong("updatedAt")))
                }

                val msgs = mutableListOf<StoredMessage>()
                val mArr = resp.optJSONArray("messages") ?: JSONArray()
                for (i in 0 until mArr.length()) {
                    val o = mArr.getJSONObject(i)
                    msgs.add(
                        StoredMessage(
                            id = o.getLong("id"),
                            conversationId = o.getLong("conversationId"),
                            role = o.getString("role"),
                            content = o.getString("content"),
                            timestamp = o.getLong("timestamp")
                        )
                    )
                }

                val mems = mutableListOf<String>()
                val memArr = resp.optJSONArray("memories") ?: JSONArray()
                for (i in 0 until memArr.length()) mems.add(memArr.getString(i))

                val hostId = resp.optString("hostId", hostIp)
                val hostTotalRam = resp.optLong("totalRamMb", 0L)
                val hostAvailRam = resp.optLong("availRamMb", 0L)
                val hostSnap = PeerResourceSnapshot(
                    deviceId = hostId,
                    deviceName = resp.optString("hostName", "Phone 1"),
                    hostIp = hostIp,
                    isConnected = true,
                    totalRamMb = hostTotalRam,
                    availableRamMb = hostAvailRam,
                    sharedRamMb = resp.optInt("sharedRamMb", 2048),
                    utilizedRamMb = (hostTotalRam - hostAvailRam).coerceAtLeast(0L),
                    allocatedThreads = resp.optInt("threads", 4),
                    cpuSpeedScore = resp.optInt("cpuScore", 100),
                    batteryPercent = resp.optInt("battery", 100),
                    isCharging = resp.optBoolean("charging", false),
                    thermalLabel = resp.optString("thermal", "Normal"),
                    thermalCode = resp.optInt("thermalCode", 0),
                    assignedLayerRange = resp.optString("mainLayers", "Layers 0–15"),
                    pingMs = ping,
                    lastSeenMs = System.currentTimeMillis()
                )

                val remotePersona = try {
                    AiPersona.valueOf(resp.optString("persona", AiPersona.BALANCED.name))
                } catch (_: Exception) {
                    _state.value.activePersona
                }

                _state.update {
                    it.copy(
                        isPeerConnected = true,
                        connectedHostName = hostSnap.deviceName,
                        partner = hostSnap,
                        activeModelName = resp.optString("modelName", "Main Model"),
                        activeModelSizeMb = resp.optLong("modelSizeMb", 0L),
                        splitRatioLabel = resp.optString("splitRatio", "1 : 1"),
                        phone1Parts = resp.optInt("p1Parts", 1),
                        phone2Parts = resp.optInt("p2Parts", 1),
                        totalParts = resp.optInt("totalParts", 2),
                        phone1AssignedMb = resp.optLong("p1AssignedMb", 0L),
                        phone2AssignedMb = resp.optLong("p2AssignedMb", 0L),
                        activePersona = remotePersona,
                        sharedClipboard = resp.optString("sharedClip", it.sharedClipboard),
                        sharedClipboardSource = resp.optString("sharedClipSource", it.sharedClipboardSource),
                        lastTokensPerSec = resp.optDouble("tps", 0.0).toFloat(),
                        peakTokensPerSec = resp.optDouble("peakTps", 0.0).toFloat(),
                        totalClusterTokens = resp.optLong("totalTokens", 0L),
                        mainLayerRange = resp.optString("mainLayers", "Layers 0–15"),
                        companionLayerRange = resp.optString("partnerLayers", "Layers 16–31"),
                        syncedActiveConvId = resp.optLong("activeConvId", -1L).takeIf { id -> id > 0 },
                        syncedConversations = convs,
                        syncedMessages = msgs,
                        syncedStreamingReply = resp.optString("streamingReply", ""),
                        syncedIsGenerating = resp.optBoolean("isGenerating", false),
                        pinnedMemories = mems
                    )
                }
            }
            true
        } catch (_: Exception) {
            _state.update { it.copy(isPeerConnected = false, partner = null) }
            false
        }
    }

    private fun measureLocalCpuSpeedScore(): Int {
        return try {
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
            var peakMhz = 1800
            for (i in 0 until cores) {
                val f = File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
                if (f.exists()) {
                    val mhz = (f.readText().trim().toLongOrNull() ?: 0L) / 1000L
                    if (mhz > peakMhz) peakMhz = mhz.toInt()
                }
            }
            ((cores * peakMhz) / 100).coerceIn(40, 400)
        } catch (_: Exception) {
            100
        }
    }

    private fun closeSockets() {
        try {
            controlServerSocket?.close()
        } catch (_: Exception) {
        } finally {
            controlServerSocket = null
        }
        try {
            shardServerSocket?.close()
        } catch (_: Exception) {
        } finally {
            shardServerSocket = null
        }
    }

    private fun loadSavedRole(): DeviceAppRole {
        val raw = prefs.getString("device_role", DeviceAppRole.UNSET.name) ?: DeviceAppRole.UNSET.name
        return try {
            DeviceAppRole.valueOf(raw)
        } catch (_: Exception) {
            DeviceAppRole.UNSET
        }
    }

    private fun loadSavedDeskMode(): CompanionDeskMode {
        val raw = prefs.getString("companion_desk_mode", CompanionDeskMode.COMPUTE_AND_CHAT.name) ?: CompanionDeskMode.COMPUTE_AND_CHAT.name
        return try {
            CompanionDeskMode.valueOf(raw)
        } catch (_: Exception) {
            CompanionDeskMode.COMPUTE_AND_CHAT
        }
    }

    private fun loadSavedPersona(): AiPersona {
        val raw = prefs.getString("ai_persona", AiPersona.BALANCED.name) ?: AiPersona.BALANCED.name
        return try {
            AiPersona.valueOf(raw)
        } catch (_: Exception) {
            AiPersona.BALANCED
        }
    }

    private fun loadSavedMemories(): List<String> {
        val raw = prefs.getString("pinned_memories_json", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { idx -> arr.getString(idx) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveMemories(list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs.edit().putString("pinned_memories_json", arr.toString()).apply()
    }

    companion object {
        const val SYNC_PORT = 8769
        const val SHARD_STREAM_PORT = 8770
    }
}
