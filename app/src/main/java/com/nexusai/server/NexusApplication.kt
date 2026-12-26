package com.nexusai.server

import android.app.Application
import android.os.Environment
import com.nexusai.server.core.NexusCoreContainer
import com.nexusai.server.logging.ServiceLogger
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class NexusApplication : Application() {

    lateinit var core: NexusCoreContainer
        private set

    override fun onCreate() {
        installCrashRecorder()
        super.onCreate()
        ServiceLogger.initFileLogging(this)
        core = NexusCoreContainer(this)
        ServiceLogger.info("NEXUS AI ${BuildConfig.VERSION_NAME} initialized (all sharing & remote defaults OFF).")
    }

    private fun installCrashRecorder() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val report = "=== NEXUS AI CRASH ($stamp) on thread ${thread.name} ===\n$sw\n"
                getExternalFilesDir(null)?.let { dir ->
                    File(dir, "nexus_crash.txt").writeText(report)
                }
                @Suppress("DEPRECATION")
                val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (dlDir != null && (dlDir.exists() || dlDir.mkdirs())) {
                    File(dlDir, "nexus_crash.txt").writeText(report)
                }
            } catch (_: Throwable) {
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}
