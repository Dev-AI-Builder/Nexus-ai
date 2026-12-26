package com.nexusai.server.ui.distributed

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nexusai.server.NexusApplication
import com.nexusai.server.distributed.DistributedInferenceCoordinator
import com.nexusai.server.distributed.DistributedUiState
import com.nexusai.server.model.InstalledModel
import com.nexusai.server.model.ModelManager
import com.nexusai.server.security.TrustedDeviceRegistry
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class DistributedViewModel(application: Application) : AndroidViewModel(application) {

    private val core = (application as NexusApplication).core
    private val registry = core.trustedRegistry
    private val modelManager = core.modelManager
    val coordinator = core.distributedCoordinator

    val uiState: StateFlow<DistributedUiState> = coordinator.state

    fun toggleExperimentalMode(enabled: Boolean) {
        registry.reload()
        coordinator.setExperimentalModeEnabled(enabled)
    }

    fun buildPartitionPlanForFirstInstalledModel() {
        viewModelScope.launch {
            registry.reload()
            val models: List<InstalledModel> = modelManager.refreshModels()
            val target: InstalledModel? = models.firstOrNull { model -> model.isCompatibleWithDevice }
            if (target == null) {
                coordinator.fallbackToLocal("No compatible local GGUF model installed to partition.")
                return@launch
            }
            coordinator.prepareDistributedSession(target)
        }
    }

    fun resetToLocalDefault() {
        coordinator.cancelAndResetToLocal()
    }
}
