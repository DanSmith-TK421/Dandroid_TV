package com.dandroid.tv.camera

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Outline
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.dandroid.tv.R
import com.dandroid.tv.data.CameraStore
import com.dandroid.tv.model.CameraProfile
import com.dandroid.tv.model.PipCorner
import com.dandroid.tv.model.PipSize
import com.dandroid.tv.ui.AppTileRenderer
import com.dandroid.tv.ui.CameraViewerActivity

/**
 * Foreground overlay service rendering a non-focusable, resizable Picture-in-Picture RTSP window
 * with live G.711 audio support over active TV apps (such as TiviMate, YouTube, or Prime Video).
 */
class CameraPipService : Service() {

    private lateinit var cameraStore: CameraStore
    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var pipView: View? = null
    private var pipLayoutParams: WindowManager.LayoutParams? = null
    private var playerView: PlayerView? = null
    private var alertBadge: TextView? = null
    private var statusText: TextView? = null
    private var labelText: TextView? = null
    private var muteBadge: TextView? = null
    private var player: ExoPlayer? = null
    private var audioEngine: RtspG711AudioEngine? = null

    private var activeCamera: CameraProfile? = null
    private var currentCorner: PipCorner = PipCorner.TOP_RIGHT
    private var currentSize: PipSize = PipSize.MEDIUM
    private var currentMuted: Boolean = true
    private var currentAlertBanner: String? = null
    private var isAutoAlertSession: Boolean = false
    private var reconnectAttempt: Int = 0
    private var isStopped: Boolean = false

    private val reconnectRunnable = Runnable {
        if (!isStopped) {
            startStream()
        }
    }

    private val autoHideRunnable = Runnable {
        if (!isStopped && (isAutoAlertSession || activeCamera?.isTapoHubDevice() == true)) {
            stopPipAndSelf()
        }
    }

    private val clearManualAlertBadgeRunnable = Runnable {
        if (!isAutoAlertSession) {
            currentAlertBanner = null
            renderAlertBadge()
            publishState(CameraPipState.current.statusText)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_READY -> {
                    reconnectAttempt = 0
                    updateStatus(getString(R.string.camera_status_live), hideOverlayStatus = true)
                }
                Player.STATE_BUFFERING -> {
                    updateStatus(getString(R.string.camera_status_connecting), hideOverlayStatus = false)
                }
                Player.STATE_ENDED -> {
                    scheduleReconnect()
                }
                else -> Unit
            }
        }

        override fun onRenderedFirstFrame() {
            reconnectAttempt = 0
            updateStatus(getString(R.string.camera_status_live), hideOverlayStatus = true)
        }

