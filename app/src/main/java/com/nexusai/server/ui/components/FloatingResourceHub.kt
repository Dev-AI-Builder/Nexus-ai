package com.nexusai.server.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexusai.server.resources.ResourceManager
import com.nexusai.server.sync.DeviceAppRole
import com.nexusai.server.sync.DualDeviceSyncEngine
import com.nexusai.server.ui.theme.GeminiBlue
import com.nexusai.server.ui.theme.GeminiPillBorderBrush
import com.nexusai.server.ui.theme.GeminiSparkleBrush
import com.nexusai.server.ui.theme.GeminiViolet
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun FloatingResourceHub(
    syncEngine: DualDeviceSyncEngine,
    resourceManager: ResourceManager,
    modifier: Modifier = Modifier,
    externalExpanded: Boolean? = null,
    onExternalExpandedChange: ((Boolean) -> Unit)? = null
) {
    val sync by syncEngine.state.collectAsStateWithLifecycle()
    val localTel by resourceManager.telemetry.collectAsStateWithLifecycle()
    val localPol by resourceManager.policyStore.policy.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var internalExpanded by remember { mutableStateOf(false) }
    val expanded = externalExpanded ?: internalExpanded
    val setExpanded: (Boolean) -> Unit = { next ->
        if (onExternalExpandedChange != null) onExternalExpandedChange(next)
        else internalExpanded = next
    }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var benchNote by remember { mutableStateOf<String?>(null) }

    val localTotalGb = localTel.totalRamMb / 1024f
    val localUsedGb = ((localTel.totalRamMb - localTel.availableRamMb).coerceAtLeast(0L)) / 1024f
    val localSharedGb = localPol.maxRamShareMb / 1024f

    val partner = sync.partner?.takeIf { it.isConnected }
    val partnerTotalGb = (partner?.totalRamMb ?: 0L) / 1024f
    val partnerUsedGb = (partner?.utilizedRamMb ?: 0L) / 1024f
    val partnerSharedGb = (partner?.sharedRamMb ?: 0) / 1024f

    val combinedTotalGb = localTotalGb + partnerTotalGb
    val combinedUsedGb = localUsedGb + partnerUsedGb
    val combinedSharedGb = localSharedGb + partnerSharedGb
    val linkedCount = if (partner != null) 2 else 1

    Box(
        modifier = modifier
            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    offsetX += dragAmount.x
                    offsetY += dragAmount.y
                }
            }
    ) {
        if (!expanded && externalExpanded != null) {
            // Compact pill is docked cleanly in TopAppBar
        } else if (!expanded) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
                    .border(1.dp, GeminiPillBorderBrush, RoundedCornerShape(10.dp))
                    .clickable { setExpanded(true) }
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            if (partner != null) GeminiSparkleBrush
                            else SolidColor(MaterialTheme.colorScheme.primary)
                        )
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "RIG %d/2 • %.1f/%.1fG • %.1f t/s",
                        linkedCount,
                        combinedUsedGb,
                        combinedTotalGb,
                        sync.lastTokensPerSec
                    ),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        } else {
            Surface(
                modifier = Modifier
                    .widthIn(min = 315.dp, max = 380.dp)
                    .heightIn(max = 500.dp)
                    .border(1.dp, GeminiPillBorderBrush, RoundedCornerShape(16.dp)),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                shadowElevation = 14.dp
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(GeminiSparkleBrush),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Hub,
                                    contentDescription = null,
                                    tint = Color(0xFF041418),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = "CLUSTER TOPOLOGY ($linkedCount/2 NODES)",
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "SPLIT ${sync.splitRatioLabel} • ${String.format(Locale.US, "%.1f", sync.lastTokensPerSec)} TOK/S • 4K SLIDING CTX",
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                        IconButton(
                            onClick = { setExpanded(false) },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CloseFullscreen,
                                contentDescription = "Minimize",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    // Dual-Node Layer Split Bar
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "NODE 1: ${sync.phone1Parts}/${sync.totalParts} PARTS",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = GeminiBlue,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (partner != null) "NODE 2: ${sync.phone2Parts}/${sync.totalParts} PARTS" else "NODE 2: STANDBY",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = GeminiViolet,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            val p1Weight = sync.phone1Parts.coerceAtLeast(1).toFloat()
                            val p2Weight = sync.phone2Parts.coerceAtLeast(0).toFloat()
                            Box(
                                modifier = Modifier
                                    .weight(p1Weight)
                                    .fillMaxHeight()
                                    .background(GeminiBlue)
                            )
                            if (p2Weight > 0f) {
                                Box(
                                    modifier = Modifier
                                        .weight(p2Weight)
                                        .fillMaxHeight()
                                        .background(GeminiViolet)
                                )
                            }
                        }
                    }

                    Text(
                        text = String.format(
                            Locale.US,
                            "POOL: %.1fG USED / %.1fG ALLOCATED / %.1fG TOTAL",
                            combinedUsedGb,
                            combinedSharedGb,
                            combinedTotalGb
                        ),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (sync.role == DeviceAppRole.MAIN_DEVICE) "NODE 1 • HOST ORCHESTRATOR (LOCAL)" else "NODE 2 • RPC WORKER (LOCAL)",
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = GeminiBlue
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "RAM %.1fG / %.1fG • BAT %d%%%s • %s",
                                localUsedGb,
                                localTotalGb,
                                localTel.batteryPercent,
                                if (localTel.isCharging) "+" else "",
                                localTel.thermalLabel.uppercase(Locale.US)
                            ),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "LAYERS: ${if (sync.role == DeviceAppRole.MAIN_DEVICE) sync.mainLayerRange else sync.companionLayerRange}",
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (partner != null) "NODE 2 • ${partner.deviceName.uppercase(Locale.US)} (${partner.pingMs} MS)" else "NODE 2 • AWAITING WI-FI LINK",
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = if (partner != null) GeminiViolet else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (partner != null) {
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "RAM %.1fG / %.1fG • BAT %d%% • %s",
                                    partnerUsedGb,
                                    partnerTotalGb,
                                    partner.batteryPercent,
                                    partner.thermalLabel.uppercase(Locale.US)
                                ),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "LAYERS: ${partner.assignedLayerRange}",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        } else {
                            Text(
                                text = "Pair Phone 2 in Link & Rig (Code ${sync.deskCode}) to pool RAM & KV-cache.",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (benchNote != null) {
                        Text(
                            text = benchNote!!,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                syncEngine.forceRebalanceLayers()
                                benchNote = "Rebalanced layer partition across nodes."
                            },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Rebalance", fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    benchNote = syncEngine.runClusterBenchmark()
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Ping Rig", fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
    }
}
