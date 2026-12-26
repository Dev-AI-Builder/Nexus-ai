package com.nexusai.server.ui.models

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import com.nexusai.server.NexusApplication
import com.nexusai.server.ai.EngineLifecycleState
import com.nexusai.server.ai.LlamaNativeBridge
import com.nexusai.server.model.InstalledModel
import com.nexusai.server.ui.chat.ChatViewModel
import com.nexusai.server.ui.theme.GeminiPillBorderBrush
import com.nexusai.server.ui.theme.GeminiSparkleBrush
import java.util.Locale

@Composable
fun ModelManagementScreen(
    chatViewModel: ChatViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by chatViewModel.uiState.collectAsStateWithLifecycle()
    val engine by chatViewModel.engineState.collectAsStateWithLifecycle()
    val sync by chatViewModel.syncState.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val localTel by (ctx.applicationContext as NexusApplication).core.resourceManager.telemetry.collectAsStateWithLifecycle()

    var installedModels by remember {
        mutableStateOf<List<InstalledModel>>(chatViewModel.modelManager.refreshModels())
    }

    LaunchedEffect(uiState.statusBanner, engine.status) {
        installedModels = chatViewModel.modelManager.refreshModels()
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            chatViewModel.importModel(uri)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, GeminiPillBorderBrush, RoundedCornerShape(24.dp))
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(GeminiSparkleBrush),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Memory,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = engine.loadedModelName ?: "No Model Active",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = when (engine.status) {
                                    EngineLifecycleState.READY -> String.format(
                                        Locale.US,
                                        "Ready • Context %d • %.1f tok/s",
                                        engine.contextLength,
                                        engine.lastTokensPerSecond
                                    )
                                    EngineLifecycleState.LOADING -> "Auto-balancing cluster RAM & pinning big cores..."
                                    EngineLifecycleState.GENERATING -> "Generating tokens..."
                                    EngineLifecycleState.ERROR -> engine.errorMessage ?: "Load error"
                                    EngineLifecycleState.UNLOADED -> "Import or tap Load on any .gguf model below"
                                },
                                fontSize = 12.sp,
                                color = if (engine.status == EngineLifecycleState.ERROR) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                            )
                        }
                        if (engine.status == EngineLifecycleState.LOADING) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        }
                    }

                    Text(
                        text = "Auto Cluster Split: ${sync.splitRatioLabel} • ${sync.mainLayerRange}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                            shape = CircleShape,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Import .GGUF", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = { installedModels = chatViewModel.modelManager.refreshModels() },
                            shape = CircleShape
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", modifier = Modifier.size(16.dp))
                        }
                        if (engine.status == EngineLifecycleState.READY) {
                            OutlinedButton(
                                onClick = { chatViewModel.unloadModel() },
                                shape = CircleShape
                            ) {
                                Icon(Icons.Rounded.StopCircle, contentDescription = "Unload", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }

        uiState.statusBanner?.let { banner ->
            item {
                Text(
                    text = banner,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }

        item {
            Text(
                text = "Local GGUF Models (${installedModels.size})",
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, start = 4.dp)
            )
        }

        if (installedModels.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("No GGUF Models Found", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(
                            text = "Tap Import .GGUF above to select a Q4_K_M / Q4_0 .gguf model from your Downloads folder. Small models run locally at max speed; large models auto-pool RAM across all linked phones.",
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        items(installedModels, key = { it.absolutePath }) { model ->
            val isLoaded = engine.loadedModelPath == model.absolutePath && engine.status == EngineLifecycleState.READY
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (isLoaded) Modifier.border(1.dp, GeminiPillBorderBrush, RoundedCornerShape(20.dp))
                        else Modifier
                    )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (isLoaded) Icons.Rounded.CheckCircle else Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = if (isLoaded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                text = model.fileName,
                                fontWeight = FontWeight.Medium,
                                fontSize = 14.sp,
                                maxLines = 1
                            )
                            Text(
                                text = "${model.sizeMb} MB • ${LlamaNativeBridge.evaluatePlacementCase(model.sizeMb, localTel.availableRamMb).label}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { chatViewModel.loadModel(model) },
                            enabled = !isLoaded && engine.status != EngineLifecycleState.LOADING && engine.status != EngineLifecycleState.GENERATING,
                            shape = CircleShape
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (isLoaded) "Active" else "Load", fontSize = 12.sp)
                        }
                        IconButton(
                            onClick = {
                                chatViewModel.deleteModel(model)
                                installedModels = chatViewModel.modelManager.refreshModels()
                            },
                            enabled = !isLoaded
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = "Delete",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
