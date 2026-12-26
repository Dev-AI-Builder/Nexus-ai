package com.nexusai.server

import android.os.PowerManager
import com.nexusai.server.resources.LiveTelemetry
import com.nexusai.server.resources.ResourceManager
import com.nexusai.server.resources.ResourceSharingPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceSafeguardTest {

    private fun healthyTelemetry() = LiveTelemetry(
        batteryPercent = 80,
        isCharging = true,
        batteryTempCelsius = 33.0f,
        thermalStatusCode = PowerManager.THERMAL_STATUS_NONE,
        thermalLabel = "Normal",
        availableRamMb = 1800L,
        totalRamMb = 4096L,
        isWifiConnected = true
    )

    @Test
    fun `default policy blocks sharing until explicitly enabled`() {
        val policy = ResourceSharingPolicy()
        val eval = ResourceManager.evaluateSafeguards(policy, healthyTelemetry())
        assertFalse(eval.canShareNow)
        assertTrue(eval.blockingReason!!.contains("OFF"))
    }

    @Test
    fun `blocks sharing when battery drops below minimum or thermal severe`() {
        val enabledPolicy = ResourceSharingPolicy(
            isSharingEnabled = true,
            minBatteryPercent = 40,
            requireCharging = false,
            pauseOnThermalThrottle = true
        )

        val lowBatt = healthyTelemetry().copy(batteryPercent = 30)
        assertFalse(ResourceManager.evaluateSafeguards(enabledPolicy, lowBatt).canShareNow)

        val hotDevice = healthyTelemetry().copy(thermalStatusCode = PowerManager.THERMAL_STATUS_SEVERE)
        assertFalse(ResourceManager.evaluateSafeguards(enabledPolicy, hotDevice).canShareNow)

        assertTrue(ResourceManager.evaluateSafeguards(enabledPolicy, healthyTelemetry()).canShareNow)
    }
}
