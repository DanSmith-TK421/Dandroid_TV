package com.dandroid.tv.camera

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import com.dandroid.tv.model.CameraProfile

/**
 * Creates low-latency Media3 ExoPlayer instances and MediaSources tuned for local RTSP cameras
 * (e.g. C211) as well as Tapo H200 Hub port 8800 AES MPEG-TS streams (e.g. D230, C400).
 */
object CameraPlayerFactory {

    private const val RTSP_TIMEOUT_MS = 8_000L
    private const val HUB_CONTINUE_LOADING_BYTES = 16 * 1024

    @OptIn(UnstableApi::class)
    fun createPlayer(context: Context): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1000, 3000, 250, 500)
            .build()
        return ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .build()
    }

    @OptIn(UnstableApi::class)
    fun createMediaSource(camera: CameraProfile, forPip: Boolean): MediaSource {
        if (camera.isTapoHubDevice()) {
            val hubUri = "tapo://${camera.host.trim()}:${camera.port}/${camera.childDeviceId}"
            val extractorsFactory = DefaultExtractorsFactory()
                .setTsExtractorMode(TsExtractor.MODE_SINGLE_PMT)
                .setTsExtractorFlags(
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS or
                        DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
                )
            return ProgressiveMediaSource.Factory(
                TapoStreamDataSource.Factory(camera, forPip),
                extractorsFactory
            )
                .setContinueLoadingCheckIntervalBytes(HUB_CONTINUE_LOADING_BYTES)
                .createMediaSource(MediaItem.fromUri(hubUri))
        }
        return createRtspMediaSource(camera.buildRtspUri(forPip))
    }

    @OptIn(UnstableApi::class)
    fun createRtspMediaSource(rtspUri: String): MediaSource {
        return RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .setTimeoutMs(RTSP_TIMEOUT_MS)
            .createMediaSource(MediaItem.fromUri(rtspUri))
    }
}
