package com.nexusai.server.ui.security

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nexusai.server.NexusApplication
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.security.DeviceIdentityManager
import com.nexusai.server.security.DevicePermissions
import com.nexusai.server.security.DiscoveredHost
import com.nexusai.server.security.LocalDeviceIdentity
import com.nexusai.server.security.PairingInviteTicket
import com.nexusai.server.security.PairingManager
import com.nexusai.server.security.PendingPairingRequest
import com.nexusai.server.security.TrustedDevice
import com.nexusai.server.security.TrustedDeviceRegistry
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SecurityUiState(
    val localIdentity: LocalDeviceIdentity,
    val localIpAddress: String = "",
    val activeInvite: PairingInviteTicket? = null,
    val isListeningForPeer: Boolean = false,
    val isScanningHosts: Boolean = false,
    val discoveredHosts: List<DiscoveredHost> = emptyList(),
    val isConnectingToHost: Boolean = false,
    val pendingApproval: PendingPairingRequest? = null,
    val companionGeneratedResponse: String? = null,
    val companionSasCode: String? = null,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

class SecurityViewModel(application: Application) : AndroidViewModel(application) {

    private val core = (application as NexusApplication).core
    private val identityManager = core.identityManager
    val registry = core.trustedRegistry
    private val pairingManager = core.pairingManager

    val trustedDevices: StateFlow<List<TrustedDevice>> = registry.devices

    private val _uiState = MutableStateFlow(
        SecurityUiState(
            localIdentity = identityManager.getOrCreateIdentity(),
            localIpAddress = pairingManager.detectLocalWifiIpv4() ?: ""
        )
    )

    fun refreshLocalIp() {
        _uiState.update { it.copy(localIpAddress = pairingManager.detectLocalWifiIpv4() ?: "") }
    }
    val uiState: StateFlow<SecurityUiState> = _uiState.asStateFlow()
    private var listenJob: Job? = null

    fun scanNearbyHosts() {
        if (_uiState.value.isScanningHosts) return
        _uiState.update { it.copy(isScanningHosts = true, localIpAddress = pairingManager.detectLocalWifiIpv4() ?: "") }
        viewModelScope.launch {
            val hosts = pairingManager.scanForQuickPairHosts()
            _uiState.update {
                it.copy(
                    isScanningHosts = false,
                    discoveredHosts = hosts
                )
            }
        }
    }

    fun generateInvite() {
        listenJob?.cancel()
        pairingManager.stopQuickPairListener()
        val ticket = pairingManager.createCoordinatorInvite()
        _uiState.update {
            it.copy(
                activeInvite = ticket,
                isListeningForPeer = true,
                pendingApproval = null,
                statusMessage = "Broadcasting on Wi-Fi/Hotspot (expires in 3 min)...",
                isError = false
            )
        }
        listenJob = viewModelScope.launch {
            val res = pairingManager.awaitLanQuickPair(ticket)
            res.fold(
                onSuccess = { pending ->
                    _uiState.update {
                        it.copy(
                            isListeningForPeer = false,
                            activeInvite = null,
                            pendingApproval = pending,
                            statusMessage = "Device '${pending.companionName}' verified! Tap Approve below.",
                            isError = false
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isListeningForPeer = false,
                            statusMessage = err.message ?: "Quick Pair listener closed.",
                            isError = true
                        )
                    }
                }
            )
        }
    }

    fun cancelQuickPair() {
        listenJob?.cancel()
        pairingManager.stopQuickPairListener()
        _uiState.update {
            it.copy(
                activeInvite = null,
                isListeningForPeer = false,
                statusMessage = "Quick Pair cancelled.",
                isError = false
            )
        }
    }

    fun connectWithPin(hostIp: String, pin: String) {
        _uiState.update {
            it.copy(
                isConnectingToHost = true,
                statusMessage = "Connecting to $hostIp...",
                isError = false
            )
        }
        viewModelScope.launch {
            val res = pairingManager.connectLanQuickPair(hostIp, pin)
            res.fold(
                onSuccess = { (hostName, sas) ->
                    core.syncEngine.setCompanionTargetHost(hostIp)
                    _uiState.update {
                        it.copy(
                            isConnectingToHost = false,
                            companionSasCode = sas,
                            statusMessage = "Connected to $hostName! Tap Approve on the host phone (Code: $sas).",
                            isError = false
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isConnectingToHost = false,
                            statusMessage = err.message ?: "Connection failed.",
                            isError = true
                        )
                    }
                }
            )
        }
    }

    fun verifyIncomingResponse(rawResponse: String) {
        val res = pairingManager.verifyCompanionResponse(rawResponse)
        res.fold(
            onSuccess = { pending ->
                _uiState.update {
                    it.copy(
                        pendingApproval = pending,
                        activeInvite = null,
                        isListeningForPeer = false,
                        statusMessage = "Signature verified! Confirm code ${pending.shortAuthString} and approve.",
                        isError = false
                    )
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(
                        statusMessage = err.message ?: "Pairing verification failed.",
                        isError = true
                    )
                }
            }
        )
    }

    fun approvePendingDevice() {
        val pending = _uiState.value.pendingApproval ?: return
        pairingManager.approvePendingPairing(pending)
        _uiState.update {
            it.copy(
                pendingApproval = null,
                statusMessage = "Paired ${pending.companionName}. All permissions remain OFF until enabled.",
                isError = false
            )
        }
    }

    fun rejectPendingDevice() {
        val pending = _uiState.value.pendingApproval ?: return
        ServiceLogger.warn("Owner rejected pairing request from ${pending.companionName}.")
        _uiState.update {
            it.copy(
                pendingApproval = null,
                statusMessage = "Rejected pairing request from ${pending.companionName}.",
                isError = false
            )
        }
    }

    fun acceptInviteAsCompanion(rawInvite: String) {
        val res = pairingManager.acceptInviteAsCompanion(rawInvite)
        res.fold(
            onSuccess = { (responseToken, sas) ->
                _uiState.update {
                    it.copy(
                        companionGeneratedResponse = responseToken,
                        companionSasCode = sas,
                        statusMessage = "Signed response generated (Code: $sas).",
                        isError = false
                    )
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(
                        statusMessage = err.message ?: "Could not process invite.",
                        isError = true
                    )
                }
            }
        )
    }

    fun updateDevicePermissions(deviceId: String, permissions: DevicePermissions) {
        registry.updatePermissions(deviceId, permissions)
        ServiceLogger.info("Updated explicit permissions for device $deviceId.")
    }

    fun revokeDevice(deviceId: String, deviceName: String) {
        registry.revokeDevice(deviceId)
        ServiceLogger.warn("Revoked trust and cleared all permissions for $deviceName ($deviceId).")
        _uiState.update {
            it.copy(
                statusMessage = "Revoked $deviceName. All access immediately terminated.",
                isError = false
            )
        }
    }

    fun rotateLocalIdentity() {
        listenJob?.cancel()
        pairingManager.stopQuickPairListener()
        val updated = identityManager.rotateIdentity()
        _uiState.update {
            it.copy(
                localIdentity = updated,
                activeInvite = null,
                isListeningForPeer = false,
                pendingApproval = null,
                statusMessage = "Local Keystore identity rotated. Previously paired devices must re-pair.",
                isError = false
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        pairingManager.stopQuickPairListener()
    }
}
