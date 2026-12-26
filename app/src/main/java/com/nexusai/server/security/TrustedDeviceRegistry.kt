package com.nexusai.server.security

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class DeviceRole {
    COORDINATOR,
    COMPANION
}

data class DevicePermissions(
    // All permissions default strictly to OFF upon pairing
    val allowBasicStatus: Boolean = false,
    val allowResourceSharing: Boolean = false,
    val allowDistributedInference: Boolean = false,
    val allowDeviceHub: Boolean = false,
    val allowFileTransfer: Boolean = false,
    val allowScreenSharing: Boolean = false
)

data class TrustedDevice(
    val deviceId: String,
    val deviceName: String,
    val role: DeviceRole,
    val publicKeyBase64: String,
    val fingerprintHex: String,
    val pairedAtMs: Long,
    val lastSeenMs: Long,
    val lastKnownHost: String? = null,
    val lastKnownPort: Int = 8766,
    val isRevoked: Boolean = false,
    val permissions: DevicePermissions = DevicePermissions()
) {
    val shortFingerprint: String
        get() = fingerprintHex.chunked(4).take(4).joinToString("-")
}

class TrustedDeviceRegistry(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _devices = MutableStateFlow<List<TrustedDevice>>(emptyList())
    val devices: StateFlow<List<TrustedDevice>> = _devices.asStateFlow()

    init {
        reload()
    }

    @Synchronized
    fun reload() {
        val raw = prefs.getString(KEY_DEVICES_JSON, "[]") ?: "[]"
        val list = mutableListOf<TrustedDevice>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val permObj = obj.optJSONObject("permissions") ?: JSONObject()
                list.add(
                    TrustedDevice(
                        deviceId = obj.getString("deviceId"),
                        deviceName = obj.getString("deviceName"),
                        role = DeviceRole.valueOf(obj.optString("role", DeviceRole.COMPANION.name)),
                        publicKeyBase64 = obj.getString("publicKeyBase64"),
                        fingerprintHex = obj.getString("fingerprintHex"),
                        pairedAtMs = obj.getLong("pairedAtMs"),
                        lastSeenMs = obj.optLong("lastSeenMs", obj.getLong("pairedAtMs")),
                        lastKnownHost = obj.optString("lastKnownHost", "").ifBlank { null },
                        lastKnownPort = obj.optInt("lastKnownPort", 8766),
                        isRevoked = obj.optBoolean("isRevoked", false),
                        permissions = DevicePermissions(
                            allowBasicStatus = permObj.optBoolean("allowBasicStatus", false),
                            allowResourceSharing = permObj.optBoolean("allowResourceSharing", false),
                            allowDistributedInference = permObj.optBoolean("allowDistributedInference", false),
                            allowDeviceHub = permObj.optBoolean("allowDeviceHub", false),
                            allowFileTransfer = permObj.optBoolean("allowFileTransfer", false),
                            allowScreenSharing = permObj.optBoolean("allowScreenSharing", false)
                        )
                    )
                )
            }
        } catch (_: Exception) {
            // Preserve safe empty list if storage was corrupted
        }
        _devices.value = list
    }

    @Synchronized
    fun registerApprovedDevice(device: TrustedDevice) {
        // Enforce all permissions OFF on initial pairing
        val sanitized = device.copy(
            isRevoked = false,
            permissions = DevicePermissions()
        )
        val updated = _devices.value.filterNot { it.deviceId == sanitized.deviceId } + sanitized
        saveList(updated)
    }

    @Synchronized
    fun updatePermissions(deviceId: String, newPermissions: DevicePermissions) {
        val updated = _devices.value.map { dev ->
            if (dev.deviceId == deviceId && !dev.isRevoked) {
                dev.copy(permissions = newPermissions)
            } else {
                dev
            }
        }
        saveList(updated)
    }

    @Synchronized
    fun updateEndpoint(deviceId: String, host: String?, port: Int) {
        val updated = _devices.value.map { dev ->
            if (dev.deviceId == deviceId) {
                dev.copy(
                    lastKnownHost = host,
                    lastKnownPort = port,
                    lastSeenMs = System.currentTimeMillis()
                )
            } else {
                dev
            }
        }
        saveList(updated)
    }

    @Synchronized
    fun revokeDevice(deviceId: String) {
        val updated = _devices.value.map { dev ->
            if (dev.deviceId == deviceId) {
                dev.copy(
                    isRevoked = true,
                    permissions = DevicePermissions()
                )
            } else {
                dev
            }
        }
        saveList(updated)
    }

    @Synchronized
    fun removeRevokedDevice(deviceId: String) {
        val updated = _devices.value.filterNot { it.deviceId == deviceId }
        saveList(updated)
    }

    fun isDeviceAuthorized(deviceId: String): Boolean {
        val dev = _devices.value.find { it.deviceId == deviceId } ?: return false
        return !dev.isRevoked
    }

    fun getActiveDevice(deviceId: String): TrustedDevice? {
        return _devices.value.find { it.deviceId == deviceId && !it.isRevoked }
    }

    private fun saveList(list: List<TrustedDevice>) {
        val arr = JSONArray()
        for (dev in list) {
            val permObj = JSONObject().apply {
                put("allowBasicStatus", dev.permissions.allowBasicStatus)
                put("allowResourceSharing", dev.permissions.allowResourceSharing)
                put("allowDistributedInference", dev.permissions.allowDistributedInference)
                put("allowDeviceHub", dev.permissions.allowDeviceHub)
                put("allowFileTransfer", dev.permissions.allowFileTransfer)
                put("allowScreenSharing", dev.permissions.allowScreenSharing)
            }
            val obj = JSONObject().apply {
                put("deviceId", dev.deviceId)
                put("deviceName", dev.deviceName)
                put("role", dev.role.name)
                put("publicKeyBase64", dev.publicKeyBase64)
                put("fingerprintHex", dev.fingerprintHex)
                put("pairedAtMs", dev.pairedAtMs)
                put("lastSeenMs", dev.lastSeenMs)
                put("lastKnownHost", dev.lastKnownHost ?: "")
                put("lastKnownPort", dev.lastKnownPort)
                put("isRevoked", dev.isRevoked)
                put("permissions", permObj)
            }
            arr.put(obj)
        }
        prefs.edit().putString(KEY_DEVICES_JSON, arr.toString()).apply()
        _devices.value = list
    }

    companion object {
        private const val PREFS_NAME = "nexus_trusted_devices_v1"
        private const val KEY_DEVICES_JSON = "trusted_devices_json"
    }
}
