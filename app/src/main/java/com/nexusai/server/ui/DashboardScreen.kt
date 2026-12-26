package com.nexusai.server.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexusai.server.NexusApplication
import com.nexusai.server.ui.theme.GeminiBlue
import com.nexusai.server.ui.theme.GeminiPillBorderBrush
import com.nexusai.server.ui.theme.GeminiSparkleBrush
import com.nexusai.server.ui.theme.GeminiViolet
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    onRequestNotificationPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val core = (context.applicationContext as NexusApplication).core
    val scope = rememberCoroutineScope()

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val engineState by core.aiEngine.state.collectAsStateWithLifecycle()
    val syncState by core.syncEngine.state.collectAsStateWithLifecycle()
    val trustedDevices by core.trustedRegistry.devices.collectAsStateWithLifecycle()
    val resourcePolicy by core.resourceManager.policyStore.policy.collectAsStateWithLifecycle()
    val telemetry by core.resourceManager.telemetry.collectAsStateWithLifecycle()
    val networkConfig by core.networkManager.policyStore.config.collectAsStateWithLifecycle()
    val hubState by core.deviceHubManager.state.collectAsStateWithLifecycle()

    val status = state.coordinatorStatus
    val device = state.deviceSnapshot
    val partner = syncState.partner?.takeIf { it.isConnected }

    var backupPassphrase by remember { mutableStateOf("") }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val res = core.backupManager.exportEncryptedBackup(uri, backupPassphrase)
                backupStatus = res.getOrElse { "Export failed: ${it.message}" }
                backupPassphrase = ""
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            pendingRestoreUri = uri
        }
    }

    pendingRestoreUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingRestoreUri = null },
            title = { Text("Confirm Encrypted Restore", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold) },
            text = {
                Text("Verifies SHA-256 integrity, decrypts conversations with your passphrase, and imports them locally.")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRestoreUri = null
                    scope.launch {
                        val res = core.backupManager.restoreEncryptedBackup(uri, backupPassphrase)
                        backupStatus = res.getOrElse { "Restore failed: ${it.message}" }
                        backupPassphrase = ""
                    }
                }) {
                    Text("Decrypt & Restore")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestoreUri = null }) { Text("Cancel") }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(14.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Workstation Console Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(GeminiSparkleBrush),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Hub,
                        contentDescription = null,
                        tint = Color(0xFF041418),
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column {
                    Text(
                        text = "NEXUS SYSTEM CONSOLE",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "DISTRIBUTED GGUF RUNTIME • SLIDING-WINDOW KV",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = GeminiViolet
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
            ) {
                Text(
                    text = "v${device?.appVersion ?: "1.0"}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = GeminiBlue,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        // 2. Live Cluster & Runtime Matrix
        WorkstationCard(
            title = "RUNTIME & CLUSTER MATRIX",
            accentColor = GeminiViolet,
            icon = Icons.Rounded.Memory
        ) {
            InfoRow("ENGINE STATE", "${engineState.status.name} (${engineState.loadedModelName ?: "UNLOADED"})")
            InfoRow("CONTEXT WINDOW", "${engineState.contextLength} TOKENS (Q8_0 SLIDING)")
            InfoRow(
                "CLUSTER LINK",
                if (partner != null) "2 NODES ONLINE (${partner.deviceName} • ${partner.pingMs} ms)"
                else "1 NODE LOCAL (STANDBY)"
            )
            InfoRow("LAYER SPLIT", "${syncState.splitRatioLabel} (${syncState.phone1Parts}/${syncState.totalParts} vs ${syncState.phone2Parts}/${syncState.totalParts})")
            InfoRow("THROUGHPUT", String.format(Locale.US, "%.1f TOK/S", syncState.lastTokensPerSec))
            InfoRow("TRUSTED NODES", "${trustedDevices.count { !it.isRevoked }} ACTIVE / ${trustedDevices.size} PAIRED")
            InfoRow("RESOURCE POOL", if (resourcePolicy.isSharingEnabled) "SHARED" else "LOCAL ONLY")
            InfoRow("DEVICE HUB", if (hubState.isHubAgentActive) "ACTIVE" else "STANDBY")
            InfoRow("NET POLICY", networkConfig.mode.name)
            InfoRow("THERMAL / BAT", "${telemetry.batteryPercent}%${if (telemetry.isCharging) " CHG" else ""} • ${telemetry.thermalLabel.uppercase(Locale.US)}")
        }

        // 3. Coordinator Loopback Server Controls
        WorkstationCard(
            title = if (status.isRunning) "LOCAL API BRIDGE • ONLINE" else "LOCAL API BRIDGE • OFFLINE",
            accentColor = if (status.isRunning) GeminiViolet else MaterialTheme.colorScheme.error,
            icon = Icons.Rounded.Terminal
        ) {
            Text(
                text = "BIND: ${status.endpointUrl} (LOOPBACK)",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        onRequestNotificationPermission()
                        viewModel.startServer()
                    },
                    enabled = !status.isRunning,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Start Bridge", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }

                OutlinedButton(
                    onClick = { viewModel.stopServer() },
                    enabled = status.isRunning,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Stop Bridge", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
            }

            OutlinedButton(
                onClick = { viewModel.testLocalHealthEndpoint() },
                enabled = status.isRunning && !state.isTestingHealth,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (state.isTestingHealth) "PROBING /health..." else "PROBE GET /health",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }

            state.healthCheckResult?.let { result ->
                Text(
                    text = result,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = GeminiViolet
                )
            }
        }

        // 4. Local Hardware Telemetry
        WorkstationCard(
            title = "LOCAL HOST TELEMETRY",
            accentColor = GeminiBlue,
            icon = Icons.Rounded.Memory,
            trailing = {
                TextButton(onClick = {
                    viewModel.refreshDeviceInfo()
                    core.refreshAllAuthorities()
                }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Refresh", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
        ) {
            if (device != null) {
                InfoRow("HARDWARE", "${device.deviceModel} (${device.hardwareBoard})")
                InfoRow("ANDROID", device.androidVersion)
                InfoRow("HOST RAM", "${device.availableRamMb} MB FREE / ${device.totalRamMb} MB")
                InfoRow(
                    "STORAGE",
                    String.format(Locale.US, "%.2f GB FREE / %.2f GB", device.availableStorageGb, device.totalStorageGb)
                )
            }
        }

        // 5. AES-256-GCM Local Vault Backup
        WorkstationCard(
            title = "AES-256-GCM VAULT BACKUP",
            accentColor = GeminiBlue,
            icon = Icons.Rounded.Security
        ) {
            Text(
                text = "Exports encrypted conversations & cluster configuration locally. Hardware Keystore keys never leave this device.",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = backupPassphrase,
                onValueChange = { backupPassphrase = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Vault Passphrase (min 8 chars)", fontSize = 12.sp) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { exportBackupLauncher.launch("nexus_vault_${System.currentTimeMillis()}.nxb") },
                    enabled = backupPassphrase.length >= 8,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Export .NXB", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = { importBackupLauncher.launch(arrayOf("*/*")) },
                    enabled = backupPassphrase.length >= 8,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Restore .NXB", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
            backupStatus?.let { msg ->
                Text(text = msg, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = GeminiViolet)
            }
        }

        // 6. System Audit Log
        WorkstationCard(
            title = "KERNEL & ENGINE AUDIT LOG",
            accentColor = GeminiBlue,
            icon = Icons.Rounded.Terminal,
            trailing = {
                TextButton(onClick = { viewModel.clearLogs() }) {
                    Text("Clear", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
        ) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            if (state.logs.isEmpty()) {
                Text("No kernel events recorded.", fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            } else {
                state.logs.take(12).forEach { entry ->
                    Text(
                        text = "[${entry.timestamp}] ${entry.level}: ${entry.message}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkstationCard(
    title: String,
    accentColor: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, GeminiPillBorderBrush, RoundedCornerShape(12.dp)),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(16.dp))
                    Text(
                        text = title,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                trailing?.invoke()
            }
            content()
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = value,
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
