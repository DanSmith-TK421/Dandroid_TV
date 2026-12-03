package com.dandroid.tv.camera

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dandroid.tv.R
import com.dandroid.tv.data.CameraStore
import com.dandroid.tv.model.CameraProfile
import com.dandroid.tv.model.DoorbellWatchConfig
import com.dandroid.tv.ui.MainActivity

/**
 * Always-ready background foreground service listening on UDP port 20005 for Tapo H200 / D230
 * doorbell ring packets and automatically popping up a Floating PiP live feed over TV playback.
 */
class DoorbellWatchService : Service() {

    private lateinit var cameraStore: CameraStore
    private val mainHandler = Handler(Looper.getMainLooper())
    private var ringMonitor: DoorbellRingMonitor? = null
    private var currentConfig: DoorbellWatchConfig = DoorbellWatchConfig()

    override fun onCreate() {
        super.onCreate()
        cameraStore = CameraStore(applicationContext)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopMonitor()
                DoorbellWatchState.update(
                    DoorbellWatchState.Snapshot(
                        isWatching = false,
                        lastRingTimeMs = DoorbellWatchState.current.lastRingTimeMs
                    )
                )
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START, ACTION_RELOAD_CONFIG, null -> {
                val config = cameraStore.getDoorbellWatchConfig()
                val cameras = cameraStore.getCameras()
                val doorbell = config.doorbellCameraId?.let { id -> cameras.firstOrNull { it.id == id } }
                    ?: cameras.firstOrNull { it.isDoorbell() }

                if (!config.enabled || doorbell == null || !Settings.canDrawOverlays(this)) {
                    stopMonitor()
                    DoorbellWatchState.update(
                        DoorbellWatchState.Snapshot(
                            isWatching = false,
                            lastRingTimeMs = DoorbellWatchState.current.lastRingTimeMs
                        )
                    )
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundWithNotification(doorbell)
                applyConfig(doorbell, config)
                return START_STICKY
            }

            else -> return START_NOT_STICKY
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopMonitor()
        DoorbellWatchState.update(
            DoorbellWatchState.Snapshot(
                isWatching = false,
                lastRingTimeMs = DoorbellWatchState.current.lastRingTimeMs
            )
        )
        super.onDestroy()
    }

    private fun applyConfig(doorbell: CameraProfile, config: DoorbellWatchConfig) {
        stopMonitor()
        currentConfig = config
        ringMonitor = DoorbellRingMonitor(
            expectedHubIp = doorbell.host,
            onDoorbellRing = {
                val now = System.currentTimeMillis()
                mainHandler.post {
                    DoorbellWatchState.update(
                        DoorbellWatchState.Snapshot(
                            isWatching = true,
                            cameraId = doorbell.id,
                            cameraName = doorbell.name,
                            lastRingTimeMs = now
                        )
                    )
                    CameraPipService.startFromAlert(
                        context = this,
                        cameraId = doorbell.id,
                        alertReason = getString(R.string.doorbell_alert_ringing),
                        autoUnmute = currentConfig.autoUnmuteOnRing,
                        autoHideSeconds = currentConfig.autoHideSeconds
                    )
                }
            }
        ).also { it.start() }

        DoorbellWatchState.update(
            DoorbellWatchState.Snapshot(
                isWatching = true,
                cameraId = doorbell.id,
                cameraName = doorbell.name,
                lastRingTimeMs = DoorbellWatchState.current.lastRingTimeMs
            )
        )
    }

    private fun stopMonitor() {
        ringMonitor?.stop()
        ringMonitor = null
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.doorbell_watch_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
    }

    private fun startForegroundWithNotification(doorbell: CameraProfile) {
        val openHome = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DoorbellWatchService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sidebar_cameras)
            .setContentTitle(getString(R.string.doorbell_watch_notif_title_fmt, doorbell.name))
            .setContentText(getString(R.string.doorbell_watch_notif_text))
            .setOngoing(true)
            .setContentIntent(openHome)
            .addAction(0, getString(R.string.doorbell_watch_action_stop), stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    companion object {
        const val ACTION_START = "com.dandroid.tv.camera.action.START_DOORBELL_WATCH"
        const val ACTION_STOP = "com.dandroid.tv.camera.action.STOP_DOORBELL_WATCH"
        const val ACTION_RELOAD_CONFIG = "com.dandroid.tv.camera.action.RELOAD_DOORBELL_WATCH"

        private const val CHANNEL_ID = "dandroid_doorbell_watch"
        private const val NOTIF_ID = 2403

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DoorbellWatchService::class.java).setAction(ACTION_START)
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, DoorbellWatchService::class.java).setAction(ACTION_STOP))
        }

        fun reloadConfig(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DoorbellWatchService::class.java).setAction(ACTION_RELOAD_CONFIG)
            )
        }
    }
}
