package com.nexusai.server.core

import android.content.Context
import com.nexusai.server.ai.LocalAiEngine
import com.nexusai.server.backup.EncryptedBackupManager
import com.nexusai.server.device.DeviceInfoProvider
import com.nexusai.server.devicehub.DeviceHubManager
import com.nexusai.server.distributed.DistributedInferenceCoordinator
import com.nexusai.server.model.ModelManager
import com.nexusai.server.network.NetworkManager
import com.nexusai.server.resources.ResourceManager
import com.nexusai.server.security.DeviceIdentityManager
import com.nexusai.server.security.PairingManager
import com.nexusai.server.security.TrustedDeviceRegistry
import com.nexusai.server.storage.NexusDatabase
import com.nexusai.server.sync.DualDeviceSyncEngine

/**
 * Single authoritative lifecycle container for NEXUS AI.
 */
class NexusCoreContainer(context: Context) {
    private val appContext = context.applicationContext

    val deviceInfoProvider = DeviceInfoProvider(appContext)
    val identityManager = DeviceIdentityManager()
    val trustedRegistry = TrustedDeviceRegistry(appContext)
    val pairingManager = PairingManager(identityManager, trustedRegistry)

    val database = NexusDatabase(appContext)
    val modelManager = ModelManager(appContext)
    val aiEngine = LocalAiEngine(appContext)

    val resourceManager = ResourceManager(appContext, trustedRegistry)
    val distributedCoordinator = DistributedInferenceCoordinator(appContext, trustedRegistry)
    val deviceHubManager = DeviceHubManager(appContext, trustedRegistry)
    val networkManager = NetworkManager(appContext)

    val syncEngine = DualDeviceSyncEngine(
        context = appContext,
        db = database,
        aiEngine = aiEngine,
        resourceManager = resourceManager,
        trustedRegistry = trustedRegistry,
        pairingManager = pairingManager
    )

    val backupManager = EncryptedBackupManager(
        context = appContext,
        database = database,
        trustedRegistry = trustedRegistry,
        resourcePolicyStore = resourceManager.policyStore,
        networkPolicyStore = networkManager.policyStore,
        modelManager = modelManager
    )

    fun refreshAllAuthorities() {
        trustedRegistry.reload()
        modelManager.refreshModels()
        resourceManager.refreshAndEnforceSafeguards()
        networkManager.refreshNetworkState()
    }
}
