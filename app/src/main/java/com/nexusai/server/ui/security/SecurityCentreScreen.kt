package com.nexusai.server.ui.security

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun SecurityCentreScreen(
    securityViewModel: SecurityViewModel,
    modifier: Modifier = Modifier
) {
    val state by securityViewModel.uiState.collectAsStateWithLifecycle()
    val devices by securityViewModel.trustedDevices.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    var hostIpInput by remember { mutableStateOf("") }
    var pinInput by remember { mutableStateOf("") }
    var showOfflineManual by remember { mutableStateOf(false) }
    var responsePaste by remember { mutableStateOf("") }
    var invitePaste by remember { mutableStateOf("") }
    var showRotateConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        securityViewModel.scanNearbyHosts()
    }

    LaunchedEffect(state.discoveredHosts) {
        if (hostIpInput.isBlank() && state.discoveredHosts.isNotEmpty()) {
            hostIpInput = state.discoveredHosts.first().hostIp
        }
    }

    if (showRotateConfirm) {
        AlertDialog(
            onDismissRequest = { showRotateConfirm = false },
            title = { Text("Rotate Hardware Identity Key?") },
            text = { Text("This generates a new ECDSA key in Android Keystore. All paired devices will need to re-pair.") },
            confirmButton = {
                TextButton(onClick = {
                    securityViewModel.rotateLocalIdentity()
                    showRotateConfirm = false
                }) {
                    Text("Rotate Key", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRotateConfirm = false }) { Text("Cancel") }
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
        Text(
            text = "Security & Quick Pairing",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )

        state.statusMessage?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (state.isError) MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.secondaryContainer
                ),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    text = msg,
                    modifier = Modifier.padding(10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.isError) MaterialTheme.colorScheme.onErrorContainer
                    else MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }

        // Step 1: Host Mode (Show 6-Digit PIN)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. Host Device (Show 6-Digit PIN)", fontWeight = FontWeight.SemiBold)
                Text(
                    text = "Tap below on your main phone. Nearby phones on the same Wi-Fi will detect it automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp
                )

                if (state.activeInvite == null) {
                    Button(
                        onClick = { securityViewModel.generateInvite() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Start Quick Pair (Show 6-Digit PIN)")
                    }
                } else {
                    val invite = state.activeInvite!!
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("6-DIGIT PAIRING PIN", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = invite.quickPin.chunked(3).joinToString(" "),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Host IP: ${invite.lanHost ?: "Connect Wi-Fi or Hotspot"}",
                                fontSize = 13.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { securityViewModel.cancelQuickPair() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Cancel Waiting")
                    }
                }

                // One-Tap Approval Card once companion connects
                state.pendingApproval?.let { pending ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Pair Request: ${pending.companionName}",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = "Verification Code: ${pending.shortAuthString}",
                                style = MaterialTheme.typography.titleMedium,
                                fontFamily = FontFamily.Monospace
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { securityViewModel.approvePendingDevice() },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Approve")
                                }
                                OutlinedButton(
                                    onClick = { securityViewModel.rejectPendingDevice() },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Reject")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Step 2: Companion Mode (Auto-Detected Host + 6-Digit PIN)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("2. Second Device (Enter PIN)", fontWeight = FontWeight.SemiBold)
                    TextButton(
                        onClick = { securityViewModel.scanNearbyHosts() },
                        enabled = !state.isScanningHosts
                    ) {
                        Text(if (state.isScanningHosts) "Scanning..." else "Scan LAN", fontSize = 12.sp)
                    }
                }

                state.discoveredHosts.forEach { host ->
                    OutlinedButton(
                        onClick = { hostIpInput = host.hostIp },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Found: ${host.hostName} (${host.hostIp})", fontSize = 12.sp)
                    }
                }

                OutlinedTextField(
                    value = hostIpInput,
                    onValueChange = { hostIpInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Host IP (auto-filled on Wi-Fi)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                )
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { if (it.length <= 6) pinInput = it.filter { ch -> ch.isDigit() } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("6-Digit PIN") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                )
                Button(
                    onClick = { securityViewModel.connectWithPin(hostIpInput, pinInput) },
                    enabled = hostIpInput.isNotBlank() && pinInput.length == 6 && !state.isConnectingToHost,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (state.isConnectingToHost) "Pairing..." else "Connect & Pair")
                }

                state.companionSasCode?.let { sas ->
                    Text(
                        text = "Verification Code: $sas",
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }

        // Optional Offline Manual Token Toggle (hidden by default to keep UI clean)
        TextButton(onClick = { showOfflineManual = !showOfflineManual }) {
            Text(if (showOfflineManual) "Hide Offline Manual Token Exchange" else "Advanced: Offline Copy-Paste Pairing")
        }

        if (showOfflineManual) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(10.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.activeInvite?.let { invite ->
                        OutlinedButton(onClick = {
                            clipboard.setText(AnnotatedString(invite.encodedInviteString))
                        }) {
                            Text("Copy Invite Token", fontSize = 12.sp)
                        }
                        OutlinedTextField(
                            value = responsePaste,
                            onValueChange = { responsePaste = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Paste Companion Response") },
                            maxLines = 2
                        )
                        Button(
                            onClick = {
                                securityViewModel.verifyIncomingResponse(responsePaste)
                                responsePaste = ""
                            },
                            enabled = responsePaste.isNotBlank()
                        ) {
                            Text("Verify Response")
                        }
                    }
                    OutlinedTextField(
                        value = invitePaste,
                        onValueChange = { invitePaste = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Paste Host Invite Token") },
                        maxLines = 2
                    )
                    OutlinedButton(
                        onClick = {
                            securityViewModel.acceptInviteAsCompanion(invitePaste)
                            invitePaste = ""
                        },
                        enabled = invitePaste.isNotBlank()
                    ) {
                        Text("Generate Offline Signed Response")
                    }
                    state.companionGeneratedResponse?.let { resp ->
                        OutlinedButton(onClick = { clipboard.setText(AnnotatedString(resp)) }) {
                            Text("Copy Signed Response", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Trusted Devices & Per-Device Default-OFF Permissions
        Text(
            text = "Trusted Devices (${devices.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )

        if (devices.isEmpty()) {
            Text(
                text = "No paired devices yet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
            )
        } else {
            devices.forEach { dev ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = dev.deviceName + if (dev.isRevoked) " [REVOKED]" else "",
                                    fontWeight = FontWeight.Bold,
                                    color = if (dev.isRevoked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "FP: ${dev.shortFingerprint} | IP: ${dev.lastKnownHost ?: "Unassigned"}",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            if (!dev.isRevoked) {
                                TextButton(onClick = { securityViewModel.revokeDevice(dev.deviceId, dev.deviceName) }) {
                                    Text("Revoke", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }

                        if (!dev.isRevoked) {
                            HorizontalDivider()
                            PermissionSwitchRow(
                                label = "Basic Device Status",
                                checked = dev.permissions.allowBasicStatus,
                                onCheckedChange = {
                                    securityViewModel.updateDevicePermissions(
                                        dev.deviceId,
                                        dev.permissions.copy(allowBasicStatus = it)
                                    )
                                }
                            )
                            PermissionSwitchRow(
                                label = "Voluntary Resource Sharing",
                                checked = dev.permissions.allowResourceSharing,
                                onCheckedChange = {
                                    securityViewModel.updateDevicePermissions(
                                        dev.deviceId,
                                        dev.permissions.copy(allowResourceSharing = it)
                                    )
                                }
                            )
                            PermissionSwitchRow(
                                label = "Distributed Inference",
                                checked = dev.permissions.allowDistributedInference,
                                onCheckedChange = {
                                    securityViewModel.updateDevicePermissions(
                                        dev.deviceId,
                                        dev.permissions.copy(allowDistributedInference = it)
                                    )
                                }
                            )
                            PermissionSwitchRow(
                                label = "NEXUS Device Hub",
                                checked = dev.permissions.allowDeviceHub,
                                onCheckedChange = {
                                    securityViewModel.updateDevicePermissions(
                                        dev.deviceId,
                                        dev.permissions.copy(allowDeviceHub = it)
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }

        // Compact Device Identity Footer
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("This Device Keystore Identity", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(
                    text = "${state.localIdentity.deviceName} • ${state.localIdentity.formattedFingerprint.take(17)}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        clipboard.setText(AnnotatedString(state.localIdentity.formattedFingerprint))
                    }) {
                        Text("Copy Fingerprint", fontSize = 12.sp)
                    }
                    TextButton(onClick = { showRotateConfirm = true }) {
                        Text("Rotate Key", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
