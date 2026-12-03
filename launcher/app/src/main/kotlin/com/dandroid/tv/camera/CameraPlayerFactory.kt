package com.dandroid.tv.camera

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource

/**
 * Creates low-latency Media3 ExoPlayer instances tuned for local LAN RTSP camera streams.
 */
object CameraPlayerFactory {

    private const val RTSP_TIMEOUT_MS = 8_000L

    @OptIn(UnstableApi::class)
    fun createPlayer(context: Context): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1500, 3000, 500, 1000)
            .build()
        return ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .build()
    }

    @OptIn(UnstableApi::class)
    fun createRtspMediaSource(rtspUri: String): MediaSource {
        return RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .setTimeoutMs(RTSP_TIMEOUT_MS)
            .createMediaSource(MediaItem.fromUri(rtspUri))
    }
}
