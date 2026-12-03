package com.dandroid.tv.camera

import android.os.Handler
import android.os.Looper
import com.dandroid.tv.model.PipCorner
import com.dandroid.tv.model.PipSize
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Thread-safe observable state for the active floating camera Picture-in-Picture overlay.
 */
object CameraPipState {

    data class Snapshot(
        val isRunning: Boolean = false,
        val cameraId: String? = null,
        val cameraName: String = "",
        val corner: PipCorner = PipCorner.TOP_RIGHT,
        val size: PipSize = PipSize.MEDIUM,
        val muted: Boolean = true,
        val statusText: String = "",
        val alertBanner: String? = null,
        val isAutoAlert: Boolean = false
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