        override fun onPlayerError(error: PlaybackException) {
            scheduleReconnect()
        }
    }

    override fun onCreate() {
        super.onCreate()
        cameraStore = CameraStore(applicationContext)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        currentCorner = cameraStore.getPipCorner()
        currentSize = cameraStore.getPipSize()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopPipAndSelf()
                return START_NOT_STICKY
            }

            ACTION_CYCLE_CORNER -> {
                currentCorner = currentCorner.next()
                cameraStore.setPipCorner(currentCorner)
                applyLayoutToWindow()
                publishState(CameraPipState.current.statusText)
                return START_NOT_STICKY
            }

            ACTION_CYCLE_SIZE -> {
                currentSize = currentSize.next()
                cameraStore.setPipSize(currentSize)
                applyLayoutToWindow()
                publishState(CameraPipState.current.statusText)
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_MUTE -> {
                currentMuted = !currentMuted
                cameraStore.setPipMuted(currentMuted)
                applyMuteState()
                publishState(CameraPipState.current.statusText)
                return START_NOT_STICKY
            }

            ACTION_PIN_OPEN -> {
                isAutoAlertSession = false
                currentAlertBanner = null
                mainHandler.removeCallbacks(autoHideRunnable)
                renderAlertBadge()
                publishState(CameraPipState.current.statusText)
                return START_NOT_STICKY
            }

            ACTION_ALERT_TRIGGER -> {
                handleAlertTrigger(intent)
                return START_NOT_STICKY
            }

            ACTION_START, null -> {
                val cameraId = intent?.getStringExtra(EXTRA_CAMERA_ID)
                val camera = cameraId?.let { cameraStore.getCamera(it) }
                    ?: cameraStore.getCameras().firstOrNull()
                if (camera == null || !Settings.canDrawOverlays(this)) {
                    stopPipAndSelf()
                    return START_NOT_STICKY
                }

                isAutoAlertSession = false
                currentAlertBanner = null
                mainHandler.removeCallbacks(autoHideRunnable)
                mainHandler.removeCallbacks(clearManualAlertBadgeRunnable)

                startForegroundWithNotification(camera)
                val sameCameraAlreadyStreaming =
                    !isStopped && activeCamera?.id == camera.id && player != null && pipView != null
                activeCamera = camera
                currentCorner = cameraStore.getPipCorner()
                currentSize = cameraStore.getPipSize()
                currentMuted = cameraStore.isPipMuted()
                reconnectAttempt = 0
                isStopped = false

                ensureOverlayAttached()
                labelText?.text = camera.name
                renderAlertBadge()
                applyMuteState()
                applyLayoutToWindow()
                if (!sameCameraAlreadyStreaming) {
                    startStream()
                } else {
                    publishState(CameraPipState.current.statusText)
                }
                if (camera.isTapoHubDevice()) {
                    mainHandler.postDelayed(autoHideRunnable, HUB_BATTERY_SAVER_MS)
                }
                return START_NOT_STICKY
            }

            else -> return START_NOT_STICKY
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isStopped = true
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(autoHideRunnable)
        mainHandler.removeCallbacks(clearManualAlertBadgeRunnable)
        releasePlayer()
        detachOverlay()
        CameraPipState.update(
            CameraPipState.Snapshot(
                isRunning = false,
                corner = currentCorner,
                size = currentSize,
                muted = currentMuted
            )
        )
        super.onDestroy()
    }

    private fun handleAlertTrigger(intent: Intent) {
        val cameraId = intent.getStringExtra(EXTRA_CAMERA_ID)
        val alertReason = intent.getStringExtra(EXTRA_ALERT_REASON)
            ?.takeIf { it.isNotBlank() }
            ?: getString(R.string.baby_watch_alert_default)
        val autoUnmute = intent.getBooleanExtra(EXTRA_AUTO_UNMUTE, true)
        val autoHideSeconds = intent.getIntExtra(EXTRA_AUTO_HIDE_SECONDS, 45).coerceIn(15, 300)

        val camera = cameraId?.let { cameraStore.getCamera(it) } ?: cameraStore.getCameras().firstOrNull()
        if (camera == null || !Settings.canDrawOverlays(this)) {
            stopPipAndSelf()
            return
        }

        val alreadyStreamingManually = !isStopped && pipView != null && player != null && !isAutoAlertSession
        val alreadyStreamingSameAlertCamera =
            !isStopped && pipView != null && player != null && activeCamera?.id == camera.id

        startForegroundWithNotification(camera)
        activeCamera = camera
        currentCorner = cameraStore.getPipCorner()
        currentSize = cameraStore.getPipSize()
        isStopped = false
        currentAlertBanner = alertReason

        ensureOverlayAttached()
        labelText?.text = camera.name
        renderAlertBadge()
        applyLayoutToWindow()

        if (alreadyStreamingManually) {
            // Keep user's manual PiP session open without auto-hiding; flash the alert pill briefly.
            mainHandler.removeCallbacks(clearManualAlertBadgeRunnable)
            mainHandler.postDelayed(clearManualAlertBadgeRunnable, 12_000L)
            publishState(CameraPipState.current.statusText)
            return
        }

        isAutoAlertSession = true
        mainHandler.removeCallbacks(autoHideRunnable)
        mainHandler.postDelayed(autoHideRunnable, autoHideSeconds * 1000L)

        if (!alreadyStreamingSameAlertCamera) {
            currentMuted = !autoUnmute
            reconnectAttempt = 0
            applyMuteState()
            startStream()
        } else {
            applyMuteState()
            publishState(CameraPipState.current.statusText)
        }
    }

    private fun startForegroundWithNotification(camera: CameraProfile) {
        val openFullscreen = PendingIntent.getActivity(
            this,
            0,
            CameraViewerActivity.createIntent(this, camera.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CameraPipService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sidebar_cameras)
            .setContentTitle(getString(R.string.camera_pip_notif_title_fmt, camera.name))
            .setContentText(getString(R.string.camera_pip_notif_text))
            .setOngoing(true)
            .setContentIntent(openFullscreen)
            .addAction(0, getString(R.string.camera_action_stop_pip), stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.camera_pip_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
    }

    private fun ensureOverlayAttached() {
        if (pipView != null) return
        val view = LayoutInflater.from(this).inflate(R.layout.view_camera_pip, null)
        val radiusPx = AppTileRenderer.dpToPx(this, PIP_CORNER_RADIUS_DP)
        view.clipToOutline = true
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, radiusPx)
            }
        }

        val widthPx = AppTileRenderer.dpToPx(this, currentSize.widthDp).toInt()
        val heightPx = AppTileRenderer.dpToPx(this, currentSize.heightDp).toInt()
        val marginPx = AppTileRenderer.dpToPx(this, PIP_MARGIN_DP).toInt()

        val params = WindowManager.LayoutParams(
            widthPx,
            heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = gravityForCorner(currentCorner)
            x = marginPx
            y = marginPx
        }

        pipView = view
        pipLayoutParams = params
        playerView = view.findViewById(R.id.pipPlayerView)
        alertBadge = view.findViewById(R.id.pipAlertBadge)
        statusText = view.findViewById(R.id.pipStatusText)
        labelText = view.findViewById(R.id.pipCameraLabel)
        muteBadge = view.findViewById(R.id.pipMuteBadge)
        windowManager.addView(view, params)
    }

    private fun detachOverlay() {
        val view = pipView ?: return
        pipView = null
        pipLayoutParams = null
        playerView = null
        alertBadge = null
        statusText = null
        labelText = null
        muteBadge = null
        runCatching { windowManager.removeView(view) }
    }

    private fun applyLayoutToWindow() {
        val view = pipView ?: return
        val params = pipLayoutParams ?: return
        params.gravity = gravityForCorner(currentCorner)
        params.width = AppTileRenderer.dpToPx(this, currentSize.widthDp).toInt()
        params.height = AppTileRenderer.dpToPx(this, currentSize.heightDp).toInt()
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun gravityForCorner(corner: PipCorner): Int = when (corner) {
        PipCorner.TOP_RIGHT -> Gravity.TOP or Gravity.END
        PipCorner.BOTTOM_RIGHT -> Gravity.BOTTOM or Gravity.END
        PipCorner.BOTTOM_LEFT -> Gravity.BOTTOM or Gravity.START
        PipCorner.TOP_LEFT -> Gravity.TOP or Gravity.START
    }

    @OptIn(UnstableApi::class)
    private fun startStream() {
        val camera = activeCamera ?: return
        mainHandler.removeCallbacks(reconnectRunnable)
        releasePlayer()

        updateStatus(getString(R.string.camera_status_connecting), hideOverlayStatus = false)
        val newPlayer = CameraPlayerFactory.createPlayer(this)
        newPlayer.addListener(playerListener)
        newPlayer.volume = if (currentMuted) 0f else 1f
        playerView?.player = newPlayer
        player = newPlayer

        newPlayer.setMediaSource(CameraPlayerFactory.createMediaSource(camera, forPip = true))
        newPlayer.prepare()
        newPlayer.playWhenReady = true

        if (!camera.isTapoHubDevice()) {
            audioEngine = RtspG711AudioEngine(
                rtspUri = camera.buildRtspUri(forPip = true),
                initialPlaybackEnabled = !currentMuted
            ).also { it.start() }
        }
    }

    private fun applyMuteState() {
        player?.volume = if (currentMuted) 0f else 1f
        audioEngine?.playbackEnabled = !currentMuted
        if (currentMuted) {
            muteBadge?.setText(R.string.camera_muted_badge)
            muteBadge?.setTextColor(ContextCompat.getColor(this, R.color.text_secondary_light))
        } else {
            muteBadge?.setText(R.string.camera_sound_on_badge)
            muteBadge?.setTextColor(ContextCompat.getColor(this, R.color.accent_cyan_bright))
        }
    }

    private fun renderAlertBadge() {
        val banner = currentAlertBanner
        if (banner.isNullOrBlank()) {
            alertBadge?.visibility = View.GONE
        } else {
            alertBadge?.text = getString(R.string.camera_pip_alert_badge_fmt, banner)
            alertBadge?.visibility = View.VISIBLE
        }
    }

    private fun scheduleReconnect() {
        if (isStopped) return
        val delayMs = RECONNECT_DELAYS_MS[reconnectAttempt.coerceAtMost(RECONNECT_DELAYS_MS.lastIndex)]
        reconnectAttempt += 1
        updateStatus(getString(R.string.camera_status_reconnecting), hideOverlayStatus = false)
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.postDelayed(reconnectRunnable, delayMs)
    }

    private fun updateStatus(status: String, hideOverlayStatus: Boolean) {
        statusText?.text = status
        statusText?.visibility = if (hideOverlayStatus) View.GONE else View.VISIBLE
        publishState(status)
    }

    private fun publishState(status: String) {
        val cam = activeCamera
        CameraPipState.update(
            CameraPipState.Snapshot(
                isRunning = !isStopped && cam != null,
                cameraId = cam?.id,
                cameraName = cam?.name.orEmpty(),
                corner = currentCorner,
                size = currentSize,
                muted = currentMuted,
                statusText = status,
                alertBanner = currentAlertBanner,
                isAutoAlert = isAutoAlertSession
            )
        )
    }

    private fun releasePlayer() {
        audioEngine?.stop()
        audioEngine = null
        playerView?.player = null
        player?.removeListener(playerListener)
        player?.release()
        player = null
    }

    private fun stopPipAndSelf() {
        isStopped = true
        isAutoAlertSession = false
        currentAlertBanner = null
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(autoHideRunnable)
        mainHandler.removeCallbacks(clearManualAlertBadgeRunnable)
        releasePlayer()
        detachOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        const val ACTION_START = "com.dandroid.tv.camera.action.START_PIP"
        const val ACTION_STOP = "com.dandroid.tv.camera.action.STOP_PIP"
        const val ACTION_CYCLE_CORNER = "com.dandroid.tv.camera.action.CYCLE_CORNER"
        const val ACTION_CYCLE_SIZE = "com.dandroid.tv.camera.action.CYCLE_SIZE"
        const val ACTION_TOGGLE_MUTE = "com.dandroid.tv.camera.action.TOGGLE_MUTE"
        const val ACTION_PIN_OPEN = "com.dandroid.tv.camera.action.PIN_OPEN"
        const val ACTION_ALERT_TRIGGER = "com.dandroid.tv.camera.action.ALERT_TRIGGER"

        const val EXTRA_CAMERA_ID = "camera_id"
        const val EXTRA_ALERT_REASON = "alert_reason"
        const val EXTRA_AUTO_UNMUTE = "auto_unmute"
        const val EXTRA_AUTO_HIDE_SECONDS = "auto_hide_seconds"

        private const val CHANNEL_ID = "dandroid_camera_pip"
        private const val NOTIF_ID = 2401
        private const val PIP_MARGIN_DP = 24f
        private const val PIP_CORNER_RADIUS_DP = 14f
        private const val HUB_BATTERY_SAVER_MS = 180_000L
        private val RECONNECT_DELAYS_MS = longArrayOf(3000L, 6000L, 12000L, 15000L)

        fun start(context: Context, cameraId: String) {
            val intent = Intent(context, CameraPipService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_CAMERA_ID, cameraId)
            ContextCompat.startForegroundService(context, intent)
        }

        fun startFromAlert(
            context: Context,
            cameraId: String,
            alertReason: String,
            autoUnmute: Boolean,
            autoHideSeconds: Int
        ) {
            val intent = Intent(context, CameraPipService::class.java)
                .setAction(ACTION_ALERT_TRIGGER)
                .putExtra(EXTRA_CAMERA_ID, cameraId)
                .putExtra(EXTRA_ALERT_REASON, alertReason)
                .putExtra(EXTRA_AUTO_UNMUTE, autoUnmute)
                .putExtra(EXTRA_AUTO_HIDE_SECONDS, autoHideSeconds)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CameraPipService::class.java).setAction(ACTION_STOP))
        }

        fun cycleCorner(context: Context) {
            context.startService(Intent(context, CameraPipService::class.java).setAction(ACTION_CYCLE_CORNER))
        }

        fun cycleSize(context: Context) {
            context.startService(Intent(context, CameraPipService::class.java).setAction(ACTION_CYCLE_SIZE))
        }

        fun toggleMute(context: Context) {
            context.startService(Intent(context, CameraPipService::class.java).setAction(ACTION_TOGGLE_MUTE))
        }

        fun pinOpen(context: Context) {
            context.startService(Intent(context, CameraPipService::class.java).setAction(ACTION_PIN_OPEN))
        }
    }
}
