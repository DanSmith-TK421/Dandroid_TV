package com.dandroid.tv.camera

import com.dandroid.tv.model.WatchSensitivity

/**
 * Stateful sustained-sound / baby-cry detector operating on live PCM RMS dBFS frames.
 * Rejects brief isolated noises (door click, TV pop) while tolerating short <450ms pauses
 * between cry bursts.
 */
class CrySoundDetector(
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val maxFrameGapMs: Long = 250L,
    private val briefPauseResetMs: Long = 1200L
) {
    private var accumulatedLoudMs: Long = 0L
    private var lastFrameMs: Long = -1L
    private var lastLoudMs: Long = -1L
    private var lastTriggerMs: Long = Long.MIN_VALUE / 4

    @Synchronized
    fun onAudioFrame(dbfs: Double, nowMs: Long, sensitivity: WatchSensitivity): Boolean {
        val dt = if (lastFrameMs >= 0L && nowMs > lastFrameMs) {
            (nowMs - lastFrameMs).coerceAtMost(maxFrameGapMs)
        } else {
            20L
        }
        lastFrameMs = nowMs

        if (dbfs >= sensitivity.thresholdDbfs) {
            accumulatedLoudMs += dt
            lastLoudMs = nowMs
            if (accumulatedLoudMs >= sensitivity.sustainedMs &&
                nowMs - lastTriggerMs >= cooldownMs
            ) {
                lastTriggerMs = nowMs
                accumulatedLoudMs = 0L
                return true
            }
        } else if (lastLoudMs >= 0L && nowMs - lastLoudMs > briefPauseResetMs) {
            accumulatedLoudMs = 0L
        }
        return false
    }

    fun isCurrentlyLoud(dbfs: Double, sensitivity: WatchSensitivity): Boolean =
        dbfs >= sensitivity.thresholdDbfs

    @Synchronized
    fun reset() {
        accumulatedLoudMs = 0L
        lastFrameMs = -1L
        lastLoudMs = -1L
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 15_000L
    }
}
