package com.nexusai.server

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexusai.server.ai.EngineLifecycleState
import com.nexusai.server.backup.EncryptedBackupManager
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.service.CoordinatorService
import com.nexusai.server.sync.DeviceAppRole
import com.nexusai.server.sync.DualDeviceSyncEngine
import com.nexusai.server.ui.DashboardScreen
import com.nexusai.server.ui.DashboardViewModel
import com.nexusai.server.ui.chat.ChatScreen
import com.nexusai.server.ui.chat.ChatViewModel
import com.nexusai.server.ui.components.FloatingResourceHub
import com.nexusai.server.ui.devicehub.DeviceHubScreen
import com.nexusai.server.ui.devicehub.DeviceHubViewModel
import com.nexusai.server.ui.distributed.DistributedViewModel
import com.nexusai.server.ui.models.ModelManagementScreen
import com.nexusai.server.ui.network.NetworkDashboardScreen
import com.nexusai.server.ui.network.NetworkViewModel
import com.nexusai.server.ui.resources.ResourceViewModel
import com.nexusai.server.ui.security.SecurityCentreScreen
import com.nexusai.server.ui.security.SecurityViewModel
import com.nexusai.server.ui.theme.GeminiPillBorderBrush
import com.nexusai.server.ui.theme.GeminiSparkleBrush
import com.nexusai.server.ui.theme.NexusAiTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val dashboardViewModel: DashboardViewModel by viewModels()
    private val chatViewModel: ChatViewModel by viewModels()
    private val securityViewModel: SecurityViewModel by viewModels()
    private val resourceViewModel: ResourceViewModel by viewModels()
    private val distributedViewModel: DistributedViewModel by viewModels()
    private val networkViewModel: NetworkViewModel by viewModels()
    private val deviceHubViewModel: DeviceHubViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            ServiceLogger.warn("Notification permission denied; foreground status banner may be hidden.")
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()

        val core = (application as NexusApplication).core

        setContent {
            val syncState by core.syncEngine.state.collectAsStateWithLifecycle()
            val engineState by core.aiEngine.state.collectAsStateWithLifecycle()
            val baseDensity = LocalDensity.current
            val customDensity = remember(baseDensity, syncState.fontScalePercent) {
                Density(
                    density = baseDensity.density,
                    fontScale = baseDensity.fontScale * (syncState.fontScalePercent / 100f)
                )
            }

            CompositionLocalProvider(LocalDensity provides customDensity) {
                NexusAiTheme(oledPureBlack = syncState.oledPureBlack) {
                    var activeTab by rememberSaveable { mutableIntStateOf(0) }
                    var showRigHud by rememberSaveable { mutableStateOf(false) }

                    LaunchedEffect(syncState.role, syncState.wakeLockEnabled) {
                        if (syncState.role != DeviceAppRole.UNSET && syncState.wakeLockEnabled) {
                            val intent = Intent(this@MainActivity, CoordinatorService::class.java).apply {
                                action = CoordinatorService.ACTION_START
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                startForegroundService(intent)
                            } else {
                                startService(intent)
                            }
                        }
                    }

                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val isTabletOrWide = maxWidth >= 600.dp
                        val adaptivePadding = if (isTabletOrWide) 24.dp else 12.dp

                        if (syncState.role == DeviceAppRole.UNSET) {
                            RoleSelectionStartMenu(
                                isWideScreen = isTabletOrWide,
                                onSelectRole = { chosenRole ->
                                    activeTab = 0
                                    core.syncEngine.selectRole(chosenRole)
                                }
                            )
                        } else {
                            val isMain = syncState.role == DeviceAppRole.MAIN_DEVICE

                            Scaffold(
                                containerColor = MaterialTheme.colorScheme.background,
                                topBar = {
                                    TopAppBar(
                                        colors = TopAppBarDefaults.topAppBarColors(
                                            containerColor = MaterialTheme.colorScheme.background
                                        ),
                                        title = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(28.dp)
                                                        .clip(CircleShape)
                                                        .background(GeminiSparkleBrush),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.AutoAwesome,
                                                        contentDescription = null,
                                                        tint = Color(0xFF041418),
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                                Column {
                                                    Text(
                                                        text = if (isMain) "NEXUS • Host (Phone 1)" else "NEXUS • Node (Phone 2)",
                                                        fontSize = 15.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        text = when {
                                                            syncState.isPeerConnected -> "2 Phones Linked • ${syncState.splitRatioLabel}"
                                                            engineState.status == EngineLifecycleState.READY -> "Local Ready • Code ${syncState.deskCode}"
                                                            else -> "Code ${syncState.deskCode} • Standalone"
                                                        },
                                                        fontSize = 11.sp,
                                                        color = MaterialTheme.colorScheme.primary
                                                    )
                                                }
                                            }
                                        },
                                        actions = {
                                            OutlinedButton(
                                                onClick = { showRigHud = !showRigHud },
                                                shape = CircleShape,
                                                modifier = Modifier.height(30.dp),
                                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                                            ) {
                                                Text(
                                                    text = if (syncState.isPeerConnected) "RIG 2/2" else "RIG 1/2",
                                                    fontSize = 11.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                            TextButton(
                                                onClick = {
                                                    showRigHud = false
                                                    core.syncEngine.selectRole(DeviceAppRole.UNSET)
                                                }
                                            ) {
                                                Text("Switch", fontSize = 12.sp)
                                            }
                                        }
                                    )
                                },
                                bottomBar = {
                                    NavigationBar(
                                        containerColor = MaterialTheme.colorScheme.surface,
                                        tonalElevation = 3.dp
                                    ) {
                                        NavigationBarItem(
                                            selected = activeTab == 0,
                                            onClick = { activeTab = 0 },
                                            icon = { Icon(Icons.Rounded.ChatBubbleOutline, contentDescription = "Chat") },
                                            label = { Text("Chat", fontSize = 11.sp) }
                                        )
                                        if (isMain) {
                                            NavigationBarItem(
                                                selected = activeTab == 1,
                                                onClick = { activeTab = 1 },
                                                icon = { Icon(Icons.Rounded.FolderOpen, contentDescription = "Models") },
                                                label = { Text("Models", fontSize = 11.sp) }
                                            )
                                            NavigationBarItem(
                                                selected = activeTab == 2,
                                                onClick = { activeTab = 2 },
                                                icon = { Icon(Icons.Rounded.Tune, contentDescription = "Cluster") },
                                                label = { Text("Cluster", fontSize = 11.sp) }
                                            )
                                            NavigationBarItem(
                                                selected = activeTab == 3,
                                                onClick = { activeTab = 3 },
                                                icon = { Icon(Icons.Rounded.Hub, contentDescription = "Pair & Hub") },
                                                label = { Text("Pair & Hub", fontSize = 11.sp) }
                                            )
                                        } else {
                                            NavigationBarItem(
                                                selected = activeTab == 1,
                                                onClick = { activeTab = 1 },
                                                icon = { Icon(Icons.Rounded.Tune, contentDescription = "Link & Rig") },
                                                label = { Text("Link & Rig", fontSize = 11.sp) }
                                            )
                                            NavigationBarItem(
                                                selected = activeTab == 2,
                                                onClick = { activeTab = 2 },
                                                icon = { Icon(Icons.Rounded.Hub, contentDescription = "Pair & Hub") },
                                                label = { Text("Pair & Hub", fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                }
                            ) { innerPadding ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(innerPadding)
                                ) {
                                    if (isMain) {
                                        when (activeTab) {
                                            0 -> ChatScreen(
                                                chatViewModel = chatViewModel,
                                                onNavigateToModels = { activeTab = 1 }
                                            )
                                            1 -> ModelManagementScreen(
                                                chatViewModel = chatViewModel
                                            )
                                            2 -> UnifiedClusterAndMemoryScreen(
                                                isMainDevice = true,
                                                isWideScreen = isTabletOrWide,
                                                syncEngine = core.syncEngine,
                                                backupManager = core.backupManager,
                                                securityViewModel = securityViewModel,
                                                resourceViewModel = resourceViewModel,
                                                distributedViewModel = distributedViewModel
                                            )
                                            else -> PairAndSystemsHubScreen(
                                                isMainDevice = true,
                                                securityViewModel = securityViewModel,
                                                dashboardViewModel = dashboardViewModel,
                                                networkViewModel = networkViewModel,
                                                deviceHubViewModel = deviceHubViewModel,
                                                onRequestNotificationPermission = { requestNotificationPermissionIfNeeded() }
                                            )
                                        }
                                    } else {
                                        when (activeTab) {
                                            0 -> ChatScreen(
                                                chatViewModel = chatViewModel,
                                                onNavigateToModels = { activeTab = 1 }
                                            )
                                            1 -> UnifiedClusterAndMemoryScreen(
                                                isMainDevice = false,
                                                isWideScreen = isTabletOrWide,
                                                syncEngine = core.syncEngine,
                                                backupManager = core.backupManager,
                                                securityViewModel = securityViewModel,
                                                resourceViewModel = resourceViewModel,
                                                distributedViewModel = distributedViewModel
                                            )
                                            else -> PairAndSystemsHubScreen(
                                                isMainDevice = false,
                                                securityViewModel = securityViewModel,
                                                dashboardViewModel = dashboardViewModel,
                                                networkViewModel = networkViewModel,
                                                deviceHubViewModel = deviceHubViewModel,
                                                onRequestNotificationPermission = { requestNotificationPermissionIfNeeded() }
                                            )
                                        }
                                    }

                                    FloatingResourceHub(
                                        syncEngine = core.syncEngine,
                                        resourceManager = core.resourceManager,
                                        externalExpanded = showRigHud,
                                        onExternalExpandedChange = { showRigHud = it },
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(top = 6.dp, end = adaptivePadding)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun enableMaxDisplayRefreshRate() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val currentDisplay = display ?: windowManager?.defaultDisplay
                val bestMode = currentDisplay?.supportedModes?.maxWithOrNull(
                    compareBy<android.view.Display.Mode>({ it.physicalWidth * it.physicalHeight }, { it.refreshRate })
                )
                if (bestMode != null) {
                    val params = window.attributes
                    params.preferredDisplayModeId = bestMode.modeId
                    window.attributes = params
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        enableMaxDisplayRefreshRate()
        super.onResume()
        (application as NexusApplication).core.refreshAllAuthorities()
        dashboardViewModel.refreshDeviceInfo()
        securityViewModel.refreshLocalIp()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val permission = Manifest.permission.POST_NOTIFICATIONS
            if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(permission)
            }
        }
    }
}

@Composable
private fun PairAndSystemsHubScreen(
    isMainDevice: Boolean,
    securityViewModel: SecurityViewModel,
    dashboardViewModel: DashboardViewModel,
    networkViewModel: NetworkViewModel,
    deviceHubViewModel: DeviceHubViewModel,
    onRequestNotificationPermission: () -> Unit
) {
    var subTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = if (isMainDevice) {
        listOf("Quick Pair", "Console", "Network", "Device Hub")
    } else {
        listOf("Quick Pair", "Network", "Device Hub")
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            tabs.forEachIndexed { idx, label ->
                FilterChip(
                    selected = subTab == idx,
                    onClick = { subTab = idx },
                    label = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
                )
            }
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (isMainDevice) {
                when (subTab) {
                    0 -> SecurityCentreScreen(securityViewModel = securityViewModel)
                    1 -> DashboardScreen(
                        viewModel = dashboardViewModel,
                        onRequestNotificationPermission = onRequestNotificationPermission
                    )
                    2 -> NetworkDashboardScreen(viewModel = networkViewModel)
                    else -> DeviceHubScreen(viewModel = deviceHubViewModel)
                }
            } else {
                when (subTab) {
                    0 -> SecurityCentreScreen(securityViewModel = securityViewModel)
                    1 -> NetworkDashboardScreen(viewModel = networkViewModel)
                    else -> DeviceHubScreen(viewModel = deviceHubViewModel)
                }
            }
        }
    }
}

@Composable
private fun RoleSelectionStartMenu(
    isWideScreen: Boolean,
    onSelectRole: (DeviceAppRole) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(if (isWideScreen) 32.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(60.dp)
                    .clip(CircleShape)
                    .background(GeminiSparkleBrush),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = Color(0xFF041418),
                    modifier = Modifier.size(32.dp)
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "NEXUS AI",
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Fast offline GGUF inference across one or two Android phones.",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(26.dp))

            if (isWideScreen) {
                Row(
                    modifier = Modifier.widthIn(max = 820.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    RoleChoiceCard(
                        title = "Phone 1 • Host & Chat",
                        subtitle = "Loads your .gguf model and runs inference locally or across Wi-Fi with Phone 2.",
                        buttonLabel = "Start as Phone 1",
                        onClick = { onSelectRole(DeviceAppRole.MAIN_DEVICE) },
                        modifier = Modifier.weight(1f)
                    )
                    RoleChoiceCard(
                        title = "Phone 2 • Wi-Fi Worker",
                        subtitle = "Contributes RAM & CPU over Wi-Fi with zero model files needed.",
                        buttonLabel = "Start as Phone 2",
                        onClick = { onSelectRole(DeviceAppRole.COMPANION_DEVICE) },
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    RoleChoiceCard(
                        title = "Phone 1 • Host & Chat",
                        subtitle = "Loads your .gguf model and runs inference locally or across Wi-Fi with Phone 2.",
                        buttonLabel = "Start as Phone 1",
                        onClick = { onSelectRole(DeviceAppRole.MAIN_DEVICE) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    RoleChoiceCard(
                        title = "Phone 2 • Wi-Fi Worker",
                        subtitle = "Contributes RAM & CPU over Wi-Fi with zero model files needed.",
                        buttonLabel = "Start as Phone 2",
                        onClick = { onSelectRole(DeviceAppRole.COMPANION_DEVICE) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun RoleChoiceCard(
    title: String,
    subtitle: String,
    buttonLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.border(1.dp, GeminiPillBorderBrush, RoundedCornerShape(22.dp)),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Devices,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = title,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = subtitle,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onClick,
                shape = CircleShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(buttonLabel, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun UnifiedClusterAndMemoryScreen(
    isMainDevice: Boolean,
    isWideScreen: Boolean,
    syncEngine: DualDeviceSyncEngine,
    backupManager: EncryptedBackupManager,
    securityViewModel: SecurityViewModel,
    resourceViewModel: ResourceViewModel,
    distributedViewModel: DistributedViewModel
) {
    val syncState by syncEngine.state.collectAsStateWithLifecycle()
    val resPolicy by resourceViewModel.policy.collectAsStateWithLifecycle()
    val resTelemetry by resourceViewModel.telemetry.collectAsStateWithLifecycle()
    val secState by securityViewModel.uiState.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var deskCodeField by remember(syncState.deskCode) { mutableStateOf(syncState.deskCode) }
    var hostIpField by remember(syncState.connectedHostIp) { mutableStateOf(syncState.connectedHostIp) }
    var nativeStatsText by remember { mutableStateOf("Ready") }
    var memoryInput by remember { mutableStateOf("") }
    var customSysInput by remember(syncState.customSystemInstruction) { mutableStateOf(syncState.customSystemInstruction) }
    var backupPassphrase by remember { mutableStateOf("") }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var showLogs by remember { mutableStateOf(false) }

    LaunchedEffect(secState.discoveredHosts) {
        if (!isMainDevice && hostIpField.isBlank() && secState.discoveredHosts.isNotEmpty()) {
            hostIpField = secState.discoveredHosts.first().hostIp
        }
    }

    LaunchedEffect(syncState.lastBenchmarkSummary, syncState.isPeerConnected, syncState.activeModelName) {
        nativeStatsText = com.nexusai.server.ai.LlamaNativeBridge.getRuntimeStats()
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = backupManager.exportEncryptedBackup(uri, backupPassphrase)
                backupStatus = res.getOrElse { it.message ?: "Backup failed" }
            }
        }
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = backupManager.restoreEncryptedBackup(uri, backupPassphrase)
                backupStatus = res.getOrElse { it.message ?: "Restore failed" }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(if (isWideScreen) 24.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Clean 2-Phone Wi-Fi Link & RAM Allocation Card
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.border(1.dp, GeminiPillBorderBrush, RoundedCornerShape(20.dp))
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = if (isMainDevice) "Phone 1 Host & Wi-Fi Link" else "Phone 2 Worker Link",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp
                    )
                }

                Text(
                    text = "This Phone IP: ${secState.localIpAddress.ifBlank { "Connect to Wi-Fi" }} • ${syncState.splitRatioLabel}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = deskCodeField,
                        onValueChange = { if (it.length <= 4) deskCodeField = it.filter { ch -> ch.isDigit() } },
                        label = { Text("4-Digit Desk Code") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { syncEngine.setDeskCode(deskCodeField) },
                        shape = CircleShape
                    ) {
                        Text("Set Code")
                    }
                }

                if (!isMainDevice) {
                    OutlinedTextField(
                        value = hostIpField,
                        onValueChange = { hostIpField = it },
                        label = { Text("Phone 1 Wi-Fi IP Address") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { syncEngine.setCompanionTargetHost(hostIpField) },
                            shape = CircleShape,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Connect to Phone 1")
                        }
                        OutlinedButton(
                            onClick = { securityViewModel.scanNearbyHosts() },
                            enabled = !secState.isScanningHosts,
                            shape = CircleShape
                        ) {
                            Text(if (secState.isScanningHosts) "Scanning..." else "Scan Wi-Fi")
                        }
                    }
                    secState.discoveredHosts.forEach { host ->
                        OutlinedButton(
                            onClick = {
                                hostIpField = host.hostIp
                                syncEngine.setCompanionTargetHost(host.hostIp)
                            },
                            shape = CircleShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Auto-Link: ${host.hostName} (${host.hostIp})", fontSize = 12.sp)
                        }
                    }
                }

                val deviceMaxRamMb = remember(resTelemetry.totalRamMb) {
                    if (resTelemetry.totalRamMb > 512L) {
                        (resTelemetry.totalRamMb - 220L).toInt().coerceAtLeast(256)
                    } else {
                        resPolicy.maxRamShareMb.coerceAtLeast(1024)
                    }
                }
                val sharedRamMb = resPolicy.maxRamShareMb.coerceIn(128, deviceMaxRamMb)
                val sharedRamGb = sharedRamMb / 1024f

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Shared RAM Budget", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = String.format(java.util.Locale.US, "%d MB (%.2f GB)", sharedRamMb, sharedRamGb),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = sharedRamMb.toFloat(),
                    onValueChange = { raw ->
                        val stepped = ((raw / 32f).toInt() * 32).coerceIn(128, deviceMaxRamMb)
                        resourceViewModel.updateLimits(maxRamShareMb = stepped)
                    },
                    onValueChangeFinished = {
                        syncEngine.forceRebalanceLayers()
                    },
                    valueRange = 128f..deviceMaxRamMb.toFloat()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Enable Wi-Fi Compute Pooling", fontSize = 13.sp)
                    Switch(
                        checked = resPolicy.isSharingEnabled,
                        onCheckedChange = { enabled ->
                            resourceViewModel.setSharingEnabledWithConsent(enabled)
                            distributedViewModel.toggleExperimentalMode(enabled)
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Keep CPU & Wi-Fi Awake", fontSize = 13.sp)
                    Switch(
                        checked = syncState.wakeLockEnabled,
                        onCheckedChange = { syncEngine.setWakeLockEnabled(it) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("OLED Pure-Black Theme", fontSize = 13.sp)
                    Switch(
                        checked = syncState.oledPureBlack,
                        onCheckedChange = { syncEngine.setOledPureBlack(it) }
                    )
                }

                Text(text = "Text Scale: ${syncState.fontScalePercent}%", fontSize = 12.sp)
                Slider(
                    value = syncState.fontScalePercent.toFloat(),
                    onValueChange = { syncEngine.setFontScalePercent(it.toInt()) },
                    valueRange = 85f..135f
                )

                Text(text = "Max Output Tokens: ${syncState.maxOutputTokens}", fontSize = 12.sp)
                Slider(
                    value = syncState.maxOutputTokens.toFloat(),
                    onValueChange = { syncEngine.setMaxOutputTokens(it.toInt()) },
                    valueRange = 64f..1024f
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { syncEngine.forceRebalanceLayers() },
                        shape = CircleShape,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Rebalance", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { scope.launch { syncEngine.runClusterBenchmark() } },
                        shape = CircleShape,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Ping Link", fontSize = 12.sp)
                    }
                }

                Text(
                    text = syncState.lastBenchmarkSummary,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.secondary
                )
                Text(
                    text = "Native Engine: $nativeStatsText",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 2. Shared Clipboard, Memory Vault & System Instruction
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Shared Clipboard & Memory Vault", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(
                    text = if (syncState.sharedClipboard.isBlank()) {
                        "Shared clipboard empty."
                    } else {
                        "[${syncState.sharedClipboardSource}]: ${syncState.sharedClipboard.take(160)}"
                    },
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val clipText = clipboard.getText()?.text.orEmpty()
                            if (clipText.isNotBlank()) syncEngine.pushSharedClipboard(clipText)
                        },
                        shape = CircleShape,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Push Clipboard", fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            if (syncState.sharedClipboard.isNotBlank()) {
                                clipboard.setText(AnnotatedString(syncState.sharedClipboard))
                            }
                        },
                        shape = CircleShape,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Copy to Phone", fontSize = 11.sp)
                    }
                }

                OutlinedTextField(
                    value = customSysInput,
                    onValueChange = {
                        customSysInput = it
                        syncEngine.setCustomSystemInstruction(it)
                    },
                    label = { Text("Custom System Instruction") },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 2
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = memoryInput,
                        onValueChange = { memoryInput = it },
                        label = { Text("Pin fact across both phones...") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (memoryInput.isNotBlank()) {
                                syncEngine.addPinnedMemory(memoryInput)
                                memoryInput = ""
                            }
                        },
                        shape = CircleShape
                    ) {
                        Text("Pin")
                    }
                }

                syncState.pinnedMemories.forEachIndexed { idx, mem ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(text = mem, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { syncEngine.removePinnedMemory(idx) }) {
                            Text("Remove", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }

        // 3. Encrypted Backup & Diagnostic Logs
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Backup & Diagnostics", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                OutlinedTextField(
                    value = backupPassphrase,
                    onValueChange = { backupPassphrase = it },
                    label = { Text("AES Backup Passphrase") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { exportBackupLauncher.launch("nexus_backup.nxs") },
                        enabled = backupPassphrase.isNotBlank(),
                        shape = CircleShape,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Export", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { restoreBackupLauncher.launch(arrayOf("*/*")) },
                        enabled = backupPassphrase.isNotBlank(),
                        shape = CircleShape,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Restore", fontSize = 12.sp)
                    }
                }
                backupStatus?.let {
                    Text(text = it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                }

                val logs by ServiceLogger.logs.collectAsStateWithLifecycle()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Engine Logs (${logs.size})", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    Row {
                        if (showLogs && logs.isNotEmpty()) {
                            TextButton(onClick = {
                                clipboard.setText(AnnotatedString(logs.joinToString("\n") { "[${it.timestamp}] [${it.level}] ${it.message}" }))
                            }) {
                                Text("Copy", fontSize = 11.sp)
                            }
                            TextButton(onClick = { ServiceLogger.clear() }) {
                                Text("Clear", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                        TextButton(onClick = { showLogs = !showLogs }) {
                            Text(if (showLogs) "Hide" else "Show", fontSize = 12.sp)
                        }
                    }
                }
                if (showLogs) {
                    logs.take(15).forEach { entry ->
                        Text(
                            text = "[${entry.timestamp}] [${entry.level}] ${entry.message}",
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
