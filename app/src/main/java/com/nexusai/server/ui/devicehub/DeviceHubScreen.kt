package com.nexusai.server.ui.devicehub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexusai.server.devicehub.DeviceActionType
import com.nexusai.server.devicehub.HubDevicePresence
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DeviceHubScreen(
    viewModel: DeviceHubViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.hubState.collectAsStateWithLifecycle()
    val devices by viewModel.pairedDevices.collectAsStateWithLifecycle()
    val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "NEXUS Device Hub",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )

        // 1. Companion Agent & Emergency Disconnect Controls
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
                            text = if (state.isHubAgentActive) "Device Hub Agent: ACTIVE" else "Device Hub Agent: OFF (Default)",
                            fontWeight = FontWeight.Bold,
                            color = if (state.isHubAgentActive) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Owner retains final approval over every app launch, file transfer, settings screen, or screen share.",
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = state.isHubAgentActive,
                        onCheckedChange = { viewModel.toggleHubAgent(it) }
                    )
                }

                if (state.isScreenSharingActive) {
                    Button(
                        onClick = { viewModel.stopScreenSharing() },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("STOP SCREEN SHARING NOW")
                    }
                }

                if (state.isHubAgentActive) {
                    OutlinedButton(
                        onClick = { viewModel.emergencyDisconnect() },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Emergency Disconnect All Sessions")
                    }
                }
            }
        }

        state.statusBanner?.let { banner ->
            Text(
                text = banner,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }

        // 2. Pending Owner Approval Queue
        if (state.pendingApprovals.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                shape = RoundedCornerShape(10.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Pending Owner Approvals (${state.pendingApprovals.size})",
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    state.pendingApprovals.forEach { item ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "From: ${item.senderDeviceName} -> ${item.command.actionType.displayName}",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            )
                            if (item.command.parameter.isNotBlank()) {
                                Text(
                                    text = "Target: ${item.command.parameter}",
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { viewModel.approveRequest(item.command.requestId) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Approve")
                                }
                                OutlinedButton(
                                    onClick = { viewModel.rejectRequest(item.command.requestId) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Reject")
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }

        // 3. Paired Devices & Status Badges
        Text(
            text = "Paired Devices (${devices.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )

        if (devices.isEmpty()) {
            Text(
                text = "No paired devices yet. Pair a device in the Security Centre first.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
            )
        } else {
            devices.forEach { dev ->
                val presence = viewModel.resolveDevicePresence(dev)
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
                                Text(text = dev.deviceName, fontWeight = FontWeight.Bold)
                                Text(
                                    text = "Status: ${presence.name} | IP: ${dev.lastKnownHost ?: "Unassigned"}",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = when (presence) {
                                        HubDevicePresence.CONNECTED, HubDevicePresence.AVAILABLE -> MaterialTheme.colorScheme.secondary
                                        HubDevicePresence.PERMISSION_DENIED, HubDevicePresence.DISCONNECTED -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.primary
                                    }
                                )
                            }
                            if (!dev.isRevoked) {
                                TextButton(onClick = { viewModel.revokePeer(dev.deviceId) }) {
                                    Text("Revoke", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                                }
                            }
                        }

                        if (!dev.isRevoked && state.isHubAgentActive) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        viewModel.queueAuthorizedCommandPreview(
                                            dev,
                                            DeviceActionType.OPEN_DEVICE_SETTINGS,
                                            "wifi"
                                        )
                                    }
                                ) {
                                    Text("Test Settings Approval", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Privacy-Safe Audit Activity
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Recent Device Hub Activity", fontWeight = FontWeight.SemiBold)
                if (state.recentActivity.isEmpty()) {
                    Text(
                        text = "No Device Hub actions recorded yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                } else {
                    state.recentActivity.take(10).forEach { rec ->
                        Text(
                            text = "[${timeFmt.format(Date(rec.timestampMs))}] ${rec.peerDeviceName}: ${rec.actionLabel} -> ${rec.outcome}",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}
