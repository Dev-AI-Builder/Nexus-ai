package com.nexusai.server.resources

import android.content.Context
import android.os.PowerManager
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.security.TrustedDeviceRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ActiveComputeLease(
    val leaseId: String,
    val coordinatorDeviceId: String,
    val coordinatorName: String,
    val allocatedThreads: Int,
    val allocatedRamMb: Int,
    val startedAtMs: Long,
    val purpose: String
)

data class SafeguardEvaluation(
    val canShareNow: Boolean,
    val blockingReason: String?
)

class ResourceManager(
    context: Context,
    private val trustedRegistry: TrustedDeviceRegistry
) {
    val policyStore = ResourcePolicyStore(context)
    private val telemetryMonitor = DeviceTelemetryMonitor(context)

    private val _telemetry = MutableStateFlow(telemetryMonitor.sample())
    val telemetry: StateFlow<LiveTelemetry> = _telemetry.asStateFlow()

    private val _activeLease = MutableStateFlow<ActiveComputeLease?>(null)
    val activeLease: StateFlow<ActiveComputeLease?> = _activeLease.asStateFlow()

    private val _lastEvaluation = MutableStateFlow(SafeguardEvaluation(false, "Resource sharing is OFF."))
    val lastEvaluation: StateFlow<SafeguardEvaluation> = _lastEvaluation.asStateFlow()

    fun refreshAndEnforceSafeguards(): SafeguardEvaluation {
        val currentTelemetry = telemetryMonitor.sample()
        _telemetry.value = currentTelemetry
        val policy = policyStore.policy.value

        val eval = evaluateSafeguards(policy, currentTelemetry)
        _lastEvaluation.value = eval

        if (!eval.canShareNow && _activeLease.value != null) {
            val revokedLease = _activeLease.value
            _activeLease.value = null
            ServiceLogger.warn(
                "Auto-paused active compute lease (${revokedLease?.leaseId}):${eval.blockingReason}"
            )
        }
        return eval
    }

    fun requestComputeLease(
        coordinatorDeviceId: String,
        requestedThreads: Int,
        requestedRamMb: Int,
        purpose: String
    ): Result<ActiveComputeLease> {
        val device = trustedRegistry.getActiveDevice(coordinatorDeviceId)
            ?: return Result.failure(SecurityException("Untrusted or revoked coordinator device."))

        if (!device.permissions.allowResourceSharing) {
            return Result.failure(SecurityException("Resource sharing permission is OFF for ${device.deviceName}."))
        }

        val eval = refreshAndEnforceSafeguards()
        if (!eval.canShareNow) {
            return Result.failure(IllegalStateException(eval.blockingReason ?: "Safeguard check failed."))
        }

        val policy = policyStore.policy.value
        val grantedThreads = requestedThreads.coerceAtMost(policy.maxCpuThreads)
        val grantedRam = requestedRamMb.coerceAtMost(policy.maxRamShareMb)

        val lease = ActiveComputeLease(
            leaseId = "lease-${System.currentTimeMillis()}",
            coordinatorDeviceId = device.deviceId,
            coordinatorName = device.deviceName,
            allocatedThreads = grantedThreads,
            allocatedRamMb = grantedRam,
            startedAtMs = System.currentTimeMillis(),
            purpose = purpose.take(64)
        )
        _activeLease.value = lease
        ServiceLogger.info(
            "Granted voluntary compute lease to ${device.deviceName} (${grantedThreads}T,${grantedRam}MB)."
        )
        return Result.success(lease)
    }

    fun emergencyStopAllSharing() {
        _activeLease.value = null
        policyStore.forceDisableImmediately()
        refreshAndEnforceSafeguards()
        ServiceLogger.warn("EMERGENCY STOP: Companion owner terminated all resource sharing.")
    }

    companion object {
        fun evaluateSafeguards(
            policy: ResourceSharingPolicy,
            telemetry: LiveTelemetry
        ): SafeguardEvaluation {
            if (!policy.isSharingEnabled) {
                return SafeguardEvaluation(false, "Resource sharing is OFF by owner policy.")
            }
            if (policy.wifiOnly && !telemetry.isWifiConnected) {
                return SafeguardEvaluation(false, "Paused: Wi-Fi-only policy active and Wi-Fi is disconnected.")
            }
            if (policy.requireCharging && !telemetry.isCharging) {
                return SafeguardEvaluation(false, "Paused: Device is running on battery (charger required).")
            }
            if (telemetry.batteryPercent < policy.minBatteryPercent) {
                return SafeguardEvaluation(
                    false,
                    "Paused: Battery ${telemetry.batteryPercent}% is below minimum ${policy.minBatteryPercent}%."
                )
            }
            if (policy.pauseOnThermalThrottle &&
                telemetry.thermalStatusCode >= PowerManager.THERMAL_STATUS_SEVERE
            ) {
                return SafeguardEvaluation(
                    false,
                    "Paused: Thermal protection triggered (${telemetry.thermalLabel})."
                )
            }
            val requiredFreeRam = policy.maxRamShareMb + 350L // Always preserve 350 MB headroom for Android OS
            if (telemetry.availableRamMb < requiredFreeRam) {
                return SafeguardEvaluation(
                    false,
                    "Paused: Free RAM (${telemetry.availableRamMb} MB) below safe reserve (${requiredFreeRam} MB)."
                )
            }
            return SafeguardEvaluation(true, null)
        }
    }
}
