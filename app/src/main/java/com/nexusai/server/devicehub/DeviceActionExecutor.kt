package com.nexusai.server.devicehub

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.nexusai.server.device.DeviceInfoProvider
import com.nexusai.server.resources.DeviceTelemetryMonitor
import org.json.JSONObject
import java.io.File

class DeviceActionExecutor(private val context: Context) {

    private val deviceInfoProvider = DeviceInfoProvider(context)
    private val telemetryMonitor = DeviceTelemetryMonitor(context)

    val approvedTransferDir: File = File(
        context.getExternalFilesDir(null) ?: context.filesDir,
        "nexus_transfers"
    ).apply { if (!exists()) mkdirs() }

    fun executeApprovedAction(command: SignedDeviceCommand): Result<String> {
        return when (command.actionType) {
            DeviceActionType.GET_DEVICE_DASHBOARD -> {
                val info = deviceInfoProvider.getSnapshot()
                val tele = telemetryMonitor.sample()
                val json = JSONObject().apply {
                    put("deviceModel", info.deviceModel)
                    put("androidVersion", info.androidVersion)
                    put("appVersion", info.appVersion)
                    put("batteryPercent", tele.batteryPercent)
                    put("isCharging", tele.isCharging)
                    put("thermalLabel", tele.thermalLabel)
                    put("availableRamMb", info.availableRamMb)
                    put("totalRamMb", info.totalRamMb)
                    put("availableStorageGb", String.format("%.2f", info.availableStorageGb))
                    put("isWifiConnected", tele.isWifiConnected)
                }.toString()
                Result.success(json)
            }

            DeviceActionType.LAUNCH_APP -> {
                val pkg = command.parameter.trim()
                if (!pkg.matches(Regex("^[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)+$"))) {
                    return Result.failure(IllegalArgumentException("Invalid Android package name."))
                }
                val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
                    ?: return Result.failure(IllegalStateException("App '$pkg' is not installed or has no launcher activity."))
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                Result.success("Launched application: $pkg")
            }

            DeviceActionType.OPEN_DEVICE_SETTINGS -> {
                val action = when (command.parameter.trim().lowercase()) {
                    "wifi" -> Settings.ACTION_WIFI_SETTINGS
                    "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                    "battery" -> Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
                    "notifications" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                    "app_details" -> Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                    else -> Settings.ACTION_SETTINGS
                }
                val intent = if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
                    Intent(action, Uri.fromParts("package", context.packageName, null))
                } else {
                    Intent(action)
                }
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                Result.success("Opened Android settings screen: $action")
            }

            DeviceActionType.TRANSFER_SELECTED_FILE -> {
                // Scoped strictly to approvedTransferDir; never scans personal storage
                val safeName = command.parameter.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
                if (safeName.isBlank()) {
                    return Result.failure(IllegalArgumentException("Invalid destination filename."))
                }
                Result.success("Ready to receive owner-selected file into ${approvedTransferDir.name}/$safeName")
            }

            DeviceActionType.REQUEST_SCREEN_SHARE -> {
                // MediaProjection cannot start silently; requires Activity-level system consent dialog
                Result.success("Owner approved screen-share prompt; awaiting Android MediaProjection system dialog.")
            }
        }
    }
}
