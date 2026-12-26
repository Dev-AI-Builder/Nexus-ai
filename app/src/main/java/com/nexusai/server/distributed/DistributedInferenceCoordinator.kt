package com.nexusai.server.distributed

import android.content.Context
import com.nexusai.server.device.DeviceInfoProvider
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.model.InstalledModel
import com.nexusai.server.model.ModelValidator
import com.nexusai.server.security.DeviceIdentityManager
import com.nexusai.server.security.TrustedDeviceRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File

enum class DistributedSessionState {
    IDLE_LOCAL_DEFAULT,
    PLANNING_SHARDS,
    READY_EXPERIMENTAL,
    RUNNING_PIPELINE,
    FALLBACK_TO_LOCAL,
    ERROR
}

data class DistributedUiState(
    val isExperimentalEnabled: Boolean = false,
    val status: DistributedSessionState = DistributedSessionState.IDLE_LOCAL_DEFAULT,
    val activeManifest: ModelPartitionManifest? = null,
    val eligibleCompanionCount: Int = 0,
    val lastNetworkOverheadMs: Long = 0L,
    val fallbackReason: String? = null,
    val statusNote: String = "Local single-device inference is active by default."
)

class DistributedInferenceCoordinator(
    context: Context,
    private val trustedRegistry: TrustedDeviceRegistry
) {
    private val deviceInfoProvider = DeviceInfoProvider(context)
    private val identityManager = DeviceIdentityManager()

    private val _state = MutableStateFlow(DistributedUiState())
    val state: StateFlow<DistributedUiState> = _state.asStateFlow()

    fun setExperimentalModeEnabled(enabled: Boolean) {
        if (!enabled) {
            cancelAndResetToLocal("User disabled experimental distributed inference; local mode restored.")
            return
        }
        val eligible = LayerPartitionPlanner.filterEligibleCompanions(trustedRegistry.devices.value)
        _state.update {
            it.copy(
                isExperimentalEnabled = true,
                eligibleCompanionCount = eligible.size,
                fallbackReason = null,
                statusNote = if (eligible.isEmpty()) {
                    "Enabled (EXPERIMENTAL): Pair a companion and enable both Resource Sharing & Distributed Inference permissions."
                } else {
                    "Enabled (EXPERIMENTAL): ${eligible.size} authorized companion(s) eligible."
                }
            )
        }
        ServiceLogger.info("Distributed inference (EXPERIMENTAL) toggled ON.")
    }

    suspend fun prepareDistributedSession(
        model: InstalledModel,
        totalLayers: Int = 24,
        hiddenDim: Int = 896,
        vocabSize: Int = 151936
    ): Result<ModelPartitionManifest> = withContext(Dispatchers.IO) {
        if (!_state.value.isExperimentalEnabled) {
            return@withContext Result.failure(IllegalStateException("Distributed inference is OFF."))
        }

        _state.update { it.copy(status = DistributedSessionState.PLANNING_SHARDS, fallbackReason = null) }

        val eligibleDevices = LayerPartitionPlanner.filterEligibleCompanions(trustedRegistry.devices.value)
        if (eligibleDevices.isEmpty()) {
            val reason = "No paired companions have both Distributed Inference and Resource Sharing permissions enabled."
            fallbackToLocal(reason)
            return@withContext Result.failure(IllegalStateException(reason))
        }

        val sha256 = ModelValidator.computeSha256(File(model.absolutePath))
        val localIdentity = identityManager.getOrCreateIdentity()
        val localSnap = deviceInfoProvider.getSnapshot()

        val coordCap = NodeComputeCapacity(
            deviceId = localIdentity.deviceId,
            deviceName = "${localIdentity.deviceName} (Coordinator)",
            isCoordinator = true,
            availableRamMb = localSnap.availableRamMb,
            cpuThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
            estimatedRttMs = 0
        )

        // Conservative capacity defaults until live companion handshake updates telemetry
        val companionCaps = eligibleDevices.map { dev ->
            NodeComputeCapacity(
                deviceId = dev.deviceId,
                deviceName = dev.deviceName,
                isCoordinator = false,
                availableRamMb = 768L,
                cpuThreads = 2,
                estimatedRttMs = 18
            )
        }

        val planResult = LayerPartitionPlanner.createPlan(
            modelFileName = model.fileName,
            modelSha256 = sha256,
            totalLayers = totalLayers,
            hiddenDimension = hiddenDim,
            vocabSize = vocabSize,
            totalModelRamMb = model.estimatedRamMb.toInt(),
            contextLength = 1024,
            coordinator = coordCap,
            companions = companionCaps
        )

        planResult.fold(
            onSuccess = { manifest ->
                _state.update {
                    it.copy(
                        status = DistributedSessionState.READY_EXPERIMENTAL,
                        activeManifest = manifest,
                        eligibleCompanionCount = eligibleDevices.size,
                        statusNote = "EXPERIMENTAL partition ready across ${manifest.shards.size} devices (${manifest.totalLayers} layers)."
                    )
                }
                ServiceLogger.info("Prepared distributed manifest ${manifest.sessionId} (${manifest.shards.size} shards).")
                Result.success(manifest)
            },
            onFailure = { err ->
                fallbackToLocal(err.message ?: "Partition planning failed.")
                Result.failure(err)
            }
        )
    }

    fun fallbackToLocal(reason: String) {
        _state.update {
            it.copy(
                status = DistributedSessionState.FALLBACK_TO_LOCAL,
                activeManifest = null,
                fallbackReason = reason,
                statusNote = "Fell back to local single-device inference: $reason"
            )
        }
        ServiceLogger.warn("Distributed inference fallback to local: $reason")
    }

    fun cancelAndResetToLocal(note: String = "Local single-device inference is active by default.") {
        _state.update {
            it.copy(
                isExperimentalEnabled = false,
                status = DistributedSessionState.IDLE_LOCAL_DEFAULT,
                activeManifest = null,
                fallbackReason = null,
                statusNote = note
            )
        }
    }
}
