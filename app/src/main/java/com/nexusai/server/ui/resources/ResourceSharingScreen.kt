package com.nexusai.server.ui.resources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ResourceSharingScreen(
    resourceViewModel: ResourceViewModel,
    modifier: Modifier = Modifier
) {
    val policy by resourceViewModel.policy.collectAsStateWithLifecycle()
    val telemetry by resourceViewModel.telemetry.collectAsStateWithLifecycle()
    val activeLease by resourceViewModel.activeLease.collectAsStateWithLifecycle()
    val eval by resourceViewModel.evaluation.collectAsStateWithLifecycle()

    var showConsentDialog by remember { mutableStateOf(false) }

    // Dynamic upper bound based on this specific phone's total physical RAM hardware
    val maxSupportedRamMb = remember(telemetry.totalRamMb) {
        if (telemetry.totalRamMb > 512L) {
            (telemetry.totalRamMb - 220L).toInt().coerceAtLeast(256)
        } else {
            policy.maxRamShareMb.coerceAtLeast(1024)
        }
    }
    val currentSharedRamMb = policy.maxRamShareMb.coerceIn(128, maxSupportedRamMb)
    val sharedGb = currentSharedRamMb / 1024f
    val maxSupportedGb = maxSupportedRamMb / 1024f
    val sharePercent = ((currentSharedRamMb.toFloat() / maxSupportedRamMb.toFloat()) * 100f).roundToInt()
    val keptForOsMb = (telemetry.totalRamMb - currentSharedRamMb).coerceAtLeast(0L)

    if (showConsentDialog) {
        AlertDialog(
            onDismissRequest = { showConsentDialog = false },
            title = { Text("Enable Voluntary Resource Sharing?") },
            text = {
                Text(
                    String.format(
                        Locale.US,
                        "Only explicitly authorized paired coordinators on Wi-Fi can request compute within your chosen slider limit " +
                            "(%d CPU threads, %d MB / %.2f GB RAM). You can adjust the slider or stop sharing anytime.",
                        policy.maxCpuThreads,
                        currentSharedRamMb,
                        sharedGb
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    resourceViewModel.setSharingEnabledWithConsent(true)
                    showConsentDialog = false
                }) {
                    Text("I Agree & Enable")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConsentDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Device RAM & Resource Sharing",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            TextButton(onClick = { resourceViewModel.refresh() }) {
                Text("Refresh")
            }
        }

        // 1. User-Controlled RAM Share Slider (Bounded only by this device's hardware limit)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Shared RAM Allocation", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        text = String.format(Locale.US, "%d MB (%.2f GB)", currentSharedRamMb, sharedGb),
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Slider(
                    value = currentSharedRamMb.toFloat(),
                    onValueChange = { rawValue ->
                        val steppedMb = ((rawValue / 32f).roundToInt() * 32).coerceIn(128, maxSupportedRamMb)
                        resourceViewModel.updateLimits(maxRamShareMb = steppedMb)
                    },
                    valueRange = 128f..maxSupportedRamMb.toFloat(),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Min: 128 MB",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "$sharePercent% of Device Max • OS Keep: $keptForOsMb MB",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = String.format(Locale.US, "Max: %d MB (%.2f GB)", maxSupportedRamMb, maxSupportedGb),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 2. Master Consent Toggle + Emergency Stop
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (policy.isSharingEnabled) "Resource Sharing: ENABLED" else "Resource Sharing: OFF (Default)",
                            fontWeight = FontWeight.Bold,
                            color = if (policy.isSharingEnabled) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (eval.canShareNow) {
                                "Ready to share $currentSharedRamMb MB with paired cluster"
                            } else {
                                eval.blockingReason ?: "Inactive"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = policy.isSharingEnabled,
                        onCheckedChange = { wantEnable ->
                            if (wantEnable) {
                                showConsentDialog = true
                            } else {
                                resourceViewModel.setSharingEnabledWithConsent(false)
                            }
                        }
                    )
                }

                if (policy.isSharingEnabled || activeLease != null) {
                    Button(
                        onClick = { resourceViewModel.emergencyStop() },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("STOP ALL SHARING IMMEDIATELY")
                    }
                }
            }
        }

        // 3. Active Lease Monitor
        activeLease?.let { lease ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                shape = RoundedCornerShape(10.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Active Compute Lease: ${lease.coordinatorName}",
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = "Allocated: ${lease.allocatedThreads} CPU threads | ${lease.allocatedRamMb} MB RAM",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "Task: ${lease.purpose}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // 4. Live Hardware Telemetry
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Live Device Hardware Telemetry", fontWeight = FontWeight.SemiBold)
                Text(
                    text = String.format(
                        Locale.US,
                        "Battery: %d%% (%s) | Temp: %.1f°C",
                        telemetry.batteryPercent,
                        if (telemetry.isCharging) "Charging" else "On Battery",
                        telemetry.batteryTempCelsius
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "Thermal State: ${telemetry.thermalLabel} | Wi-Fi: ${if (telemetry.isWifiConnected) "Connected" else "Disconnected"}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "Free RAM: ${telemetry.availableRamMb} MB / Total Hardware RAM: ${telemetry.totalRamMb} MB",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // 5. CPU & Battery Safeguards
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("CPU & Battery Safeguards", fontWeight = FontWeight.SemiBold)

                Text("Max CPU Threads Shared: ${policy.maxCpuThreads}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 4, 6).forEach { threads ->
                        FilterChip(
                            selected = policy.maxCpuThreads == threads,
                            onClick = { resourceViewModel.updateLimits(maxCpuThreads = threads) },
                            label = { Text("$threads Threads", fontSize = 12.sp) }
                        )
                    }
                }

                Text("Minimum Battery Level: ${policy.minBatteryPercent}%", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 25, 35, 50).forEach { pct ->
                        FilterChip(
                            selected = policy.minBatteryPercent == pct,
                            onClick = { resourceViewModel.updateLimits(minBatteryPercent = pct) },
                            label = { Text("$pct%", fontSize = 12.sp) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Pause unless charger connected", style = MaterialTheme.typography.bodySmall)
                    Switch(
                        checked = policy.requireCharging,
                        onCheckedChange = { resourceViewModel.updateLimits(requireCharging = it) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Auto-pause on thermal throttling", style = MaterialTheme.typography.bodySmall)
                    Switch(
                        checked = policy.pauseOnThermalThrottle,
                        onCheckedChange = { resourceViewModel.updateLimits(pauseOnThermalThrottle = it) }
                    )
                }
            }
        }
    }
}
