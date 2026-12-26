package com.nexusai.server.resources

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ResourceSharingPolicy(
    // Strictly OFF by default — requires explicit owner opt-in
    val isSharingEnabled: Boolean = false,
    val maxCpuThreads: Int = 4,
    val maxRamShareMb: Int = 1024,
    val minBatteryPercent: Int = 25,
    val requireCharging: Boolean = false,
    val pauseOnThermalThrottle: Boolean = true,
    val wifiOnly: Boolean = true,
    val lastConsentTimestampMs: Long = 0L
)

class ResourcePolicyStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val deviceMaxSupportedRamMb: Int = computeDeviceMaxSupportedRamMb(appContext)
    val deviceMaxCpuCores: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    private val _policy = MutableStateFlow(loadFromPrefs())
    val policy: StateFlow<ResourceSharingPolicy> = _policy.asStateFlow()

    private fun loadFromPrefs(): ResourceSharingPolicy {
        val defaultShareMb = ((deviceMaxSupportedRamMb * 0.80).toInt()).coerceIn(128, deviceMaxSupportedRamMb)
        val savedRam = if (prefs.contains(KEY_RAM_MB)) {
            prefs.getInt(KEY_RAM_MB, defaultShareMb)
        } else {
            defaultShareMb
        }
        return ResourceSharingPolicy(
            isSharingEnabled = prefs.getBoolean(KEY_ENABLED, false),
            maxCpuThreads = prefs.getInt(KEY_CPU_THREADS, deviceMaxCpuCores.coerceAtMost(6)).coerceIn(1, deviceMaxCpuCores),
            maxRamShareMb = savedRam.coerceIn(128, deviceMaxSupportedRamMb),
            minBatteryPercent = prefs.getInt(KEY_MIN_BATTERY, 25).coerceIn(10, 90),
            requireCharging = prefs.getBoolean(KEY_REQUIRE_CHARGING, false),
            pauseOnThermalThrottle = prefs.getBoolean(KEY_PAUSE_THERMAL, true),
            wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, true),
            lastConsentTimestampMs = prefs.getLong(KEY_CONSENT_TS, 0L)
        )
    }

    @Synchronized
    fun updatePolicy(updated: ResourceSharingPolicy) {
        val sanitized = updated.copy(
            maxCpuThreads = updated.maxCpuThreads.coerceIn(1, deviceMaxCpuCores),
            maxRamShareMb = updated.maxRamShareMb.coerceIn(128, deviceMaxSupportedRamMb),
            minBatteryPercent = updated.minBatteryPercent.coerceIn(10, 90),
            lastConsentTimestampMs = if (updated.isSharingEnabled) {
                System.currentTimeMillis()
            } else {
                0L
            }
        )
        prefs.edit()
            .putBoolean(KEY_ENABLED, sanitized.isSharingEnabled)
            .putInt(KEY_CPU_THREADS, sanitized.maxCpuThreads)
            .putInt(KEY_RAM_MB, sanitized.maxRamShareMb)
            .putInt(KEY_MIN_BATTERY, sanitized.minBatteryPercent)
            .putBoolean(KEY_REQUIRE_CHARGING, sanitized.requireCharging)
            .putBoolean(KEY_PAUSE_THERMAL, sanitized.pauseOnThermalThrottle)
            .putBoolean(KEY_WIFI_ONLY, sanitized.wifiOnly)
            .putLong(KEY_CONSENT_TS, sanitized.lastConsentTimestampMs)
            .apply()
        _policy.value = sanitized
    }

    @Synchronized
    fun forceDisableImmediately() {
        updatePolicy(_policy.value.copy(isSharingEnabled = false, lastConsentTimestampMs = 0L))
    }

    companion object {
        private const val PREFS_NAME = "nexus_resource_policy_v2"
        private const val KEY_ENABLED = "sharing_enabled"
        private const val KEY_CPU_THREADS = "max_cpu_threads"
        private const val KEY_RAM_MB = "max_ram_mb"
        private const val KEY_MIN_BATTERY = "min_battery_pct"
        private const val KEY_REQUIRE_CHARGING = "require_charging"
        private const val KEY_PAUSE_THERMAL = "pause_thermal"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_CONSENT_TS = "consent_ts"

        fun computeDeviceMaxSupportedRamMb(context: Context): Int {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            val totalMb = (mi.totalMem / (1024L * 1024L)).toInt()
            // Maximum physical RAM the device can support while keeping minimal kernel/OS headroom (~220 MB)
            return if (totalMb > 512) (totalMb - 220).coerceAtLeast(256) else 2048
        }
    }
}
