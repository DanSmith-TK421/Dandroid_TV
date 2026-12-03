package com.dandroid.tv.camera

import android.os.Handler
import android.os.Looper
import com.dandroid.tv.model.WatchSensitivity
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Thread-safe observable state for background Baby Watch Mode (motion + cry/sound detection).
 */
object BabyWatchState {

    data class Snapshot(
        val isWatching: Boolean = false,
        val cameraId: String? = null,
        val cameraName: String = "",
        val motionEnabled: Boolean = true,
        val soundEnabled: Boolean = true,
        val sensitivity: WatchSensitivity = WatchSensitivity.MEDIUM,
        val lastAlertText: String? = null,
        val lastAlertTimeMs: Long = 0L,
        /** Live link health shown in the Smart Home card so a silent failure is visible. */
        val audioStatus: String = "",
        val motionStatus: String = "",
        val audioLevelDbfs: Double = -96.0
    )

    @Volatile
    var current: Snapshot = Snapshot()
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(Snapshot) -> Unit>()

    fun registerListener(listener: (Snapshot) -> Unit) {
        listeners.add(listener)
        mainHandler.post { listener(current) }
    }

    fun unregisterListener(listener: (Snapshot) -> Unit) {
        listeners.remove(listener)
    }

    fun update(next: Snapshot) {
        current = next
        mainHandler.post {
            for (listener in listeners) {
                listener(next)
            }
        }
    }
}
