package com.nexusai.server.model

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.nexusai.server.device.DeviceInfoProvider
import com.nexusai.server.logging.ServiceLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class InstalledModel(
    val fileName: String,
    val absolutePath: String,
    val sizeMb: Long,
    val estimatedRamMb: Long,
    val isCompatibleWithDevice: Boolean,
    val compatibilityNote: String
)

class ModelManager(private val context: Context) {

    private val deviceInfoProvider = DeviceInfoProvider(context)
    val modelsDir: File = File(context.getExternalFilesDir(null) ?: context.filesDir, "models").apply {
        if (!exists()) mkdirs()
    }

    private val _installedModels = MutableStateFlow<List<InstalledModel>>(emptyList())
    val installedModels: StateFlow<List<InstalledModel>> = _installedModels.asStateFlow()

    fun refreshModels(): List<InstalledModel> {
        val availRamMb = deviceInfoProvider.getSnapshot().availableRamMb
        val files = modelsDir.listFiles { file ->
            file.isFile && file.name.endsWith(".gguf", ignoreCase = true)
        }?.sortedBy { it.name.lowercase() } ?: emptyList()

        val list = files.map { file ->
            val check = ModelValidator.validateGgufFile(file, availRamMb)
            InstalledModel(
                fileName = file.name,
                absolutePath = file.absolutePath,
                sizeMb = file.length() / (1024L * 1024L),
                estimatedRamMb = check.estimatedRamMb,
                isCompatibleWithDevice = check.isValid,
                compatibilityNote = check.reason
            )
        }
        _installedModels.value = list
        return list
    }

    suspend fun importModelFromUri(uri: Uri): Result<InstalledModel> = withContext(Dispatchers.IO) {
        try {
            val displayName = resolveFileName(uri) ?: "imported_model_${System.currentTimeMillis()}.gguf"
            if (!displayName.endsWith(".gguf", ignoreCase = true)) {
                return@withContext Result.failure(IllegalArgumentException("Please select a .gguf model file."))
            }

            val snapshot = deviceInfoProvider.getSnapshot()
            val freeStorageBytes = (snapshot.availableStorageGb * 1024 * 1024 * 1024).toLong()
            if (freeStorageBytes < 1024L * 1024L * 1024L) {
                return@withContext Result.failure(IllegalStateException("Less than 1 GB of storage remaining."))
            }

            val destFile = File(modelsDir, displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(65536)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                    }
                }
            } ?: return@withContext Result.failure(IllegalStateException("Could not open selected file."))

            val check = ModelValidator.validateGgufFile(destFile, snapshot.availableRamMb)
            if (!check.isValid && check.fileSizeBytes == 0L) {
                destFile.delete()
                return@withContext Result.failure(IllegalArgumentException(check.reason))
            }

            ServiceLogger.info("Imported model: ${destFile.name} (${destFile.length() / (1024 * 1024)} MB)")
            val updated = refreshModels()
            val imported = updated.first { it.absolutePath == destFile.absolutePath }
            Result.success(imported)
        } catch (e: Exception) {
            ServiceLogger.error("Model import failed: ${e.message}")
            Result.failure(e)
        }
    }

    fun deleteModel(model: InstalledModel): Boolean {
        val file = File(model.absolutePath)
        val deleted = if (file.exists()) file.delete() else false
        if (deleted) {
            ServiceLogger.info("Deleted model file: ${model.fileName}")
            refreshModels()
        }
        return deleted
    }

    private fun resolveFileName(uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }
}
