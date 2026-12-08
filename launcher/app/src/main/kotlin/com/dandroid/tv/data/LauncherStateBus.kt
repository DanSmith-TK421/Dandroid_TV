package com.dandroid.tv.data

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

/**
 * In-process event bus keeping `MainActivity`'s top bar, wallpaper, and dock/drawer synced when
 * settings, wallpapers, or Tado heating states are changed from a floating overlay over another app.
 */
object LauncherStateBus {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tadoListeners = CopyOnWriteArraySet<() -> Unit>()
    private val wallpaperListeners = CopyOnWriteArraySet<() -> Unit>()
    private val tilesListeners = CopyOnWriteArraySet<() -> Unit>()
    private val themeListeners = CopyOnWriteArraySet<() -> Unit>()

    fun registerTadoListener(listener: () -> Unit) {
        tadoListeners.add(listener)
    }

    fun unregisterTadoListener(listener: () -> Unit) {
        tadoListeners.remove(listener)
    }

    fun notifyTadoChanged() {
        mainHandler.post {
            for (listener in tadoListeners) listener()
        }
    }

    fun registerWallpaperListener(listener: () -> Unit) {
        wallpaperListeners.add(listener)
    }

    fun unregisterWallpaperListener(listener: () -> Unit) {
        wallpaperListeners.remove(listener)
    }

    fun notifyWallpaperChanged() {
        mainHandler.post {
            for (listener in wallpaperListeners) listener()
        }
    }

    fun registerTilesListener(listener: () -> Unit) {
        tilesListeners.add(listener)
    }

    fun unregisterTilesListener(listener: () -> Unit) {
        tilesListeners.remove(listener)
    }

    fun notifyTilesReset() {
        mainHandler.post {
            for (listener in tilesListeners) listener()
        }
    }

    fun registerThemeListener(listener: () -> Unit) {
        themeListeners.add(listener)
    }

    fun unregisterThemeListener(listener: () -> Unit) {
        themeListeners.remove(listener)
    }

    fun notifyThemeChanged() {
        mainHandler.post {
            for (listener in themeListeners) listener()
        }
    }
}
