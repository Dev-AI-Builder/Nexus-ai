package com.nexusai.server.logging

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LogEntry(
    val timestamp: String,
    val level: String,
    val message: String
)

object ServiceLogger {
    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val fullDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val fileLock = Any()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var runtimeLogFile: File? = null

    @Volatile
    private var crashLogFile: File? = null

    private var publicRuntimeUri: android.net.Uri? = null

    private fun mirrorToPublicDownloads(line: String, isCrash: Boolean = false) {
        val ctx = appContext ?: return
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return
        try {
            val resolver = ctx.contentResolver
            val uri = if (isCrash) {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "nexus_crash_$stamp.log")
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_DOWNLOADS}/NexusAI-Logs")
                }
                resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            } else {
                publicRuntimeUri ?: run {
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "nexus_runtime_$stamp.txt")
                        put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain")
                        put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_DOWNLOADS}/NexusAI-Logs")
                    }
                    resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)?.also {
                        publicRuntimeUri = it
                    }
                }
            } ?: return
            resolver.openOutputStream(uri, "wa")?.use { out ->
                out.write(line.toByteArray(Charsets.UTF_8))
                out.flush()
            }
        } catch (_: Exception) {
        }
    }


    fun initFileLogging(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        try {
            val baseDir = ctx.getExternalFilesDir("logs") ?: File(ctx.filesDir, "logs")
            if (!baseDir.exists()) baseDir.mkdirs()
            runtimeLogFile = File(baseDir, "nexus_runtime.log")
            crashLogFile = File(baseDir, "nexus_crash.log")

            installCrashHandler()
            info("File logging ready: ${runtimeLogFile?.absolutePath}")
        } catch (_: Exception) {
        }
    }

    private fun installCrashHandler() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                writeCrashReport(thread, throwable)
            } catch (_: Exception) {
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    fun writeCrashReport(thread: Thread, throwable: Throwable) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val now = synchronized(fullDateFormat) { fullDateFormat.format(Date()) }
        val rt = Runtime.getRuntime()
        val usedHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val maxHeapMb = rt.maxMemory() / (1024L * 1024L)

        val report = buildString {
            appendLine("==================================================")
            appendLine("NEXUS AI CRASH REPORT — $now")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
            appendLine("ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("Heap: ${usedHeapMb}MB / ${maxHeapMb}MB | Thread: ${thread.name}")
            appendLine("--------------------------------------------------")
            appendLine(sw.toString())
            appendLine("Recent Runtime Logs:")
            _logs.value.take(25).reversed().forEach {
                appendLine("[${it.timestamp}] [${it.level}] ${it.message}")
            }
            appendLine("==================================================")
            appendLine()
        }

        synchronized(fileLock) {
            crashLogFile?.appendText(report)
            runtimeLogFile?.appendText(report)
        }

        val ctx = appContext ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "nexus_crash_$stamp.log")
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/NexusAI-Logs")
                }
                val resolver = ctx.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(report.toByteArray(Charsets.UTF_8))
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun getLogDirectoryPath(): String {
        return runtimeLogFile?.parentFile?.absolutePath ?: "Android/data/com.nexusai.server/files/logs"
    }

    fun info(message: String) = append("INFO", message)
    fun warn(message: String) = append("WARN", message)
    fun error(message: String) = append("ERROR", message)

    private fun append(level: String, message: String) {
        val shortTime = synchronized(timeFormat) { timeFormat.format(Date()) }
        val fullTime = synchronized(fullDateFormat) { fullDateFormat.format(Date()) }
        val entry = LogEntry(
            timestamp = shortTime,
            level = level,
            message = message
        )
        _logs.update { current ->
            (listOf(entry) + current).take(100)
        }
        synchronized(fileLock) {
            try {
                val f = runtimeLogFile ?: return
                if (f.exists() && f.length() > 512L * 1024L) {
                    val backup = File(f.parentFile, "nexus_runtime_prev.log")
                    if (backup.exists()) backup.delete()
                    f.renameTo(backup)
                }
                val formatted = "[$fullTime] [$level] $message\n"
                f.appendText(formatted)
                mirrorToPublicDownloads(formatted, isCrash = false)
            } catch (_: Exception) {
            }
        }
    }

    fun clear() {
        _logs.value = emptyList()
    }
}
