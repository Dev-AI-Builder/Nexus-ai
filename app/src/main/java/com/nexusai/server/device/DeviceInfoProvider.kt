package com.nexusai.server.device

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.nexusai.server.BuildConfig

data class DeviceResourceSnapshot(
    val deviceModel: String,
    val hardwareBoard: String,
    val androidVersion: String,
    val appVersion: String,
    val totalRamMb: Long,
    val availableRamMb: Long,
    val isLowMemory: Boolean,
    val totalStorageGb: Double,
    val availableStorageGb: Double
)

class DeviceInfoProvider(private val context: Context) {

    fun getSnapshot(): DeviceResourceSnapshot {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)

        val totalRamMb = memInfo.totalMem / (1024L * 1024L)
        val availRamMb = memInfo.availMem / (1024L * 1024L)

        val statFs = StatFs(Environment.getDataDirectory().path)
        val bytesPerGb = 1024.0 * 1024.0 * 1024.0
        val totalStorageGb = (statFs.blockCountLong * statFs.blockSizeLong) / bytesPerGb
        val availStorageGb = (statFs.availableBlocksLong * statFs.blockSizeLong) / bytesPerGb

        val manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val model = Build.MODEL
        val displayModel = if (model.startsWith(manufacturer, ignoreCase = true)) {
            model
        } else {
            "$manufacturer $model"
        }

        return DeviceResourceSnapshot(
            deviceModel = displayModel,
            hardwareBoard = Build.HARDWARE,
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            isLowMemory = memInfo.lowMemory,
            totalStorageGb = totalStorageGb,
            availableStorageGb = availStorageGb
        )
    }
}
