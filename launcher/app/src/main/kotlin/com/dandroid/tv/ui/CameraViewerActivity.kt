package com.dandroid.tv.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.dandroid.tv.R
import com.dandroid.tv.camera.CameraPipService
import com.dandroid.tv.camera.CameraPipState
import com.dandroid.tv.camera.CameraPlayerFactory
import com.dandroid.tv.camera.RtspG711AudioEngine
import com.dandroid.tv.data.CameraStore
import com.dandroid.tv.databinding.ActivityCameraViewerBinding
import com.dandroid.tv.model.CameraProfile

/**
 * Full-screen low-latency RTSP viewer for configured LAN cameras (e.g. Tapo C211),
 * with one-click transition into the system-wide floating PiP overlay.
 */
class CameraViewerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCameraViewerBinding
    private lateinit var cameraStore: CameraStore
    private val mainHandler = Handler(Looper.getMainLooper())

    private var cameraProfile: CameraProfile? = null
    private var player: ExoPlayer? = null
    private var audioEngine: RtspG711AudioEngine? = null
    private var isMuted: Boolean = true

    private val hideHudRunnable = Runnable {
        binding.viewerHudBar.animate()
            .alpha(0f)
            .setDuration(220L)
            .withEndAction {
                binding.viewerHudBar.visibility = View.GONE
            }
            .start()
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_READY -> {
                    binding.viewerCenterStatus.visibility = View.GONE
                    binding.viewerStatusSubtitle.text = getString(R.string.camera_status_live)
                }
                Player.STATE_BUFFERING -> {
                    binding.viewerCenterStatus.text = getString(R.string.camera_status_connecting)
                    binding.viewerCenterStatus.visibility = View.VISIBLE
                    binding.viewerStatusSubtitle.text = getString(R.string.camera_status_connecting)
                }
                else -> Unit
            }
        }

        override fun onRenderedFirstFrame() {
            binding.viewerCenterStatus.visibility = View.GONE
            binding.viewerStatusSubtitle.text = getString(R.string.camera_status_live)
        }

        override fun onPlayerError(error: PlaybackException) {
            binding.viewerCenterStatus.text = getString(R.string.camera_status_error)
            binding.viewerCenterStatus.visibility = View.VISIBLE
            binding.viewerStatusSubtitle.text = getString(R.string.camera_status_error)
            showHudTemporarily()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCameraViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraStore = CameraStore(applicationContext)
        if (CameraPipState.current.isRunning) {
            CameraPipService.stop(this)
        }

        val cameraId = intent.getStringExtra(EXTRA_CAMERA_ID)
        val camera = cameraId?.let { cameraStore.getCamera(it) } ?: cameraStore.getCameras().firstOrNull()
        if (camera == null) {
            Toast.makeText(this, R.string.camera_missing, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        cameraProfile = camera
        isMuted = camera.defaultMuted
        binding.viewerCameraTitle.text = camera.name
        binding.viewerStatusSubtitle.text = getString(R.string.camera_status_connecting)
        updateMuteButtonLabel()

        binding.btnViewerPip.setOnClickListener { enterFloatingPip(camera) }
        binding.btnViewerMute.setOnClickListener {
            isMuted = !isMuted
            player?.volume = if (isMuted) 0f else 1f
            audioEngine?.playbackEnabled = !isMuted
            cameraStore.setPipMuted(isMuted)
            updateMuteButtonLabel()
            showHudTemporarily()
        }
        binding.btnViewerReconnect.setOnClickListener {
            startStream()
            showHudTemporarily()
        }
        binding.btnViewerClose.setOnClickListener { finish() }

        showHudTemporarily()
        binding.btnViewerPip.requestFocus()
        startStream()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val hudWasHidden = binding.viewerHudBar.visibility != View.VISIBLE
            showHudTemporarily()
            if (hudWasHidden && event.keyCode != KeyEvent.KEYCODE_BACK) {
                binding.btnViewerPip.requestFocus()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        mainHandler.removeCallbacks(hideHudRunnable)
        releasePlayer()
        super.onStop()
    }

    @OptIn(UnstableApi::class)
    private fun startStream() {
        val camera = cameraProfile ?: return
        releasePlayer()

        binding.viewerCenterStatus.text = getString(R.string.camera_status_connecting)
        binding.viewerCenterStatus.visibility = View.VISIBLE
        binding.viewerStatusSubtitle.text = getString(R.string.camera_status_connecting)

        val newPlayer = CameraPlayerFactory.createPlayer(this)
        newPlayer.addListener(playerListener)
        newPlayer.volume = if (isMuted) 0f else 1f
        binding.viewerPlayerView.player = newPlayer
        player = newPlayer

        newPlayer.setMediaSource(CameraPlayerFactory.createMediaSource(camera, forPip = false))
        newPlayer.prepare()
        newPlayer.playWhenReady = true

        if (!camera.isTapoHubDevice()) {
            audioEngine = RtspG711AudioEngine(
                rtspUri = camera.buildRtspUri(forPip = false),
                initialPlaybackEnabled = !isMuted
            ).also { it.start() }
        }
    }

    private fun enterFloatingPip(camera: CameraProfile) {
        if (!Settings.canDrawOverlays(this)) {
            val permissionIntent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            try {
                startActivity(permissionIntent)
                Toast.makeText(this, R.string.camera_overlay_permission_prompt, Toast.LENGTH_LONG).show()
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, R.string.camera_overlay_permission_adb_hint, Toast.LENGTH_LONG).show()
            }
            return
        }
        releasePlayer()
        cameraStore.setPipMuted(isMuted)
        CameraPipService.start(this, camera.id)
        finish()
    }

    private fun updateMuteButtonLabel() {
        binding.btnViewerMute.setText(
            if (isMuted) R.string.camera_action_unmute else R.string.camera_action_mute
        )
    }

    private fun showHudTemporarily() {
        mainHandler.removeCallbacks(hideHudRunnable)
        binding.viewerHudBar.animate().cancel()
        binding.viewerHudBar.alpha = 1f
        binding.viewerHudBar.visibility = View.VISIBLE
        mainHandler.postDelayed(hideHudRunnable, HUD_AUTO_HIDE_MS)
    }

    private fun releasePlayer() {
        audioEngine?.stop()
        audioEngine = null
        binding.viewerPlayerView.player = null
        player?.removeListener(playerListener)
        player?.release()
        player = null
    }

    companion object {
        const val EXTRA_CAMERA_ID = "camera_id"
        private const val HUD_AUTO_HIDE_MS = 5000L

        fun createIntent(context: Context, cameraId: String): Intent =
            Intent(context, CameraViewerActivity::class.java)
                .putExtra(EXTRA_CAMERA_ID, cameraId)
    }
}
