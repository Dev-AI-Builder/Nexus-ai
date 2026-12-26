package com.nexusai.server.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.nexusai.server.BuildConfig
import com.nexusai.server.MainActivity
import com.nexusai.server.R
import com.nexusai.server.config.ServerConfig
import com.nexusai.server.logging.ServiceLogger
import com.nexusai.server.network.HealthServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CoordinatorStatus(
    val isRunning: Boolean = false,
    val endpointUrl: String = "http://${ServerConfig.LOOPBACK_HOST}:${ServerConfig.DEFAULT_PORT}/health",
    val lastStartTime: String? = null,
    val lastError: String? = null,
    val wakeLocksHeld: Boolean = false
)

class CoordinatorService : Service() {

    private var healthServer: HealthServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        healthServer = HealthServer(
            host = ServerConfig.LOOPBACK_HOST,
            port = ServerConfig.DEFAULT_PORT,
            appVersion = BuildConfig.VERSION_NAME,
            onError = { err ->
                _status.update { it.copy(lastError = err) }
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                ServiceLogger.info("Stop requested by user.")
                shutdownService()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                startForegroundSafe()
                acquirePerformanceLocks()
                if (healthServer?.isRunning == true) {
                    ServiceLogger.info("Coordinator service already active.")
                    return START_STICKY
                }

                val started = healthServer?.start() == true
                if (started) {
                    val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                    _status.update {
                        it.copy(
                            isRunning = true,
                            lastStartTime = now,
                            lastError = null,
                            wakeLocksHeld = true
                        )
                    }
                    ServiceLogger.info("CoordinatorService started with low-latency Wi-Fi & CPU locks.")
                } else {
                    shutdownService()
                }
            }
        }
        return START_STICKY
    }

    @Suppress("DEPRECATION")
    private fun acquirePerformanceLocks() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NexusAI::ClusterCpuLock").apply {
                    setReferenceCounted(false)
                    acquire(6 * 60 * 60 * 1000L)
                }
            }
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "NexusAI::ClusterWifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            ServiceLogger.warn("Performance lock warning: ${e.message}")
        }
    }

    private fun releasePerformanceLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        } finally {
            wakeLock = null
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        } finally {
            wifiLock = null
        }
    }

    private fun startForegroundSafe() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, CoordinatorService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, getString(R.string.notif_channel_id))
            .setContentTitle(getString(R.string.notif_title))
            .setContentText("2-Phone Wi-Fi Sync & Low-Latency Lock Active")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop Server", stopPendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            getString(R.string.notif_channel_id),
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent status for NEXUS AI local coordinator server"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun shutdownService() {
        releasePerformanceLocks()
        healthServer?.stop()
        _status.update { it.copy(isRunning = false, wakeLocksHeld = false) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            @Suppress("DEPRECATION")
            stopForeground(true)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        releasePerformanceLocks()
        healthServer?.stop()
        _status.update { it.copy(isRunning = false, wakeLocksHeld = false) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.nexusai.server.action.START"
        const val ACTION_STOP = "com.nexusai.server.action.STOP"
        private const val NOTIFICATION_ID = 1001

        private val _status = MutableStateFlow(CoordinatorStatus())
        val status: StateFlow<CoordinatorStatus> = _status.asStateFlow()

        fun startService(context: Context) {
            val intent = Intent(context, CoordinatorService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, CoordinatorService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
