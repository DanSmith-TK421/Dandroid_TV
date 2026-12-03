package com.dandroid.tv.camera

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Thread-safe observable state for background Tapo D230 Doorbell Ring Watch Mode.
 */
object DoorbellWatchState {

    data class Snapshot(
        val isWatching: Boolean = false,
        val cameraId: String? = null,
        val cameraName: String = "",
        val lastRingTimeMs: Long = 0L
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
