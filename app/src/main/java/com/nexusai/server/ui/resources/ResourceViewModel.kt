package com.nexusai.server.ui.resources

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.resources.ActiveComputeLease
import com.nexusai.server.resources.LiveTelemetry
import com.nexusai.server.resources.ResourceManager
import com.nexusai.server.resources.ResourceSharingPolicy
import com.nexusai.server.resources.SafeguardEvaluation
import com.nexusai.server.NexusApplication
import kotlinx.coroutines.flow.StateFlow

class ResourceViewModel(application: Application) : AndroidViewModel(application) {

    val resourceManager: ResourceManager = (application as NexusApplication).core.resourceManager

    val policy: StateFlow<ResourceSharingPolicy> = resourceManager.policyStore.policy
    val telemetry: StateFlow<LiveTelemetry> = resourceManager.telemetry
    val activeLease: StateFlow<ActiveComputeLease?> = resourceManager.activeLease
    val evaluation: StateFlow<SafeguardEvaluation> = resourceManager.lastEvaluation

    init {
        resourceManager.refreshAndEnforceSafeguards()
    }

    fun refresh() {
        resourceManager.refreshAndEnforceSafeguards()
    }

    fun setSharingEnabledWithConsent(enabled: Boolean) {
        val current = policy.value
        resourceManager.policyStore.updatePolicy(current.copy(isSharingEnabled = enabled))
        resourceManager.refreshAndEnforceSafeguards()
        if (enabled) {
            ServiceLogger.info("Owner explicitly enabled voluntary resource sharing.")
        } else {
            ServiceLogger.info("Owner turned OFF voluntary resource sharing.")
        }
    }

    fun updateLimits(
        maxCpuThreads: Int = policy.value.maxCpuThreads,
        maxRamShareMb: Int = policy.value.maxRamShareMb,
        minBatteryPercent: Int = policy.value.minBatteryPercent,
        requireCharging: Boolean = policy.value.requireCharging,
        pauseOnThermalThrottle: Boolean = policy.value.pauseOnThermalThrottle
    ) {
        val updated = policy.value.copy(
            maxCpuThreads = maxCpuThreads,
            maxRamShareMb = maxRamShareMb,
            minBatteryPercent = minBatteryPercent,
            requireCharging = requireCharging,
            pauseOnThermalThrottle = pauseOnThermalThrottle
        )
        resourceManager.policyStore.updatePolicy(updated)
        resourceManager.refreshAndEnforceSafeguards()
    }

    fun emergencyStop() {
        resourceManager.emergencyStopAllSharing()
    }
}
