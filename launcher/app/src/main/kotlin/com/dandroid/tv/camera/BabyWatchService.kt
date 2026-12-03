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
import com.dandroid.tv.model.BabyWatchConfig
import com.dandroid.tv.model.CameraProfile
import com.dandroid.tv.ui.MainActivity

/**
 * Background foreground service monitoring ONVIF motion (port 2020) and live G.711 audio cry/sound
 * levels while the user watches TV normally, automatically popping up Floating PiP on detection.
 */
class BabyWatchService : Service() {

    private lateinit var cameraStore: CameraStore
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cryDetector = CrySoundDetector()

    private var motionMonitor: OnvifMotionMonitor? = null
    private var audioEngine: RtspG711AudioEngine? = null
    private var watchedCamera: CameraProfile? = null
    private var currentConfig: BabyWatchConfig = BabyWatchConfig()

    @Volatile
    private var lastTriggerTimeMs: Long = 0L

    @Volatile
    private var lastLevelPublishMs: Long = 0L

    private fun publishLink(audio: String? = null, motion: String? = null, level: Double? = null) {
        mainHandler.post {
            val cur = BabyWatchState.current
            if (!cur.isWatching) return@post
            BabyWatchState.update(
                cur.copy(
                    audioStatus = audio ?: cur.audioStatus,
                    motionStatus = motion ?: cur.motionStatus,
                    audioLevelDbfs = level ?: cur.audioLevelDbfs
                )
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        cameraStore = CameraStore(applicationContext)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAllMonitors()
                BabyWatchState.update(BabyWatchState.Snapshot(isWatching = false))
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START, ACTION_RELOAD_CONFIG, null -> {
                val config = cameraStore.getWatchConfig()
                val cameras = cameraStore.getCameras()
                val camera = config.cameraId?.let { id -> cameras.firstOrNull { it.id == id } }
                    ?: cameras.firstOrNull { !it.isTapoHubDevice() }
                    ?: cameras.firstOrNull()

                if (!config.enabled || camera == null || (!config.motionEnabled && !config.soundEnabled) ||
                    !Settings.canDrawOverlays(this)
                ) {
                    stopAllMonitors()
                    BabyWatchState.update(BabyWatchState.Snapshot(isWatching = false))
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundWithNotification(camera, config)
                applyWatchConfiguration(camera, config)
                return START_STICKY
            }

            else -> return START_NOT_STICKY
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopAllMonitors()
        BabyWatchState.update(
            BabyWatchState.Snapshot(
                isWatching = false,
                lastAlertText = BabyWatchState.current.lastAlertText,
                lastAlertTimeMs = BabyWatchState.current.lastAlertTimeMs
            )
        )
        super.onDestroy()
    }

    private fun applyWatchConfiguration(camera: CameraProfile, config: BabyWatchConfig) {
        stopAllMonitors()
        watchedCamera = camera
        currentConfig = config
        cryDetector.reset()

        if (config.motionEnabled) {
            motionMonitor = OnvifMotionMonitor(
                rawHost = camera.host,
                username = camera.username,
                password = camera.password,
                onMotionDetected = { reason ->
                    handleAlertDetected(camera, reason)
                },
                onStatus = { status -> publishLink(motion = status) }
            ).also { it.start() }
        }

        if (config.soundEnabled) {
            audioEngine = RtspG711AudioEngine(
                rtspUri = camera.buildRtspUri(forPip = true),
                initialPlaybackEnabled = false,
                onStatus = { status -> publishLink(audio = status) },
                onAudioLevel = { dbfs, nowMs ->
                    if (nowMs - lastLevelPublishMs >= LEVEL_PUBLISH_MS) {
                        lastLevelPublishMs = nowMs
                        publishLink(level = dbfs)
                    }
                    val triggered = cryDetector.onAudioFrame(dbfs, nowMs, currentConfig.sensitivity)
                    if (triggered) {
                        handleAlertDetected(camera, getString(R.string.baby_watch_alert_sound))
                    } else if (CameraPipState.current.isAutoAlert &&
                        cryDetector.isCurrentlyLoud(dbfs, currentConfig.sensitivity) &&
                        nowMs - lastTriggerTimeMs >= RESET_PING_MS
                    ) {
                        // Extend auto-hide timer quietly while sound remains active.
                        lastTriggerTimeMs = nowMs
                        mainHandler.post {
                            CameraPipService.startFromAlert(
                                context = this,
                                cameraId = camera.id,
                                alertReason = getString(R.string.baby_watch_alert_sound),
                                autoUnmute = currentConfig.autoUnmuteOnAlert,
                                autoHideSeconds = currentConfig.autoHideSeconds
                            )
                        }
                    }
                }
            ).also { it.start() }
        }

        BabyWatchState.update(
            BabyWatchState.Snapshot(
                isWatching = true,
                cameraId = camera.id,
                cameraName = camera.name,
                motionEnabled = config.motionEnabled,
                soundEnabled = config.soundEnabled,
                sensitivity = config.sensitivity,
                lastAlertText = BabyWatchState.current.lastAlertText,
                lastAlertTimeMs = BabyWatchState.current.lastAlertTimeMs,
                audioStatus = if (config.soundEnabled) "Connecting" else "Off",
                motionStatus = if (config.motionEnabled) "Connecting" else "Off"
            )
        )
    }

    private fun handleAlertDetected(camera: CameraProfile, reason: String) {
        val now = System.currentTimeMillis()
        lastTriggerTimeMs = now
        mainHandler.post {
            BabyWatchState.update(
                BabyWatchState.current.copy(
                    isWatching = true,
                    cameraId = camera.id,
                    cameraName = camera.name,
                    lastAlertText = reason,
                    lastAlertTimeMs = now
                )
            )
            CameraPipService.startFromAlert(
                context = this,
                cameraId = camera.id,
                alertReason = reason,
                autoUnmute = currentConfig.autoUnmuteOnAlert,
                autoHideSeconds = currentConfig.autoHideSeconds
            )
        }
    }

    private fun stopAllMonitors() {
        motionMonitor?.stop()
        motionMonitor = null
        audioEngine?.stop()
        audioEngine = null
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.baby_watch_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
    }

    private fun startForegroundWithNotification(camera: CameraProfile, config: BabyWatchConfig) {
        val openHome = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, BabyWatchService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val modes = buildList {
            if (config.motionEnabled) add("Motion")
            if (config.soundEnabled) add("Sound/Cry")
        }.joinToString(" + ")

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sidebar_cameras)
            .setContentTitle(getString(R.string.baby_watch_notif_title_fmt, camera.name))
            .setContentText(getString(R.string.baby_watch_notif_text_fmt, modes))
            .setOngoing(true)
            .setContentIntent(openHome)
            .addAction(0, getString(R.string.baby_watch_action_stop), stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    companion object {
        const val ACTION_START = "com.dandroid.tv.camera.action.START_WATCH"
        const val ACTION_STOP = "com.dandroid.tv.camera.action.STOP_WATCH"
        const val ACTION_RELOAD_CONFIG = "com.dandroid.tv.camera.action.RELOAD_WATCH"

        private const val CHANNEL_ID = "dandroid_baby_watch"
        private const val NOTIF_ID = 2402
        private const val RESET_PING_MS = 10_000L
        private const val LEVEL_PUBLISH_MS = 1_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, BabyWatchService::class.java).setAction(ACTION_START)
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, BabyWatchService::class.java).setAction(ACTION_STOP))
        }

        fun reloadConfig(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, BabyWatchService::class.java).setAction(ACTION_RELOAD_CONFIG)
            )
        }
    }
}
