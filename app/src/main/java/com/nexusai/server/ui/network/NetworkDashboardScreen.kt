package com.nexusai.server.ui.network

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexusai.server.network.NexusNetworkMode
import com.nexusai.server.network.RemoteConnectivityEvaluator
import java.util.Locale

@Composable
fun NetworkDashboardScreen(
    viewModel: NetworkViewModel,
    modifier: Modifier = Modifier
) {
    val config by viewModel.policyConfig.collectAsStateWithLifecycle()
    val dash by viewModel.dashboardState.collectAsStateWithLifecycle()
    val usage by viewModel.usageState.collectAsStateWithLifecycle()

    var pendingMobileMode by remember { mutableStateOf<NexusNetworkMode?>(null) }
    var relayUrlInput by remember(config.userHostedRelayEndpoint) {
        mutableStateOf(config.userHostedRelayEndpoint)
    }

    pendingMobileMode?.let { targetMode ->
        AlertDialog(
            onDismissRequest = { pendingMobileMode = null },
            title = { Text("Enable Mobile Data for NEXUS AI?") },
            text = {
                Text(
                    "Mobile data is OFF by default because carrier data plans may incur charges and " +
                        "cellular latency is higher than Wi-Fi. Traffic will auto-pause at your " +
                        "${config.mobileDataBudgetMb} MB session limit."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.selectModeWithConfirmation(targetMode, confirmedMobileConsent = true)
                    pendingMobileMode = null
                }) {
                    Text("Allow Mobile Data")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingMobileMode = null }) { Text("Keep Wi-Fi Only") }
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
                text = "Network & Connectivity",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            TextButton(onClick = { viewModel.refresh() }) {
                Text("Refresh")
            }
        }

        // 1. Live Routing Status Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Active Policy: ${config.mode.title}",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "System Interface: ${dash.activeTransport.label} | Wi-Fi IP: ${dash.localWifiIp ?: "N/A"}",
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = if (dash.routingDecision.isCommunicationPermitted) {
                        "Peer Networking: PERMITTED (${dash.routingDecision.activeTransport.label})"
                    } else {
                        "Peer Networking: BLOCKED — ${dash.routingDecision.blockingReason}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (dash.routingDecision.isCommunicationPermitted) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
                dash.routingDecision.warningMessage?.let { warn ->
                    Text(text = warn, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }

                Button(
                    onClick = { viewModel.emergencyDisconnect() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Emergency Disconnect (Mode D Offline)")
                }
            }
        }

        // 2. Selectable Network Modes
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Connection Modes", fontWeight = FontWeight.SemiBold)
                NexusNetworkMode.entries.forEach { mode ->
                    val selected = config.mode == mode
                    OutlinedButton(
                        onClick = {
                            if (mode == NexusNetworkMode.WIFI_PLUS_MOBILE_DATA || mode == NexusNetworkMode.MOBILE_DATA_ONLY) {
                                pendingMobileMode = mode
                            } else {
                                viewModel.selectModeWithConfirmation(mode)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = (if (selected) "✓ " else "") + mode.title,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = mode.summary,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                            )
                        }
                    }
                }
            }
        }

        // 3. Mobile-Data Usage & Safeguards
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
                    Text("Data Usage & Mobile Cap", fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { viewModel.resetDataCounters() }) {
                        Text("Reset", fontSize = 12.sp)
                    }
                }
                Text(
                    text = String.format(
                        Locale.US,
                        "Session Mobile: %.2f MB / %d MB cap | Session Wi-Fi: %.2f MB (est.)",
                        usage.sessionMobileMb,
                        config.mobileDataBudgetMb,
                        usage.sessionWifiMb
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(50, 100, 500).forEach { capMb ->
                        FilterChip(
                            selected = config.mobileDataBudgetMb == capMb,
                            onClick = { viewModel.updateDataBudget(budgetMb = capMb) },
                            label = { Text("$capMb MB Cap", fontSize = 12.sp) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Auto-pause at mobile data limit", style = MaterialTheme.typography.bodySmall)
                    Switch(
                        checked = config.autoPauseAtBudget,
                        onCheckedChange = { viewModel.updateDataBudget(config.mobileDataBudgetMb, it) }
                    )
                }
            }
        }

        // 4. Remote Connectivity & NAT / Relay Architecture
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Remote Access (OFF by Default)", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Requires a user-hosted TLS relay when devices are behind Carrier-Grade NAT (CGNAT).",
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = config.remoteAccessEnabled,
                        onCheckedChange = { viewModel.setRemoteAccess(it, relayUrlInput) }
                    )
                }

                if (config.remoteAccessEnabled) {
                    OutlinedTextField(
                        value = relayUrlInput,
                        onValueChange = {
                            relayUrlInput = it
                            viewModel.setRemoteAccess(true, it)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("User-Hosted Encrypted Relay URL (wss://...)") },
                        singleLine = true
                    )
                }

                RemoteConnectivityEvaluator.getEngineeringComparison().forEach { item ->
                    Text(
                        text = "• ${item.method}: ${item.cgnatBehavior} (${item.costAndMaintenance})",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                    )
                }
            }
        }
    }
}
